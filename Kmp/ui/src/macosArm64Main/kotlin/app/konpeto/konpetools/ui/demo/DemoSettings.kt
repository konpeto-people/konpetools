package app.konpeto.konpetools.ui.demo

/// デモ用のダミー設定モデル。P1 は :core 非依存（plan の「依存禁止」）なので、
/// 実設定（AppSettings/CFPreferences）の代わりに値を保持するだけの壁。
/// P2 で shell 結線時に本物の設定モデルへ差し替える想定。
internal class DemoSettings {

    /// 履歴の件数上限。Swift 側 AppSettings.maxHistoryCountRange と同じ 1..100 をデモ範囲とする。
    var maxHistoryCount: Long = 50L

    /// ログイン時起動（デモではファイルを書かない只是非）。
    var autostartEnabled: Boolean = false

    /// 録音部品が保持するショートカット表示（例 "⌥⌘U"）。初期値はデモ既定。
    var recordedShortcut: String = "⌥⌘U"

    /// 上限クランプ。全経路（フィールド Enter・stepper・reset）からここを通す
    /// （kb-hotkey-recorder の「clamp は全経路数える」教訓のデモ実装）。
    fun clampCount(raw: Long): Long = raw.coerceIn(1L, 100L)

    companion object {
        /// 表示記号 ⇔ NSEvent 修飾キービット（Swift 側 ShortcutRecorder.modifierSymbols 相当の
        /// 単一データ源。Apple HIG 順 ⌃⌥⇧⌘）。
        val modifierSymbols: List<Pair<String, ULong>> = listOf(
            "⌃" to platform.AppKit.NSEventModifierFlagControl.toULong(),
            "⌥" to platform.AppKit.NSEventModifierFlagOption.toULong(),
            "⇧" to platform.AppKit.NSEventModifierFlagShift.toULong(),
            "⌘" to platform.AppKit.NSEventModifierFlagCommand.toULong(),
        )
    }
}
