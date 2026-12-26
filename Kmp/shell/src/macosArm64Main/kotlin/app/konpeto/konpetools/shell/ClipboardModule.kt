// クリップボード記録モジュール（所有: 司会・P2）。
// Swift ClipboardHistoryModule（メイン Timer ポーリング）+ PasteEngine（書き戻し+⌘V 自動送出）
// のシェル側結線。記録のルール（trim・一意・move-to-front・件数上限）は core HistoryStore が
// 全て持っており、ここでは「OS との接続」と「周期」だけ提供する。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindAccessibility
import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.HistoryStore
import app.konpeto.konpetools.core.api.PasteboardBridge
import app.konpeto.konpetools.ui.components.HistoryRowSource
import app.konpeto.konpetools.ui.components.HistoryRowSourceFn
import app.konpeto.konpetools.ui.components.installTargetAction
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreGraphics.CGEventCreateKeyboardEvent
import platform.CoreGraphics.CGEventPost
import platform.CoreGraphics.CGEventSetFlags
import platform.CoreGraphics.kCGEventFlagMaskCommand
import platform.CoreGraphics.kCGHIDEventTap
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSTimer
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time

private const val TAG_CLIP = "konpe-shell-clip"

/** kVK_ANSI_V（Carbon と同じ仮想キーコード。CGEvent 送出でも同じ値を使う）。 */
private const val KEYCODE_V: UShort = 9u

/// クリップボード記録 + 履歴からの貼り出し。履歴窓へのデータ供給は [rowSource] 経由
/// （NSObject を継ぐため Kotlin interface を直接 implement しない — C のアダプタを使用）。
///
/// 前提: **メインスレッド（NSApp の RunLoop）でのみ触る**（Swift 契約写し）。
/// ポーリングは installTargetAction（C の trampoline）を selector にした NSTimer。
@OptIn(ExperimentalForeignApi::class)
class ClipboardModule(
    private val bridge: PasteboardBridge,
    val store: HistoryStore,
    private val settings: AppSettings,
) : NSObject() {

    /** 前回ポーリングで見たとある changeCount（変化判定の基準）。 */
    private var lastChangeCount: Int = bridge.changeCount
    private var timer: NSTimer? = null

    /** 追加发生时の再描画フック（ShellApplication が履歴窓 refresh を入れる）。 */
    var onHistoryChanged: (() -> Unit)? = null

    /** 記録開始。changeCount は「今」で初期化するので、起動前にコピーしていたものは取らない
     *  （Swift 同款の起動時挙動）。 */
    fun start() {
        store.load()
        lastChangeCount = bridge.changeCount
        pollOnce() // load 直後の取りこぼし防止（初回は self フラグ判定で通常 no-op）
        val sel = installTargetAction(this, "konpeClipPoll:") { pollOnce() }
        // 設定のポーリング間隔（散在リテラル禁止: core AppSettings.pollInterval が正）
        // D-1 是正（2026-12-27・差分表）: scheduledTimer は default モード専用で、
        // **メニューを開いている間ポーリングが止まる**回帰があった。正と同じく
        // common モードへ明示登録する（正 ClipboardHistoryModule:
        // `RunLoop.main.add(timer, forMode: .common)`）
        val t = NSTimer.timerWithTimeInterval(
            settings.pollInterval, // 位置引数（K/N 生成のシグネチャに合わせる）
            this,
            sel,
            null,
            true,
        )
        NSRunLoop.currentRunLoop.addTimer(t, NSRunLoopCommonModes) // main スレッドで install（実績ある導出形）
        timer = t
        println("$TAG_CLIP started: store=${store.count} 件・interval=${settings.pollInterval}s")
    }

    /** 記録タイマーが生存中か（自己検査・診断用）。 */
    val isRunning: Boolean get() = timer != null

    fun stop() {
        timer?.invalidate()
        timer = null
    }

    /** 1 ポーリング分。changeCount が変わっていたときだけ読む（D-5）。 */
    fun pollOnce() {
        // 設定で件数上限を変えたらその場反映（SettingsModule は store を持たないため
        // ポーリングに乗せるのが一番少ない結線で済む）
        if (store.maxCount != settings.maxHistoryCount) {
            store.updateMaxCount(settings.maxHistoryCount)
        }
        val current = bridge.changeCount
        if (current == lastChangeCount) return
        lastChangeCount = current
        val text = bridge.stringForRecord() ?: return
        if (store.add(text)) {
            onHistoryChanged?.invoke()
        }
    }

    // MARK: - 貼り出し（PasteEngine 相当）

    /**
     * 選んだ履歴をペーストボードへ戻し、履歴上でも最新へ繰り上げる。
     * アクセシビリティ権限があれば ⌘V を自動送出し、無ければ送出しない（手動 ⌘V に委ねる。
     * Swift PasteEngine の「持って初めて効く」設計の写し）。
     */
    fun returnToPasteboard(text: String): Boolean {
        bridge.writeForPaste(text)
        store.add(text) // move-to-front（self 目印付きなので記録ループはしない）
        onHistoryChanged?.invoke()
        return true
    }

    fun selectAndSend(text: String) {
        returnToPasteboard(text)
        if (BindAccessibility.isTrusted()) {
            sendCmdV()
        }
        // 未許可: 送出しない（初回誘導ダイアログの結線は AX タイル結線ラウンドでまとめる）
    }

    /** CGEvent で ⌘V を送出（kCGHIDEventTap）。V=9u。
     *  selectAndSend 直後だと履歴パネルがまだ key で、キーストロークが前面アプリに
     *  届かないため小遅延後に送る。遅延は**正 PasteEngine と同じ 60ms**
     *  （D-2 是正 2026-12-27・差分表: 移植時 150ms で「Swift と同じ」コメントの誤記だった。
     *  正 `DispatchQueue.main.asyncAfter(deadline: .now() + 0.06)`）。 */
    private fun sendCmdV() {
        dispatch_after(dispatch_time(0uL, 60_000_000L), dispatch_get_main_queue()) {
            val down = CGEventCreateKeyboardEvent(null, KEYCODE_V, true)
            val up = CGEventCreateKeyboardEvent(null, KEYCODE_V, false)
            if (down != null && up != null) {
                CGEventSetFlags(down, kCGEventFlagMaskCommand)
                CGEventSetFlags(up, kCGEventFlagMaskCommand)
                CGEventPost(kCGHIDEventTap, down)
                CGEventPost(kCGHIDEventTap, up)
            }
        }
    }

    // MARK: - 履歴窓への実データ供給（C components のアダプタ経由）

    /** 履歴窓（HistoryPanel）に渡すデータソース。store の新しい順リストをそのまま見せる。 */
    val rowSource: HistoryRowSource = HistoryRowSourceFn(
        rows = { store.count },
        text = { i -> store.items.getOrNull(i)?.text ?: "" },
    )
}
