@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value

/// 製品化 facade ①（P2-R1）: Carbon ホットキー登録の**一元管理**（Swift `HotKeyCenter` の対応物）。
///
/// 設計（D-6 / AGENTS.md の原則をそのまま Kotlin 側へ）:
/// - ホットキーは **この 1 個のセンターだけ**が RegisterEventHotKey する（衝突検出と
///   numeric ID 自動採番を 1 箇所に寄せる）。各モジュールは [BindHotKeys.register] を呼ぶ。
/// - イベントハンドラ（`InstallEventHandler`）も全キー共通で 1 個だけ。C コールバックは
///   `staticCFunction`（ローカルをキャプチャできない）なので、発火ハンドラはファイルスコープの
///   テーブル（[entries]）に保持し、イベントの `EventHotKeyID.id`（numeric ID）で引く。
/// - 登録失敗（他所との衝突 `-9873 eventHotKeyExistsErr` 等）は握らず [HotKeyRegisterResult.Failed]
///   で status を返す（メニュー衝突表示用）。
///
/// **NSApplication 前提の設計（ラウンド2で確定した教訓 — kb-kotlin-native §7）**:
/// `RegisterEventHotKey` の登録自体は CLI プロセスでも成功するが、**kEventHotKeyPressed の
/// 投递には WindowServer への GUI クライアント・セッション接続**が要る。NSApplication を
/// 起こしていないプロセスは「登録は効くが配信が来ない」。本センターを使うシェルは
/// **必ず `NSApplication.sharedApplication` + `.accessory` を起動したあと**で登録し、
/// メインRunLoop を回すこと（本番 Swift HotKeyCenter と同じ起動環境）。
///
/// スレッド規約: **メインスレッドからのみ触る**（Swift 版 `@unchecked Sendable` と同前提。
/// Carbon イベント配送もメインのイベントディスパッチャ経由）。ハンドラ内で重い処理をしない。
///
/// signature は本番 Swift と同じ "KPTH"（0x4B505448）。

/// 登録 1 件のキー情報 + 発火ハンドラ（suspend/resume の再登録に keyCode/modifiers が必要）。
@OptIn(ExperimentalForeignApi::class)
private class Entry(
    val numericId: UInt,
    val id: String,
    val keyCode: UInt,
    val modifiers: UInt,
    val handler: () -> Unit,
    var ref: platform.carbon.EventHotKeyRef? = null,
)

/// numeric ID → 登録済みキー。**メインスレッド限定**（上記）。
@OptIn(ExperimentalForeignApi::class)
private val entries = LinkedHashMap<UInt, Entry>()

/// 自動採番の次 numeric ID（登録解除でも戻さない — Carbon 側 ID の再利用を避ける）。
private var nextNumericId: UInt = 1u

/// 衝突した（登録/再登録に失敗した）モジュール id。メニュー表示用。
private val failedIds = mutableListOf<String>()

/// 全キー共通の受け口（1 回だけインストール・生存させ続ける）。
@OptIn(ExperimentalForeignApi::class)
private var installedHandlerRef: platform.carbon.EventHandlerRef? = null

/// 録音中の一時退避状態（suspendAll/resumeAll の二重実行防止・Swift 版と同仕様）。
private var suspended = false

/// 発火結果の受け取り（selftest 等が押下検証用に参照）。
private val firedCountMap = mutableMapOf<String, Int>()

/**
 * 登録結果。失敗時は Carbon の OSStatus と人間可読理由を添える（衝突を可視化するため）。
 */
sealed interface HotKeyRegisterResult {
    /** 登録キーの参照（モジュール id と自動採番 numeric ID）。 */
    data class Handle(val id: String, val numericId: UInt)

    /** 登録成功。 */
    data class Registered(val handle: Handle) : HotKeyRegisterResult

    /** 登録失敗。[status] は Carbon OSStatus（-9873 = eventHotKeyExistsErr = 他所が同キーを保持）。 */
    data class Failed(val id: String, val status: Int, val reason: String) : HotKeyRegisterResult
}

/// OSStatus → 衝突判定に使う代表値の人間可読化（全網羅ではなくデモ/実運用で出るもの）。
fun carbonStatusReason(status: Int): String = when (status) {
    0 -> "noErr"
    -9873 -> "eventHotKeyExistsErr（同キー組合せが他所 — 別アプリ/別モジュール — で登録済み）"
    -9878 -> "eventHotKeyIOErr（WindowServer との登録チャネル異常）"
    -9880 -> "eventHotKeyTableFullErr（登録上限）"
    else -> "OSStatus($status)"
}

/**
 * ホットキー一元管理センター（本番 Swift HotKeyCenter 相当・プロセス内 1 個のグローバル状態）。
 */
object BindHotKeys {
    /// HotKeyID signature "KPTH"（本番 Swift と同値・アプリ共通接頭語）。
    const val SIGNATURE: UInt = 0x4B505448u

    /** 登録済み件数（ref 生存分ではなく登録テーブルの件数）。 */
    val registeredCount: Int get() = entries.size

    /** 衝突等で登録できていないモジュール id（メニュー表示用）。 */
    fun failedIdsSnapshot(): List<String> = failedIds.toList()

    /** メニュー表示用 1 行（Swift statusSummary 対応）。 */
    fun statusSummary(): String = if (failedIds.isEmpty()) {
        "ホットキー: ${entries.size} 件登録"
    } else {
        "ホットキー衝突: ${failedIds.joinToString(", ")}"
    }

    /// id 別発火カウント（デモ/selftest・実機発火の確認用。本番ハンドラとは独立に加算される）。
    fun firedCount(id: String): Int = firedCountMap[id] ?: 0

    /**
     * ホットキーを登録する。同一 [id] が既存なら**先に unregister してから**登録し直す
     * （ショートカット変更の置換を冪等にするため）。
     *
     * @param id モジュール側名前（例 `"history-toggle"`。表示・失敗報告に使う）
     * @param keyCode kVK_ANSI_* 等の virtual key code
     * @param modifiers cmdKey / shiftKey / optionKey 等の OR
     * @param handler 発火ハンドラ（メインRunLoop 上で呼ばれる）
     */
    @OptIn(ExperimentalForeignApi::class)
    fun register(
        id: String,
        keyCode: UInt,
        modifiers: UInt,
        handler: () -> Unit,
    ): HotKeyRegisterResult {
        if (entries.values.any { it.id == id }) unregister(id)
        installEventHandlerIfNeeded()

        val numericId = nextNumericId
        nextNumericId += 1u

        val entry = Entry(numericId, id, keyCode, modifiers, handler)
        val status = registerCarbonKey(entry)
        if (status != 0) {
            if (id !in failedIds) failedIds.add(id)
            return HotKeyRegisterResult.Failed(id, status, carbonStatusReason(status))
        }
        failedIds.remove(id)
        entries[numericId] = entry
        return HotKeyRegisterResult.Registered(HotKeyRegisterResult.Handle(id, numericId))
    }

    /** モジュール id を指定して登録解除（見つからなければ false）。 */
    @OptIn(ExperimentalForeignApi::class)
    fun unregister(id: String): Boolean {
        val numericId = entries.entries.firstOrNull { it.value.id == id }?.key ?: return false
        entries[numericId]?.ref?.let { platform.carbon.UnregisterEventHotKey(it) }
        entries.remove(numericId)
        failedIds.remove(id)
        return true
    }

    /** 全解除（終了処理・自己検証用。テーブルと衝突一覧も空にする）。 */
    @OptIn(ExperimentalForeignApi::class)
    fun unregisterAll() {
        for (e in entries.values) e.ref?.let { platform.carbon.UnregisterEventHotKey(it) }
        entries.clear()
        failedIds.clear()
        suspended = false
    }

    /**
     * 全キーを一時退避（**ショートカット録音中**に呼ぶ・Swift 版と同仕様）。
     * Carbon ホットキーはキーウィンドウより手前でキーを消費するため、録音コントロールへ
     * キーを届けるには解除が要る。復帰は [resumeAll]。
     */
    @OptIn(ExperimentalForeignApi::class)
    fun suspendAll() {
        if (suspended) return
        suspended = true
        for (e in entries.values) {
            e.ref?.let { platform.carbon.UnregisterEventHotKey(it) }
            e.ref = null
        }
    }

    /** 退避から復帰。再登録に失敗した id を返す（他所に取られた分・衝突表示用）。 */
    @OptIn(ExperimentalForeignApi::class)
    fun resumeAll(): List<String> {
        if (!suspended) return emptyList()
        val failedNow = mutableListOf<String>()
        for (e in entries.values) {
            if (e.ref != null) continue
            if (registerCarbonKey(e) == 0) {
                failedIds.remove(e.id)
            } else {
                if (e.id !in failedIds) failedIds.add(e.id)
                failedNow.add(e.id)
            }
        }
        suspended = false
        return failedNow
    }

    // ---- 内部 ----

    /** `RegisterEventHotKey` 1 件分（初回登録と resumeAll 再登録で共有）。成功で status 0。 */
    @OptIn(ExperimentalForeignApi::class)
    private fun registerCarbonKey(entry: Entry): Int = memScoped {
        val hotKeyId = cValue<platform.carbon.EventHotKeyID> {
            signature = SIGNATURE
            id = entry.numericId
        }
        val refVar = alloc<platform.carbon.EventHotKeyRefVar>()
        val status = platform.carbon.RegisterEventHotKey(
            entry.keyCode, entry.modifiers, hotKeyId,
            platform.carbon.GetEventDispatcherTarget(), 0u, refVar.ptr,
        )
        if (status == 0) entry.ref = refVar.value
        status
    }

    /** イベントハンドラは 1 回だけインストール（全キー共通の受け口・Swift 版と同様）。 */
    @OptIn(ExperimentalForeignApi::class)
    private fun installEventHandlerIfNeeded() {
        if (installedHandlerRef != null) return
        memScoped {
            val eventType = alloc<platform.carbon.EventTypeSpec>()
            eventType.eventClass = platform.carbon.kEventClassKeyboard
            eventType.eventKind = platform.carbon.kEventHotKeyPressed
            val outRef = alloc<platform.carbon.EventHandlerRefVar>()
            val status = platform.carbon.InstallEventHandler(
                platform.carbon.GetEventDispatcherTarget(), hotKeyEventHandler,
                1u, eventType.ptr, null, outRef.ptr,
            )
            if (status == 0) installedHandlerRef = outRef.value
        }
    }

    /// C コールバック側の入口（同パッケージのトップレベル [hotKeyEventHandler] が呼ぶ）。
    @OptIn(ExperimentalForeignApi::class)
    internal fun dispatchHotKeyPressed(event: platform.carbon.EventRef?) {
        event ?: return
        memScoped {
            val hotKeyId = alloc<platform.carbon.EventHotKeyID>()
            val status = platform.carbon.GetEventParameter(
                event,
                platform.carbon.kEventParamDirectObject,
                platform.carbon.typeEventHotKeyID,
                null, sizeOf<platform.carbon.EventHotKeyID>().toULong(), null, hotKeyId.ptr,
            )
            if (status != 0) return@memScoped
            val entry = entries[hotKeyId.id] ?: return@memScoped
            firedCountMap[entry.id] = (firedCountMap[entry.id] ?: 0) + 1
            entry.handler()
        }
    }
}

/// Carbon C コールバックのトランポリン（`staticCFunction` はキャプチャ不可 →
/// トップレベルから [BindHotKeys] の状態を参照する。demo で実証済みの形状）。
@OptIn(ExperimentalForeignApi::class)
internal val hotKeyEventHandler: platform.carbon.EventHandlerUPP? =
    staticCFunction {
        _: platform.carbon.EventHandlerCallRef?, event: platform.carbon.EventRef?,
        _: kotlinx.cinterop.CPointer<out kotlinx.cinterop.CPointed>? ->
        BindHotKeys.dispatchHotKeyPressed(event)
        0 // noErr
    }
