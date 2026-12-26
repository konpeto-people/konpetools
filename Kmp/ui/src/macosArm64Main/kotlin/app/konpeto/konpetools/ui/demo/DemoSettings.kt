package app.konpeto.konpetools.ui.demo

/// 表示用キー記号。**`\u` エスケープで固定する**（実機反馈ラウンド 2・「⌥⌘U」が
/// 「で発U」と化けた mojibake 対策）。こうすると表示文字列がソースファイルの
/// バイト符号化チェーン（エディタ→コンパイラ読み込み→定数埋め込み）から
/// 独立し、壊れる余地がなくなる。`--selftest` の strcheck が往復不変を機械検証する。
///
/// Apple HIG のキー記号: U+2303 ⌃ / U+2325 ⌥ / U+21E7 ⇧ / U+2318 ⌘。
internal const val SYMBOL_CONTROL = "\u2303"
internal const val SYMBOL_OPTION = "\u2325"
internal const val SYMBOL_SHIFT = "\u21E7"
internal const val SYMBOL_COMMAND = "\u2318"

/// デモ既定のショートカット表示（⌥⌘U）。記号と同じくエスケープ構築（ラウンド 2 対策）。
internal const val DEFAULT_SHORTCUT_DISPLAY = SYMBOL_OPTION + SYMBOL_COMMAND + "U"

/// デモ用のダミー設定モデル。P1 は :core 非依存（plan の「依存禁止」）なので、
/// 実設定（AppSettings/CFPreferences）の代わりに値を保持するだけの壁。
/// P2 で shell 結線時に本物の設定モデルへ差し替える想定。
internal class DemoSettings {

    /// 履歴の件数上限。Swift 側 AppSettings.maxHistoryCountRange と同じ 1..100 をデモ範囲とする。
    var maxHistoryCount: Long = 50L

    /// ログイン時起動（デモではファイルを書かない只是非）。
    var autostartEnabled: Boolean = false

    /// 録音部品が保持するショートカット表示（例 "⌥⌘U"）。初期値はデモ既定
    /// （[DEFAULT_SHORTCUT_DISPLAY]。文字リテラルでなくエスケープ構築・ラウンド 2 対策）。
    var recordedShortcut: String = DEFAULT_SHORTCUT_DISPLAY

    /// 上限クランプ。全経路（フィールド Enter・stepper・reset）からここを通す
    /// （kb-hotkey-recorder の「clamp は全経路数える」教訓のデモ実装）。
    fun clampCount(raw: Long): Long = raw.coerceIn(1L, 100L)

    companion object {
        /// 表示記号 ⇔ NSEvent 修飾キービット（Swift 側 ShortcutRecorder.modifierSymbols 相当の
        /// 単一データ源。Apple HIG 順 ⌃⌥⇧⌘。記号は [SYMBOL_*] エスケープ定数）。
        val modifierSymbols: List<Pair<String, ULong>> = listOf(
            SYMBOL_CONTROL to platform.AppKit.NSEventModifierFlagControl.toULong(),
            SYMBOL_OPTION to platform.AppKit.NSEventModifierFlagOption.toULong(),
            SYMBOL_SHIFT to platform.AppKit.NSEventModifierFlagShift.toULong(),
            SYMBOL_COMMAND to platform.AppKit.NSEventModifierFlagCommand.toULong(),
        )
    }
}
