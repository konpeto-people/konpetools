package app.konpeto.konpetools.ui.demo

/// デモ用のダミー設定モデル。P1 は :core 非依存（plan の「依存禁止」）だったので、
/// 実設定の代わりに値を保持するだけの壁。UI 部品への結線は [DemoSettingsTarget] 経由。
/// 製品側は `shell/uimods` の `SettingsModule` が core の `AppSettings`（CFPreferences 穴）へ
/// 同じ口で結線する（P2 R1）。
class DemoSettings {

    /// 履歴の件数上限。デモ範囲は 1..100（製品範囲は Core の 1..2000）。
    var maxHistoryCount: Long = 50L

    /// ログイン時起動（デモではファイルを書かない只是非）。
    var autostartEnabled: Boolean = false

    /// 録音部品が保持するショートカット表示（例 "⌥⌘U"）。初期値は [DEMO_DEFAULT_SHORTCUT]。
    var recordedShortcut: String = DEMO_DEFAULT_SHORTCUT

    /// 上限クランプ。全経路（フィールド Enter・stepper）からここを通す。
    fun clampCount(raw: Long): Long = raw.coerceIn(1L, 100L)
}
