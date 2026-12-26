package app.konpeto.konpetools.ui.demo

import platform.AppKit.NSEvent
import platform.AppKit.NSEventMaskKeyDown
import platform.AppKit.NSButton

/// 録音部品のデモ（Swift 側 ShortcutRecorder の K/N 版・P1-C）。
///
/// 「クリック → 次のキー入力を capture」を `NSEvent.addLocalMonitorForEvents`
/// （**局所イベント監視**。このアプリに届いたキーだけ見える・権限不要）で実装する。
/// グローバルホットキー（Carbon）は :bind 領域なので本デモでは使わない（plan P1-C）。
///
/// Swift 側からの教訓を反映（doc/kb-hotkey-recorder.md）:
/// - 録音は同時 1 本。2 つの local monitor が同じキーを二度食べる事故の回避
///   → 所有側（設定窓）で単一スロット管理し、開始時に旧録音を中止する
/// - Esc 中止は成功経路（onChange）を通さない → onCancel を分ける
/// - 修飾キー単体押下は採らない（⌃⌥⌘ のいずれかと組むこと）
internal class LocalKeyRecorder(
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

    /// 局所監視のハンドル。null でない間が「録音中」。removeMonitor に渡す。
    private var monitor: Any? = null

    val isRecording: Boolean get() = monitor != null

    /// 録音開始。既に録音中なら冪等（ボタン二押しガード）。
    fun start() {
        if (isRecording) return
        button.title = RECORDING_TITLE
        // 局所監視: マスクは keyDown のみ。ハンドラが nil を返すとイベントは
        // それ以上（後続 monitor・デフォルトレスポンダ）へ渡らない = 「飲み込む」。
        monitor = NSEvent.addLocalMonitorForEventsMatchingMask(NSEventMaskKeyDown) { event ->
            handle(event)
        }
    }

    /// 録音中止・確定共用の後始末。monitor は必ず外す（張りっぱなしだと全キーを捕まえる）。
    fun stop() {
        monitor?.let { NSEvent.removeMonitor(it) }
        monitor = null
        button.title = if (display.isEmpty()) PLACEHOLDER else display
    }

    /// 監視ハンドラ本体。返り値 nil = イベント消費、event = 素通し。
    private fun handle(event: NSEvent?): NSEvent? {
        val keyCode = event?.keyCode?.toLong() ?: -1L
        val flags = event?.modifierFlags ?: 0uL
        if (keyCode == ESC_KEYCODE) { // Esc = 中止（成功経路は通さない）
            stop()
            onCancel()
            return null
        }
        val hasModifier = (flags and MODIFIER_ACCEPT_MASK) != 0uL
        if (!hasModifier) return null // 修飾なし単発キーは「ショートカット」として採らない
        // K/N は NSString* を Kotlin String として出す（NSString の length を見ないで済む）
        val keyChar = event?.charactersIgnoringModifiers?.firstOrNull()
        if (keyChar == null || keyChar == ' ') return null
        stop()
        val text = displayString(flags, keyChar)
        display = text
        onChange(keyCode, flags, text)
        return null // 録音に使ったキーはアプリ側ショートカットとして再発火させない
    }

    /// 表示文字列（⌃⌥⇧⌘ 順 + キー記号）。Swift 側 ShortcutRecorder.displayString 相当。
    private fun displayString(flags: ULong, key: Char): String {
        val sb = StringBuilder()
        for ((symbol, bit) in DemoSettings.modifierSymbols) {
            if (flags and bit != 0uL) sb.append(symbol)
        }
        return sb.append(keySymbol(key)).toString()
    }

    companion object {
        private const val PLACEHOLDER = "ショートカットを記録"
        private const val RECORDING_TITLE = "キーを押してください…（Esc で中止）"
        private const val ESC_KEYCODE = 53L

        /// 「採る」に必要な修飾キー（⌃⌥⌘。⇧ 単独は不可・併用は上の表示側で通る）。
        private val MODIFIER_ACCEPT_MASK: ULong =
            DemoSettings.modifierSymbols
                .filter { it.first != SYMBOL_SHIFT }
                .fold(0uL) { acc, entry -> acc or entry.second }

        /// 矢印キー等の charactersIgnoringModifiers は私的領域コード（0xF7xx）。
        /// そのまま表示するとグリフ無く「?」になる（kb-hotkey-recorder 実測）→ 記号マップ。
        /// 記号は `\u` エスケープ（ソースバイト符号化に依存しない・ラウンド 2 対策）。
        private fun keySymbol(key: Char): String = when (key.code) {
            0xF700 -> "\u2191" // ↑
            0xF701 -> "\u2193" // ↓
            0xF702 -> "\u2190" // ←
            0xF703 -> "\u2192" // →
            0x7F -> "\u232B" // ⌫
            0x0D, 0x03 -> "\u21A9" // ↩
            0x09 -> "\u21E5" // ⇥
            else -> key.uppercase()
        }
    }
}

