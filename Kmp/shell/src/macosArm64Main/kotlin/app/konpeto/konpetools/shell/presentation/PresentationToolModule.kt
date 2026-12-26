package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.PRESENTATION_CMD_TIMEOUT_MS
import app.konpeto.konpetools.core.api.PresentationDefaults
import app.konpeto.konpetools.core.api.presentationRun
import platform.AppKit.NSPasteboard

// プレゼンツールのメニューバーモジュール（Swift `PresentationModule.swift` の P2-V A 常駐移植・P-E / D-18）。
//
// メニューバーは**配管の操作盤**: 起動/停止・参加者 URL コピー・司会を開く・funnel 開閉・
// 続きを再開・保存。**URL/QR の完全体は司会画面モーダルが唯一の面**なので、ここに QR は出さない（D-18）。
//
// **メニューは短文項目だけ**（ユーザー実機指摘 2026-12-22: 「稼働中 :8787 base…」や警告文を
// 出すとメニューがめちゃくちゃ横長になる）。状態・URL・警告の類は**起動時のダイアログ**で
// まとめて教える。
//
// **MenuKit 非依存**: メニューは [PresentationMenuSpec] の素のデータで出すだけ。
// NSMenu への装配（MenuSubmenu 化・`menuNeedsUpdate` で [menuItems] を再取得して rebuild）は
// 司会側の結線（ShellApplication）。このモジュールは ui/bind を import しない。

/** 平文テキストのペーストボード型（MacPasteboardBridge と同じ UTI 直書き・klib 定数依存を作らない）。 */
private const val PASTEBOARD_PLAIN_TEXT = "public.utf8-plain-text"

/// プレゼンサブメニューの 1 項目（MenuKit 非依存の素データ。司会が `MenuEntry`/`MenuDivider` へ写す）。
sealed interface PresentationMenuSpec {
    /// 実行項目 1 本。[action] は通常メインスレッド（メニュー action）から呼ばれる。
    data class Item(val id: String, val title: String, val action: () -> Unit) : PresentationMenuSpec

    /// 区切り線。
    data object Separator : PresentationMenuSpec
}

/// 起動のしおりダイアログのデータ（メニューに出せなかった状態の類をここでまとめて教える）。
/// 司会側は messageText `プレゼンツール 起動（port N）` + ボタン「参加者 URL をコピー」「OK」で
/// NSAlert 化し、第一ボタンで [copyParticipantURL] を呼ぶ。**司会 URL は出さない** —
/// トークンを画面にも他人にも出さない運用（P20 系列）。
class PresentationStartDialog(val port: Int, val lines: List<String>, val copyParticipantURL: () -> Unit)

/// funnel 死亡証跡の警告データ（司会が NSAlert「reset する / あとで」に描画し、
/// 「reset する」で [reset] を呼ぶ — 閉じ確認が取れたときだけ証跡が消える）。
class PresentationFunnelLeak(val messageText: String, val informativeText: String, val reset: () -> Unit)

/**
 * 常駐プロセス内のプレゼンツール操作盤（稼働系は [PresentationRuntime]）。
 * 設定は core [AppSettings]（ポート・base・司会画面自動 open）。アラート系はすべて
 * callback（[onNotice] / [onStartDialog]）で出す — 既定は println（無 UI コンテキスト）、
 * 司会が NSAlert に差し替える。
 */
class PresentationToolModule(
    private val settings: AppSettings,
    private val runtime: PresentationRuntime = PresentationRuntime(settings),
) {
    /** 汎用アラート（messageText は「プレゼンツール」）。司会は NSAlert runModal へ差し替える。 */
    var onNotice: (messageText: String, informativeText: String) -> Unit = { message, informative ->
        println("konpe-shell presentation: $message $informative")
    }

    /** 起動のしおり。既定はログ表示（無 UI）。司会は 2 ボタン NSAlert（ PresentationStartDialog 参照）。 */
    var onStartDialog: (PresentationStartDialog) -> Unit = { dialog ->
        println("konpe-shell presentation: 起動（port ${dialog.port}）\n${dialog.lines.joinToString("\n")}")
    }

    init {
        // 停止時の funnel 閉じ損ないなど（バックグラウンド経路の警告 — Swift レビュー#2 #5）
        runtime.onWarning = { report -> notice(report) }
    }

    // MARK: - 状態（司会の selftest・表示用）

    val isRunning: Boolean get() = runtime.isRunning
    val startedPort: Int get() = runtime.startedPort
    val baseURL: String get() = runtime.baseURL
    val participantURL: String get() = runtime.participantURL
    val hostLocalURL: String get() = runtime.hostLocalURL
    val funnelURL: String? get() = runtime.funnelURL
    val resumeAvailable: Boolean get() = runtime.resumeAvailable

    // MARK: - メニュー（開く直前に実態見て再構築する前提。情報表示行は作らない — 横長化防止）

    /**
     * サブメニュー項目の宣言（停止中=「プレゼンツールを起動」「前回の保存から再開」(保存実在時)、
     * 稼働中=「参加者 URL をコピー」「司会画面を開く」「funnel を開ける|閉じる」「保存」「—」「停止」）。
     * 司会は `menuNeedsUpdate` 相当の直前にこれを再取得して submenu を rebuild すること
     * （Swift の `PresentationModule.refresh()` と同じ位置）。
     */
    fun menuItems(): List<PresentationMenuSpec> = buildList {
        if (runtime.isRunning) {
            add(item("presentation.copyParticipant", "参加者 URL をコピー") { copyParticipantURL() })
            add(item("presentation.openHost", "司会画面を開く") { openHost() })
            add(item("presentation.toggleFunnel", if (runtime.funnelURL == null) "funnel を開ける" else "funnel を閉じる") { toggleFunnel() })
            add(item("presentation.save", "保存") { saveNow() })
            add(PresentationMenuSpec.Separator)
            add(item("presentation.stop", "プレゼンツールを停止") { stop() })
        } else {
            add(item("presentation.start", "プレゼンツールを起動") { start() })
            // 続きの再開は保存ファイルが実在するときだけ（無いのに出してエラーにするより素直）
            if (runtime.resumeAvailable) {
                add(item("presentation.resume", "前回の保存から再開") { resume() })
            }
        }
    }

    private fun item(id: String, title: String, action: () -> Unit): PresentationMenuSpec =
        PresentationMenuSpec.Item(id = id, title = title, action = action)

    // MARK: - 開始 / 停止

    /** メニュー「プレゼンツールを起動」（新規セッション）。 */
    fun start() = begin(resume = false)

    /** メニュー「前回の保存から再開」（autosave 実在時だけメニューに出る）。 */
    fun resume() = begin(resume = true)

    private fun begin(resume: Boolean) {
        val resumePath = if (resume) presentationDefaultAutosaveFile() else null
        runtime.start(resumePath)?.let { error ->
            notice(error)
            return
        }
        // 司会運用はこの Mac。自動 open は**司会 URL を localhost で**（base が LAN IP の http でも、
        // コピーと画面共有は secure context 限定）。設定で切れる。先に開いてからダイアログ
        if (settings.presentationAutoOpenHost) {
            openLocalHost()
        }
        onStartDialog(PresentationStartDialog(runtime.startedPort, startLines()) { copyParticipantURL() })
        // メニューの組み替えは司会の menuNeedsUpdate → menuItems() 再取得に委ねる（Swift の refresh() 相当）
    }

    /** メニュー「プレゼンツールを停止」（保存 → サーバ停止 → funnel 閉じ確認を裏で守る）。 */
    fun stop() {
        runtime.stop()
    }

    /// 起動のしおり本文（Swift startDialog の lines と byte 一致）。
    private fun startLines(): List<String> {
        val lines = mutableListOf(
            "base    ${runtime.baseURL}",
            "参加者  ${runtime.participantURL}",
            "上映    ${runtime.baseURL}/d/…（モーダルに全文）",
            "保存先  ~/${PresentationDefaults.AUTOSAVE_RELATIVE_PATH}",
        )
        if (runtime.lastWarnings.isNotEmpty()) {
            lines += ""
            lines += runtime.lastWarnings
        }
        return lines
    }

    // MARK: - 操作

    /**
     * 参加者 URL のみクリップボードへ。司会トークンは**どこにも copy も表示もしない**（事故防止）。
     * 制約: 一般セッションの pasteboard 結線は **.app 実機のみ**（開発シェルの kexe は別
     * ペーストボードセッションに当たる — clipboard 結線と同じ既知制約・kb-kotlin-native §7）。
     */
    fun copyParticipantURL() {
        if (!runtime.isRunning) return
        val pb = NSPasteboard.generalPasteboard
        pb.clearContents()
        pb.setString(runtime.participantURL, forType = PASTEBOARD_PLAIN_TEXT)
    }

    /** メニュー「司会画面を開く」（稼働中のみ）。 */
    fun openHost() {
        if (!runtime.isRunning) return
        openLocalHost()
    }

    /** 司会 URL を localhost で開く（R3 の `--open` と同じ `open` コマンド経路・検査は偽 open で见到こせる）。 */
    private fun openLocalHost() {
        val url = runtime.hostLocalURL
        val opened = presentationRun(listOf("open", url), PRESENTATION_CMD_TIMEOUT_MS).code == 0
        if (!opened) notice("ブラウザを開けませんでした。$url を手で開いてください")
    }

    /** funnel 開閉は**非同期**（tailscale は数秒〜ハングすることがある。メインで待つと固まる — 実測）。結果はダイアログで返す。 */
    fun toggleFunnel(done: ((String) -> Unit)? = null) {
        runtime.toggleFunnel { report ->
            notice(report)
            done?.invoke(report)
        }
    }

    /** 保存（終了前・区切りの手動保険）。「保存した場所」をそのまま出す（保存先を知らない運用をなくす）。 */
    fun saveNow(done: ((String?) -> Unit)? = null) {
        runtime.saveNow { file ->
            if (file != null) notice("保存しました\n$file")
            done?.invoke(file)
        }
    }

    // MARK: - 終了フック・死人チェック

    /**
     * `applicationWillTerminate` から呼ぶ。**Cmd-Q / 「終了」メニューで funnel を開いたまま
     * 終了する事故**を実機で踏んだ（保存もされない）。保存 → funnel 閉じる を同期（短タイムアウト）で通す。
     */
    fun shutdown() {
        runtime.stopForTermination()
    }

    /**
     * 起動直後の死人チェック: 「funnel を開けた試み」の証跡が残ったまま前回が死んでいるなら
     * 警告して reset を提案する（kill -9 / クラッシュでは kill -9 は後から拾えない唯一の公共安全側）。
     * 司会: 起動時に 1 回呼んで non-null なら NSAlert「reset する / あとで」、第一ボタンで notice.reset()。
     */
    fun funnelLeakNotice(): PresentationFunnelLeak? {
        if (!PresentationFunnelEvidence.leaked()) return null
        return PresentationFunnelLeak(
            messageText = "funnel が開いたまま終了した可能性があります",
            informativeText = "前回 KonpeTools が funnel を開いたあと正常に閉じずに終わっています。\n" +
                "外部に公開されたままのことがあります。下の「reset する」で今閉じられます\n" +
                "（`tailscale funnel --reset` を手で実行しても同じです）。",
            // 閉じ確認が取れたら証跡を消す（バックグラウンド）。閉じ損ないはレポートをアラートで再通知
            reset = { runtime.clearFunnelAttempt { closed -> if (!closed.closed) notice(closed.report) } },
        )
    }

    private fun notice(informativeText: String) {
        onNotice("プレゼンツール", informativeText)
    }
}
