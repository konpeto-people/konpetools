@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.HttpListenException
import app.konpeto.konpetools.core.api.PRESENTATION_CMD_TIMEOUT_MS
import app.konpeto.konpetools.core.api.PresentationDefaults
import app.konpeto.konpetools.core.api.PresentationFunnelClose
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationStaticProvider
import app.konpeto.konpetools.core.api.PresentationTokens
import app.konpeto.konpetools.core.api.parsePresentationJSON
import app.konpeto.konpetools.core.api.presentationBatteryWarning
import app.konpeto.konpetools.core.api.presentationCloseFunnel
import app.konpeto.konpetools.core.api.presentationOpenFunnel
import app.konpeto.konpetools.core.api.presentationResolveBase
import app.konpeto.konpetools.core.api.presentationRun
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UIntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.Foundation.NSLock
import platform.IOKit.IOPMAssertionCreateWithName
import platform.IOKit.IOPMAssertionRelease
import platform.IOKit.kIOPMAssertionTypePreventUserIdleDisplaySleep
import platform.IOKit.kIOPMAssertionTypePreventUserIdleSystemSleep
import platform.darwin.DISPATCH_QUEUE_PRIORITY_DEFAULT
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_get_main_queue
import platform.posix.F_OK
import platform.posix.access
import platform.posix.fflush
import kotlin.concurrent.AtomicInt
import kotlin.concurrent.Volatile

/// GUI 運用のプレゼンサーバ実行時（Swift `PresentationRuntime.swift` の P2-V A 常駐移植）。
/// `--lt-serve`（PresentationServe）と同じ部品（PresentationServer / state / autosave / funnel）を使うが、
/// シグナルも exit も触らない。**メニューのトグル開始/停止**で、終了 1 経路の契約
/// （保存 → funnel 閉じ確認）は stop() が同じ順番で守る。
///
/// スレッド境界（既存 HttpServerEngine のスレッド設計に従う — plan リスク欄）:
///  - `server`/`state`/メニュー表示用ミラーは**メインスレッドからだけ触る**（Swift と同じ約束）。
///  - state の読み書きは PresentationServer の**サーバスレッド**経由のみ（funnel の setBaseUrl は
///    post、保存は post 内で autosaveJSON — Swift の `srv.queue.async`/`snapshotSync` 相当）。
///    ただし K/N の契約は join 済み stop() 後なら呼び出しスレッドの単一所有（CLI 終了の stop→save と同形）。
///  - tailscale 呼び出しは GCD グローバルキューで待つ（メインで待つとメニュー/ホットキーごと固まる
///    — Swift 実測）。完了報告はメインキューへ返す。
///
/// Swift との既知の差（正直記録）:
///  1. listen の**異常停止 callback（onAbnormalStop）無し** — K/N engine は bind 失敗を start() で
///     同期 throw する R8 契約で、「起動できた顔で死んでいる」非同期経路が存在しない。
///  2. App Nap 防止（ProcessInfo.beginActivityWithOptions）は**本 K/N で結線不能**（Foundation klib の
///     beginActivityWithOptions が unresolved・2026-12-26 実測）。素 kexe 直実行は App Nap 対象外なので
///     実害は小。.app バンドル化（P2-P3 司会）時に cinterop で結線すること。
///  3. stop の保存はサーバ停止**後**（join 済み・単一所有者契約）。Swift は停止前に snapshotSync で
///     読んだが、同じファイルに同じ 1 個を書く保証は同じ（CLI 終了経路 stop→save と同順）。
///  4. funnel **連打の意味論が違う**（D-28・詳細は funnelBusy のコメント）— 正の直列 opQueue では
///     稼働中の 2 打目が**後でキュー実行される**（busy guard がタスク内にあり実質発火しない
///     実測挙動）。K/N の CAS は稼働中の連打を**捨てる**。正のコメント意図（「操作中は無視」
//     — S/PresentationRuntime.swift:204）には一致し、正の実挙動とは違う。

/** 終了フックで funnel 閉じを待つ上限（Swift stopForTermination の 5 秒。+grace で有界）。 */
private const val FUNNEL_TERM_TIMEOUT_MS: Long = 5_000L

/** IOPMAssertionLevel on（klib に定数が出ないため ABI 値。Swift の kIOPMAssertionLevelOn=1 と同値）。 */
private const val IOPM_LEVEL_ON: UInt = 1u

class PresentationRuntime(
    private val settings: AppSettings,
    /** 静的ファイル提供者（既定は CLI と同じ bundle `PresentationWeb/`。検査は差し替え可）。 */
    private val statics: PresentationStaticProvider = BundleWebStaticProvider(),
) {
    // --- サーバ（メインスレッド専用。Swift の server/state 対応） ---
    private var server: PresentationServer? = null
    private var state: PresentationState? = null

    /** start 前に捕捉したトークン（immutable data。稼働中にメニュー側から state を読まないため）。 */
    private var sessionTokens: PresentationTokens? = null

    /** 稼働中 base（funnel 開けば funnel URL に差し替わっている）。funnel op スレッドが書きメニューが読む。 */
    @Volatile
    private var currentBase: String = ""

    /** 起動時のポート（起動後に設定を変えても稼働中は据え置き。設定反映は次回起動）。 */
    var startedPort: Int = PresentationDefaults.PORT
        private set

    /** 直近の起動警告（電源・base）。**起動ダイアログ**で表示する（メニューには出さない — 横長化防止）。 */
    var lastWarnings: List<String> = emptyList()
        private set

    // funnel 状態（URL・試行証跡）は op スレッド（トグル書き）× メイン（メニュー・stop 読み）で
    // 交差する。Swift の funnelLock と同じ形で守る。
    //
    // **なぜ正の「専有直列 opQueue」でなくグローバルキュー + CAS か（D-28・実理由・後付けなし）**
    //  1. funnel op で直列化が要る実体は「tailscale 子プロセスの二重走査防止」だけ。状態変更は
    //     PresentationServer.post 経由（単一所有者原則）で既に直列化済みなので、専有直列キューは
    //     **2 層目の直列化**になる。CAS 1 個がその不変条件を直接表現する。
    //  2. 連打防止の正の意図は「操作中は無視」（S/PresentationRuntime.swift:204 コメント）。CAS の
    //     破棄は意図に一致する。正の実挙動は直列キューのせいで「後でキュー実行」になる
    //     （guard がタスク内なので発火しない — 正のコメントと実挙動の不一致。上の既知の差 4）。
    //  3. K/N で GCD 専有キューを新設する摩擦（2026-12-27 実測）: dispatch_queue_create は使えるが
    //     serial attr の引数が NSObject? 署名で、DISPATCH_QUEUE_SERIAL（CPointer）を
    //     「cast can never succeed」警告の出る forced cast で渡す必要がある（実行時は
    //     OS_dispatch_queue_serial が返り動作する）。警告行を常駐コードに入れない方針と衝突するため
    //     避けた。グローバルキューは既存の dispatch_get_global_queue で警告ゼロ。
    // **是正見積（正の実挙動=連打キュー実行 に完全一致させるなら）**: ファイルスコープの
    //   lazy serial queue（上の cast 1 個つき・キューは NSObject として返るため K/N GC が寿命管理）
    //   + toggleFunnel を無条件 post・busy guard は正と同じタスク内配置で約 10-15 行。意図（無視）と
    //   実挙動（キュー）のどちらに寄せるかは司会/ユーザー裁定待ちなのでここでは実装しない。
    private val funnelLock = NSLock()
    private var funnelUrlValue: String? = null
    private var funnelTriedValue = false
    private val funnelBusy = AtomicInt(0)

    private fun <T> funnelLocked(block: () -> T): T {
        funnelLock.lock()
        try {
            return block()
        } finally {
            funnelLock.unlock()
        }
    }

    private fun setFunnelState(url: String?, tried: Boolean) = funnelLocked {
        funnelUrlValue = url
        funnelTriedValue = tried
    }

    /** funnel を**開けた**ときの URL。null でも [funnelTried] なら閉じ確認には行く。 */
    val funnelURL: String? get() = funnelLocked { funnelUrlValue }

    /** 「開ける試みをした」印（stop 時の閉じ確認の的）。 */
    val funnelTried: Boolean get() = funnelLocked { funnelTriedValue }

    /** 後続処理の警告（停止時の funnel 閉じ損ないなど）。メインで呼ばれる（モジュールがアラート表示）。 */
    var onWarning: ((String) -> Unit)? = null

    /** スリープ防止アサーション（トグル ON 期間のみ・D-18）。0 = 未保持。 */
    private var systemAssertion: UInt = 0u
    private var displayAssertion: UInt = 0u

    val isRunning: Boolean get() = server != null

    /** 稼働中 base（停止中は空）。セッションの base とは**funnel 開閉でだけ**差分が出る（ミラー不変の確認済み経路のみ更新）。 */
    val baseURL: String get() = currentBase

    /** 参加者 URL（コピーの的。司会トークンはどこにも出さない — P20 系列）。 */
    val participantURL: String get() = if (server == null) "" else "$currentBase/p/${sessionTokens?.p ?: ""}"

    /** 司会運用はこの Mac なので **localhost**（base が LAN IP の http でも。secure context 事情）。 */
    val hostLocalURL: String get() = if (server == null) "" else "http://localhost:$startedPort/h/${sessionTokens?.h ?: ""}"

    /** 「続きを再開」の的。autosave ファイルが実在するときだけメニューに出す。 */
    val resumeAvailable: Boolean get() = access(presentationDefaultAutosaveFile(), F_OK) == 0

    // MARK: - 開始 / 停止

    /**
     * 開始。**失敗時はエラー文を返して半端に開始しない**（呼び出し側は alert へ）。
     * @param resumePath 復旧元（null で新規セッション）
     */
    fun start(resumePath: String?): String? {
        if (server != null) return null // 二重開始は無視（メニューは出さないが咄嗟の連打）
        val port = settings.presentationPort // AppSettings の get で PORT_RANGE に clamp 済み
        startedPort = port

        // 当日の保険: 電源（caffeinate -s が効かない条件を正直に叫ぶ）。pmset 不在の環境では沈黙
        val notices = mutableListOf<String>()
        presentationBatteryWarning(::presentationRun)?.let { notices.add(it) }

        // GUI 起動では funnel は閉じて始める。開けるのはメニューの明示操作（外部公開は人手判断）
        val base = presentationResolveBase(
            port, settings.presentationBaseURLOverride, ::presentationLanIPv4,
            funnelURL = null, origin = "設定タブの base URL",
        )

        val st = PresentationState(base.url)
        // resume は start 前（state をこのスレッドが単独所有できる唯一の時間。base はその回のものへ差替）
        resumePath?.let { path -> restore(st, path, base.url)?.let { return it } }
        val tokens = st.session.tokens // start 前にコピー（稼働中に別スレッドで session を読まない）

        val srv = PresentationServer(st, port, statics)
        // 定期 autosave は無い（ユーザー決定 2026-12-22「autosave 機能はいらない」）。
        // 保存はメニュー「保存」と停止時（stop）の 2 経路のみ。CLI と同じファイルを書く
        try {
            srv.start() // R8 契約: bind 失敗は同期 throw（「起動できた顔で死んでいる」を作らない）
        } catch (e: HttpListenException) {
            return "ポート $port を取れません（`--lt-serve` や他アプリが起動していませんか？）\n${e.message ?: e}"
        } catch (e: Throwable) {
            return "ポート $port を取れません（`--lt-serve` や他アプリが起動していませんか？）\n${e.message ?: e}"
        }
        server = srv
        state = st
        sessionTokens = tokens
        currentBase = base.url
        lastWarnings = base.warnings + notices
        beginSleepAssertions()
        diag("start port=$port base=${base.url} resume=${resumePath ?: "-"}")
        return null
    }

    /** 停止（メニュー・通常経路）: 保存 → サーバ停止 → アサーション解除 → funnel 閉じ確認は**待たない**。 */
    fun stop() = stopInner(waitForFunnel = false)

    /** `applicationWillTerminate` 専用。funnel 閉じを**同期**で通す代わりに短タイムアウトで有界化する。 */
    fun stopForTermination() = stopInner(waitForFunnel = true)

    private fun stopInner(waitForFunnel: Boolean) {
        val srv = server ?: return
        val st = state
        server = null
        state = null
        sessionTokens = null
        currentBase = ""
        srv.stop() // join 済み・同期。以後 state はこのスレッドの単独所有（facade 契約）

        // 定期保存は無いが、終了前の 1 個は書く（手動保存していなくても上書きされるだけの保険）。
        // K/N は join 後に呼び出しスレッドで読む（Swift の snapshotSync と同じ「同じファイルに同じ 1 個」）。
        // 順序契約「保存 → 外部公開を閉じる」は保たれる（下の funnel 確認は保存の後）
        if (st != null) {
            val file = presentationDefaultAutosaveFile()
            val error = presentationWriteTextAtomic(file, st.autosaveJSON())
            if (error != null) diag("save FAILED $file（$error）")
        }
        val tried = funnelTried
        setFunnelState(url = null, tried = false)
        lastWarnings = emptyList()
        endSleepAssertions()
        diag("stop")
        if (!tried) return
        // 開け損ないでも確認しに行く（CLI と同じ約束）。証跡は**閉じた確認が取れたときだけ**消す。
        // 閉じ損ないで消すと開いたままの funnel が次回起動警告から消える。閉じ損ないはその場でも
        // onWarning で人に教える（次回警告までの空白を埋める）
        val close: () -> Unit = {
            val closed = presentationCloseFunnel(
                ::presentationRun,
                if (waitForFunnel) FUNNEL_TERM_TIMEOUT_MS else PRESENTATION_CMD_TIMEOUT_MS,
            )
            diag("stop closeFunnel: ${closed.report}")
            if (closed.closed) PresentationFunnelEvidence.mark(false) else onMain { onWarning?.invoke(closed.report) }
        }
        if (waitForFunnel) close() else background(close)
    }

    /** メニュー「いま保存」。終了前の手動保険。読み書きはサーバスレッド（post）、完了はメインで返す。 */
    fun saveNow(done: (String?) -> Unit) {
        val srv = server
        val st = state
        if (srv == null || st == null) {
            done(null)
            return
        }
        val file = presentationDefaultAutosaveFile()
        val posted = srv.post {
            val error = presentationWriteTextAtomic(file, st.autosaveJSON())
            if (error != null) diag("save FAILED $file（$error）")
            onMain { done(if (error == null) file else null) }
        }
        if (!posted) done(null) // stop と競合（停止済みへ post 出来ず）
    }

    // MARK: - funnel 開閉（稼働中・バックグラウンド）

    /**
     * funnel を開ける / 閉じる。**tailscale 呼び出しはバックグラウンドで待つ**（メインで待つと
     * 全 UI とホットキーが固まる — Swift 実測）。**base がその場で切り替わる**ので配る URL と QR が
     *変わる — 司会はモーダルを開き直して QR を**見せ直す**運用。完了報告はメインスレッドで返す。
     */
    fun toggleFunnel(done: (String) -> Unit) {
        // server/state はメインで捕まえてから background へ（op スレッドで読むこと自体が競合だった — Swift レビュー#4）
        val srv = server ?: return
        val st = state ?: return
        background {
            if (!funnelBusy.compareAndSet(0, 1)) return@background // 連打防止（操作中は無視）
            val report = try {
                if (funnelURL == null) openFunnelInner(srv, st) else closeFunnelInner(srv, st)
            } catch (e: Throwable) {
                "funnel 操作で例外: ${e.message ?: e}"
            } finally {
                funnelBusy.value = 0
            }
            onMain { done(report) }
        }
    }

    private fun openFunnelInner(srv: PresentationServer, st: PresentationState): String {
        PresentationFunnelEvidence.mark(true) // 証跡を先に取る（開いている途中で死んでも拾えるように）
        val opened = presentationOpenFunnel(::presentationRun, startedPort)
        val url = opened.url
        if (url == null) {
            // 開けていないので証跡は消す（「開いたかもしれない」が残ると無駄な警告になる）。
            // 失敗理由（tailscale の 1 行目）を必ず添える。理由なしの「開けませんでした」は調査不能
            PresentationFunnelEvidence.mark(false)
            diag("funnel open failed: ${opened.reason}")
            return "funnel を開けませんでした。LAN IP 版のまま続けます\n\n${opened.reason}"
        }
        setFunnelState(url = url, tried = true)
        currentBase = url
        srv.post { st.setBaseUrl(url) } // state 変更はサーバスレッド経由のみ（単一所有者原則）
        diag("funnel open $url")
        return "funnel を開きました: $url\n\n配る URL と QR が変わりました。\n司会モーダルを開き直して QR を見せてください"
    }

    private fun closeFunnelInner(srv: PresentationServer, st: PresentationState): String {
        val closed = presentationCloseFunnel(::presentationRun)
        setFunnelState(url = null, tried = false)
        // 閉じた確認が取れたときだけ証跡を消す（閉じ損ないなら次回起動警告で回収）
        if (closed.closed) PresentationFunnelEvidence.mark(false)
        val plain = presentationResolveBase(
            startedPort, settings.presentationBaseURLOverride, ::presentationLanIPv4,
            funnelURL = null, origin = "設定タブの base URL",
        )
        currentBase = plain.url
        srv.post { st.setBaseUrl(plain.url) }
        diag("funnel close")
        return if (closed.closed) {
            "funnel を閉じました。base は ${plain.url} に戻りました\n（QR を見せ直してください）"
        } else {
            closed.report + "\nbase は ${plain.url} に戻しました（funnel はまだ開いている可能性があります）"
        }
    }

    /**
     * 死亡証跡のリセット（次回起動警告の「reset する」から）。**閉じた確認が取れたときだけ**
     * 証跡を消す。閉じ損ないで消すと警告から取り残しが消えて無監視になる。
     */
    fun clearFunnelAttempt(done: ((PresentationFunnelClose) -> Unit)? = null) {
        background {
            val closed = presentationCloseFunnel(::presentationRun)
            diag("clearFunnelAttempt: ${closed.report}")
            if (closed.closed) PresentationFunnelEvidence.mark(false)
            if (done != null) onMain { done(closed) }
        }
    }

    // MARK: - 復旧（CLI と同じ byte 契約）

    /** 復旧。**base はその回のものへ差し替える**（CLI `resume()` の GUI 版。失敗は exit でなく文で返す）。 */
    private fun restore(state: PresentationState, path: String, baseURL: String): String? {
        val full = presentationResolveRelative(path)
        if (access(full, F_OK) != 0) return "resume ファイルが見つからない: $full"
        val text = presentationReadText(full)
        val restored = text?.let { parsePresentationJSON(it) }?.let { state.fromSnapshot(it) }
        if (restored == null) return "resume できない（form が違うか壊れている）: $full"
        state.setSession(restored.copy(baseUrl = baseURL))
        return null
    }

    // MARK: - スリープ防止（トグル ON 期間のみ・D-18）

    /**
     * 常駐アプリがプレゼン外でスリープをブロックする理由はないので**稼働中だけ**持つ。
     * - `PreventUserIdleSystemSleep`: アイドルシステムスリープ防止（`caffeinate -s` 相当）
     * - `PreventUserIdleDisplaySleep`: 上映が暗くなる防止（この Mac が上映機でもある運用向け）
     * （App Nap 防止の beginActivityWithOptions は本 K/N で結線不能 — ファイル冒頭の既知の差 2）
     */
    private fun beginSleepAssertions() {
        memScoped {
            val reason = cfString("座談会プレゼン配信中")
            val typeSys = cfString(kIOPMAssertionTypePreventUserIdleSystemSleep)
            val typeDisp = cfString(kIOPMAssertionTypePreventUserIdleDisplaySleep)
            val sysRef = alloc<UIntVar>()
            val dispRef = alloc<UIntVar>()
            if (IOPMAssertionCreateWithName(typeSys, IOPM_LEVEL_ON, reason, sysRef.ptr) == 0) {
                systemAssertion = sysRef.value
            }
            if (IOPMAssertionCreateWithName(typeDisp, IOPM_LEVEL_ON, reason, dispRef.ptr) == 0) {
                displayAssertion = dispRef.value
            }
            typeSys?.let { CFRelease(it) }
            typeDisp?.let { CFRelease(it) }
            reason?.let { CFRelease(it) }
        }
    }

    private fun endSleepAssertions() {
        if (systemAssertion != 0u) {
            IOPMAssertionRelease(systemAssertion)
            systemAssertion = 0u
        }
        if (displayAssertion != 0u) {
            IOPMAssertionRelease(displayAssertion)
            displayAssertion = 0u
        }
    }

    // MARK: - 小道具

    /** 診断ログ（Swift DiagLog の K/N 形。konpeShell.log へ行く）。 */
    private fun diag(message: String) {
        println("konpe-shell lt $message")
        fflush(null)
    }
}

// --- ファイルスコープヘルパ（GCD / CFString） -----------------------------------------------

/** GCD グローバルキューへ投げる（tailscale 呼び出しをメインで待たないための退避先）。 */
internal fun background(action: () -> Unit) {
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT.toLong(), 0uL)) { action() }
}

/**
 * メインキューで実行（UI/モジュール callback はメインで。常駐では NSApp.run が main queue を回す。
 * NSApp を回さない自前ドライバは末尾で dispatch_main() すること）。
 */
internal fun onMain(action: () -> Unit) {
    dispatch_async(dispatch_get_main_queue()) { action() }
}

/** String → CFString（UTF-8 直渡し・呼び出し側で CFRelease。アサーション型・理由の定数専用）。 */
private fun cfString(value: String): CFStringRef? = memScoped {
    CFStringCreateWithCString(null, value.cstr.getPointer(this), kCFStringEncodingUTF8)
}
