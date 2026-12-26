package app.konpeto.konpetools.ui.components

import platform.AppKit.NSEvent
import platform.AppKit.NSEventMaskKeyDown
import platform.AppKit.NSButton

/// グローバルホットキーの一時退避口（D-3・正 ShortcutRecorder の `HotKeyCenter.suspendAll()/
/// resumeAll()` 呼び出し位置の 1:1 対応）。実装本体は bind の `BindHotKeys`（facade 実装済み）
/// で、**結線は shell/uimods の SettingsModule**（ui は bind を知らない・依存方向維持）。
/// 録音中に退避しないと、Carbon がキーを先に消費して録音コントロールへ届かず、しかも
/// タイル等が発火する（正のコメントと同じ理由）。
interface HotKeyBackoff {
    /// 全ホットキー退避（録音開始時）。
    fun suspendAll()

    /// 退避から復帰（録音終了時・スロット実解除時だけ呼ばれる）。
    fun resumeAll()
}

/// ショートカット録音部品（Swift 側 ShortcutRecorder の K/N 版・P2 で components 化）。
///
/// 「クリック → 次のキー入力を capture」を `NSEvent.addLocalMonitorForEvents`
/// （**局所イベント監視**。このアプリに届いたキーだけ見える・権限不要）で実装する。
/// グローバルホットキー（Carbon RegisterEventHotKey）は :bind / shell/system（B）の領域で、
/// ここでは使わない — ただし正と同様 **録音中の退避/復帰**は本部品が担う（D-3・下記）。
///
/// 出力の意味（D-11 の解釈境界）: `onChange` の `modifiers` は **NSEvent の modifierFlags**
/// （UI が拾った生の値）。Carbon 生値への換算（RegisterEventHotKey が欲しい形）は
/// 結線側（shell/uimods の SettingsModule）の責務。
///
/// Swift 側からの教訓を反映（doc/kb-hotkey-recorder.md）:
/// - 録音は同時 1 本（正の `Self.recording` 単一スロットと同様、companion が保持者）
/// - **退避の対（D-3）**: `start()` が旧保有者を stop → スロット引き受け → suspendAll、
///   `stop()` が **スロット実保有者のときだけ** resumeAll。確定/Esc/差し替え/窓 closure
///   （SettingsFormWindow.windowShouldClose → cancelActiveRecording）どの経路も必ず
///   stop() を通る構造なので、suspend と resume は必ず対になる。正も stopRecording()
///   確定前に呼ぶ順序で同一（コールバック内で例外が出てもう resume 済み）
/// - Esc 中止は成功経路（onChange）を通さない → onCancel を分ける
/// - 修飾キー単体押下は採らない（⌃⌥⌘ のいずれかと組むこと。⇧ 単独不可・併用可）
/// - 空白系は採らない（D-11・正 `!key.isWhitespace` と同条件。イベント自体は消費）
class KeyRecorder(
    /// 表示に使うボタン（title を書き換える）。
    private val button: NSButton,
    /// 録音成功時: (keyCode, NSEvent 修飾キービット, 表示文字列)。
    private val onChange: (keyCode: Long, modifiers: ULong, display: String) -> Unit,
    /// Esc 中止時（onChange は発火しない）。
    private val onCancel: () -> Unit,
) {
    /// 直近の確定表示（ロールバック用の保持も兼ねる）。
    var display: String = ""
        set(value) {
            field = value
            button.title = if (value.isEmpty()) PLACEHOLDER else value
        }

    /// 局所監視のハンドル。removeMonitor に渡す。
    private var monitor: Any? = null

    /// 正 `Self.isRecording` 対応の独立フラグ。monitor の成否でなく「録音区間」そのものを
    /// 表す（headless で monitor が張れない環境でも start/stop の意味論と退避の対が
    /// 崩れないように、正と同じくフラグ側で持つ）。
    private var recording = false

    val isRecording: Boolean get() = recording

    /// 録音開始。既に録音中なら冪等（ボタン二押しガード・正 `guard !isRecording`）。
    fun start() {
        if (recording) return
        // 正 startRecording と同順: 旧スロットを stop（向こうの resumeAll が走る）→
        // スロット引き受け → suspendAll。取り合いでも suspend/resume の対は崩れない。
        active?.stop()
        active = this
        backoff?.suspendAll()
        recording = true
        button.title = RECORDING_TITLE
        // 局所監視: マスクは keyDown のみ。ハンドラが nil を返すとイベントは
        // それ以上（後続 monitor・デフォルトレスポンダ）へ渡らない = 「飲み込む」。
        // headless（`--selftest` は窓を開かない／イベント環境なし）でも登録自体は
        // 試みるが、万一失敗しても録音状態機械（退避の対）を壊さないよう try で守る
        // （退避は既に適用済み・monitor 張れなくても stop で対の resume は保証される）。
        monitor = try {
            NSEvent.addLocalMonitorForEventsMatchingMask(NSEventMaskKeyDown) { event ->
                handle(event)
            }
        } catch (e: Throwable) {
            null
        }
    }

    /// 録音中止・確定共用の後始末。monitor は必ず外す（張りっぱなしだと全キーを捕まえる）。
    /// **スロット実保有者だけが resumeAll する**（正 stopRecording の `Self.recording === self`
    /// ガード 1:1）。冪等: 二重 stop で resume が二重に走ることはない。
    fun stop() {
        recording = false
        monitor?.let { NSEvent.removeMonitor(it) }
        monitor = null
        button.title = if (display.isEmpty()) PLACEHOLDER else display
        if (active === this) {
            active = null
            backoff?.resumeAll()
        }
    }

    /// 監視ハンドラ本体。返り値 nil = イベント消費、event = 素通し。
    /// 録音中に届いたキーは正同様すべて消費する（確定不成立でもアプリ側に流さない）。
    private fun handle(event: NSEvent?): NSEvent? {
        val consumed = processKey(
            keyCode = event?.keyCode?.toLong() ?: -1L,
            flags = event?.modifierFlags ?: 0uL,
            chars = event?.charactersIgnoringModifiers,
        )
        return if (consumed) null else event
    }

    /// 採否・確定の本体（NSEvent から切り出した決定論的核・`--selftest` が直接叩く）。
    /// 返り値 true = イベント消費（正の `return nil` 相当）。
    internal fun processKey(keyCode: Long, flags: ULong, chars: String?): Boolean {
        if (keyCode == ESC_KEYCODE) { // Esc = 中止（成功経路は通さない）
            stop()
            onCancel()
            return true
        }
        // 修飾なし単発キーは採らないが消費はする（正 guard → return nil と同じ）
        if ((flags and KeySymbols.acceptModifierMask) == 0uL) return true
        // K/N は NSString* を Kotlin String として出す（NSString の length を見ないで済む）
        val keyChar = chars?.firstOrNull() ?: return true
        // D-11: 正 `!key.isWhitespace` と同条件（Tab・改行・スペース等の空白系は不採。
        // イベント自体は消費してアプリ側に流さない）。Kotlin Char.isWhitespace は
        // Unicode White_Space 系を包含（Swift Character.isWhitespace と実務上同範囲）
        if (keyChar.isWhitespace()) return true
        stop() // 確定前に stop（= resume 済み）。正も stopRecording → onChange の順
        val text = KeySymbols.displayString(flags, keyChar)
        display = text
        onChange(keyCode, flags, text)
        return true
    }

    companion object {
        private const val PLACEHOLDER = "ショートカットを記録"
        private const val RECORDING_TITLE = "キーを押してください…（Esc で中止）"
        private const val ESC_KEYCODE = 53L

        /// 単一スロットの保有者（正 `Self.recording` 相当）。
        private var active: KeyRecorder? = null

        /// ホットキー退避口（D-3）。既定 null = 退避なし（デモ/headless は素で動く）。
        /// 製品結線は shell/uimods SettingsModule が bind facade を登録する。
        var backoff: HotKeyBackoff? = null

        /// 窓 closure 時に録音中なら中止（正 `ShortcutRecorder.cancelActiveRecording` 1:1）。
        /// 中止は必ず stop() を通るので resumeAll が対で走る。
        fun cancelActiveRecording() {
            active?.stop()
        }
    }
}
