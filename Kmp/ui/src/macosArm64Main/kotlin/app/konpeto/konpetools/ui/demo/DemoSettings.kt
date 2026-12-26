package app.konpeto.konpetools.ui.demo

import app.konpeto.konpetools.core.api.Tile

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

    /// タイル行の実効キー表示（id → "⌘←"）。録音確定/既定戻しで書き換えるダミー実効値。
    val tilingDisplays = LinkedHashMap<String, String>()

    /// 「ドラッグ時に元のウインドウサイズに戻す」のデモ値。
    var dragRestoreEnabled: Boolean = true

    /// メニューバーにバッテリー残量を出すかのデモ値。
    var batteryMenuBarEnabled: Boolean = true

    /// プレゼンツールのダミー設定（保存だけする・実サーバは結ばない）。
    var presentationPort: Long = 8765L
    var presentationBaseURLOverride: String? = null
    var presentationAutoOpenHost: Boolean = true

    /// デバッグログスイッチのデモ値。
    var debugLogEnabled: Boolean = false

    /// タイルキーの録音で**あえて衝突を再現するキー**（再現用デモ値・nil で常に成功）。
    /// 設定窓のロールバック経路（失敗→表示戻し→警告行）を gui-selftest で検証する材料。
    var tilingConflictKey: Long? = null

    /// 上限クランプ。全経路（フィールド Enter・stepper）からここを通す。
    fun clampCount(raw: Long): Long = raw.coerceIn(1L, 100L)

    /// デモタイル行の既定キー表示（デモ行の初期値）。`tilingDisplays` 経由で使う
    /// （`DEMO_TILING_DEFAULTS` を直接引く — 便利関数は表示側が持つ）。

    companion object {
        /// デモタイル行の既定キー表示（製品キー表の写しではなく**デモ用ダミー表**）。
        val DEMO_TILING_DEFAULTS: Map<String, Pair<Tile, String?>> = linkedMapOf(
            "demo-tile-left" to (Tile.LEFT_HALF to (KeySymbolsEscapes.COMMAND + "\u2190")),
            "demo-tile-right" to (Tile.RIGHT_HALF to (KeySymbolsEscapes.COMMAND + "\u2192")),
            "demo-tile-topleft" to (Tile.TOP_LEFT to (KeySymbolsEscapes.COMMAND + KeySymbolsEscapes.CONTROL + "\u2190")),
            "demo-tile-max" to (Tile.MAXIMIZED to (KeySymbolsEscapes.COMMAND + "\u2191")),
            "demo-tile-third-left" to (Tile.LEFT_THIRD to null), // 既定キーなし行（解除ボタン）
        )
    }
}

/// 記号エスケープ（KeySymbols と同じ \u 構築・demo 専有小helper・mojibake 対策）。
private object KeySymbolsEscapes {
    const val CONTROL = "\u2303"
    const val COMMAND = "\u2318"
}
