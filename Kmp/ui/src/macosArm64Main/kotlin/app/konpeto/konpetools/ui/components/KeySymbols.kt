package app.konpeto.konpetools.ui.components

/// キー記号と NSEvent 修飾キービットの対応（単一データ源）。
///
/// 記号はすべて **`\u` エスケープで構築**する。ソースファイルのバイト符号化チェーン
/// （エディタ→コンパイラ読み込み→定数埋め込み）から表示文字列を独立させるためで、
/// 実機 mojibake（「⌥⌘U」→「で発U」）への恒久対策（P1-REPORT §8）。
/// `ui/demo` の `strcheck` が「定数埋め込み→NSString→部品往復」の codepoint 不変を検証する。
object KeySymbols {
    /// U+2303 ⌃（control）。
    const val CONTROL = "\u2303"

    /// U+2325 ⌥（option）。
    const val OPTION = "\u2325"

    /// U+21E7 ⇧（shift）。
    const val SHIFT = "\u21E7"

    /// U+2318 ⌘（command）。
    const val COMMAND = "\u2318"

    /// 表示記号 ⇔ NSEvent 修飾キービット（Swift 側 ShortcutRecorder.modifierSymbols 相当の
    /// 単一データ源。Apple HIG 順 ⌃⌥⇧⌘）。
    val modifierSymbols: List<Pair<String, ULong>> = listOf(
        CONTROL to platform.AppKit.NSEventModifierFlagControl,
        OPTION to platform.AppKit.NSEventModifierFlagOption,
        SHIFT to platform.AppKit.NSEventModifierFlagShift,
        COMMAND to platform.AppKit.NSEventModifierFlagCommand,
    )

    /// 「採る」に必要な修飾キー（⌃⌥⌘。⇧ 単独は不可・併用は表示側で通る）。
    val acceptModifierMask: ULong =
        modifierSymbols
            .filter { it.first != SHIFT }
            .fold(0uL) { acc, entry -> acc or entry.second }

    /// 表示文字列（⌃⌥⇧⌘ 順 + キー記号）。Swift 側 displayString 相当。
    fun displayString(flags: ULong, key: Char): String {
        val sb = StringBuilder()
        for ((symbol, bit) in modifierSymbols) {
            if (flags and bit != 0uL) sb.append(symbol)
        }
        return sb.append(keySymbol(key)).toString()
    }

    /// 矢印キー等の charactersIgnoringModifiers は私的領域コード（0xF7xx）。
    /// そのまま表示するとグリフ無く「?」になる（kb-hotkey-recorder 実測）→ 記号マップ。
    /// 記号は `\u` エスケープ（ソース符号化に依存しない）。
    /// エントリは正 ShortcutRecorder.keySymbol と 1:1（D-12 で ⌦/␣ を追加:
    /// 0xF728→⌦(U+2326)・0x20→␣(U+2423)。␣ は録音経路では D-11 の空白不採で
    /// 通常たどり着かないが、正の表が持つ以上ミラーする（解析・他経路用））。
    fun keySymbol(key: Char): String = when (key.code) {
        0xF700 -> "\u2191" // ↑
        0xF701 -> "\u2193" // ↓
        0xF702 -> "\u2190" // ←
        0xF703 -> "\u2192" // →
        0xF728 -> "\u2326" // ⌦（前方削除・D-12）
        0x7F -> "\u232B" // ⌫
        0x0D, 0x03 -> "\u21A9" // ↩
        0x09 -> "\u21E5" // ⇥
        0x20 -> "\u2423" // ␣（Space・D-12）
        else -> key.uppercase()
    }
}
