package app.konpeto.konpetools.ui.demo

import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.ui.components.HistoryRowSource
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.SettingsFormTarget
import app.konpeto.konpetools.ui.components.SettingsTilingRow

/// デモ既定のショートカット表示（⌥⌘U。記号は components の [KeySymbols] を経由し、
/// ソースバイト符号化に依存しない `\u` エスケープで構築 — P1-REPORT §8 の mojibake 対策）。
const val DEMO_DEFAULT_SHORTCUT = KeySymbols.OPTION + KeySymbols.COMMAND + "U"

/// [SettingsFormTarget] のダミー実装（P1 のデモ用壁。保存先は [DemoSettings] のメモリ値のみ）。
/// 製品結線（CFPreferences/NSUserDefaults 実穴）は `shell/uimods` の `SettingsModule`。
/// P2-V の 5 タブ化に対応（タイル/メニューバー表示/プレゼン/ヘルプの口もダミー実装）。
class DemoSettingsTarget(private val settings: DemoSettings) : SettingsFormTarget {

    /// 件数上限（メモリのみ・即反映）。
    override var maxHistoryCount: Long
        get() = settings.maxHistoryCount
        set(value) {
            settings.maxHistoryCount = value
        }

    /// ショートカット表示（未設定フォールバック = デモ既定 ⌥⌘U）。
    override val shortcutDisplay: String get() = settings.recordedShortcut

    /// ログイン時起動（デモではファイルを書かない只是非）。
    override var autostartEnabled: Boolean
        get() = settings.autostartEnabled
        set(value) {
            settings.autostartEnabled = value
        }

    /// 件数 clamp（全経路ここを通す — kb-hotkey-recorder 教訓のデモ実装）。
    override fun clampCount(raw: Long): Long = settings.clampCount(raw)

    /// 録音確定の受け取り（ダミー保存: 表示文字列だけ保持）。デモは常に成功。
    override fun commitShortcut(keyCode: Long, modifiers: ULong, display: String): Boolean {
        settings.recordedShortcut = display
        return true
    }

    /// ショートカットをデモ既定へ戻す。
    override fun resetShortcut() {
        settings.recordedShortcut = DEMO_DEFAULT_SHORTCUT
    }

    // MARK: - タブ「タイルショートカット」（デモ 5 行・既定キーなし行を 1 行含む）

    override val tilingRows: List<SettingsTilingRow> = DemoSettings.DEMO_TILING_DEFAULTS.map { (id, pair) ->
        SettingsTilingRow(
            id = id,
            label = DEMO_TILING_LABELS[id] ?: id,
            tile = pair.first,
            hasDefaultKey = pair.second != null,
            defaultDisplay = pair.second,
        )
    }

    /// 実効キー表示（録音済みは上書き値、未録音は既定）。
    override fun tilingDisplays(): Map<String, String> = LinkedHashMap<String, String>().apply {
        for (row in tilingRows) {
            put(row.id, settings.tilingDisplays[row.id] ?: row.defaultDisplay ?: "未設定")
        }
    }

    /// タイル録音確定。[DemoSettings.tilingConflictKey] と同じ keyCode のときだけ
    /// 失敗（false）を再現し、窓のロールバック経路を検証できるようにする。
    override fun commitTilingShortcut(id: String, keyCode: Long, modifiers: ULong, display: String): Boolean {
        if (settings.tilingConflictKey != null && settings.tilingConflictKey == keyCode) return false
        settings.tilingDisplays[id] = display
        return true
    }

    /// 「既定」= 録音上書きを消して既定表示へ。既定キーなし行の「解除」= 未設定へ。
    override fun resetTilingShortcut(id: String): Boolean {
        settings.tilingDisplays.remove(id)
        return true
    }

    override var tilingDragRestoreEnabled: Boolean
        get() = settings.dragRestoreEnabled
        set(value) {
            settings.dragRestoreEnabled = value
        }

    // MARK: - タブ「メニューバー表示」/「プレゼンツール」/「ヘルプ」（メモリのみ）

    override var batteryMenuBarEnabled: Boolean
        get() = settings.batteryMenuBarEnabled
        set(value) {
            settings.batteryMenuBarEnabled = value
        }

    override var presentationPort: Long
        get() = settings.presentationPort
        set(value) {
            settings.presentationPort = value
        }

    override val presentationPortRange: LongRange get() = 1024L..65535L

    override var presentationBaseURLOverride: String?
        get() = settings.presentationBaseURLOverride
        set(value) {
            settings.presentationBaseURLOverride = value?.takeIf { it.isNotEmpty() }
        }

    override var presentationAutoOpenHost: Boolean
        get() = settings.presentationAutoOpenHost
        set(value) {
            settings.presentationAutoOpenHost = value
        }

    /// デモの保存先注記（製品は core `PresentationDefaults.AUTOSAVE_RELATIVE_PATH` の写し）。
    override val presentationAutosavePath: String
        get() = "Library/Application Support/KonpeTools/lt/autosave.json"

    /// ヘルプ行（デモは静的な壁。製品結線では version/modules/count/hotkey を出す）。
    override fun helpLines(): List<String> = listOf(
        "KonpeTools K/N UI デモ（P2-V・5タブ検査台）",
        "履歴 ${historyRowCount()} 件 / 件数上限 ${settings.maxHistoryCount}",
        "履歴ショートカット $shortcutDisplay / タイル録音 ${settings.tilingDisplays.size} 件",
    )

    override var debugLogEnabled: Boolean
        get() = settings.debugLogEnabled
        set(value) {
            settings.debugLogEnabled = value
        }

    private fun historyRowCount(): Int = DummyHistorySource().rowCount()

    companion object {
        /// デモタイル行のラベル（表示名。id は不変・表示は変更可の Swift 約束の真似事）。
        private val DEMO_TILING_LABELS = mapOf(
            "demo-tile-left" to "左半分",
            "demo-tile-right" to "右半分",
            "demo-tile-topleft" to "左上 1/4",
            "demo-tile-max" to "最大化",
            "demo-tile-third-left" to "左 1/3",
        )
    }
}

/// 履歴のダミーデータソース（デモ 5 行）。製品結線では shell/uimods 側の実データ source に
/// 差し替わる（クリップボード結線は次ラウンド）。
class DummyHistorySource : HistoryRowSource {
    override fun rowCount(): Int = ROWS
    override fun textAt(index: Int): String = "ダミー履歴 ${index + 1} — Kotlin/Native × AppKit interop"

    companion object {
        private const val ROWS = 5
    }
}
