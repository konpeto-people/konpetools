package app.konpeto.konpetools.ui.demo

import app.konpeto.konpetools.ui.components.HistoryRowSource
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.SettingsFormTarget

/// デモ既定のショートカット表示（⌥⌘U。記号は components の [KeySymbols] を経由し、
/// ソースバイト符号化に依存しない `\u` エスケープで構築 — P1-REPORT §8 の mojibake 対策）。
const val DEMO_DEFAULT_SHORTCUT = KeySymbols.OPTION + KeySymbols.COMMAND + "U"

/// [SettingsFormTarget] のダミー実装（P1 のデモ用壁。保存先は [DemoSettings] のメモリ値のみ）。
/// 製品結線（CFPreferences/NSUserDefaults 実穴）は `shell/uimods` の `SettingsModule`。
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

    /// 録音確定の受け取り（ダミー保存: 表示文字列だけ保持）。
    override fun commitShortcut(keyCode: Long, modifiers: ULong, display: String) {
        settings.recordedShortcut = display
    }

    /// ショートカットをデモ既定へ戻す。
    override fun resetShortcut() {
        settings.recordedShortcut = DEMO_DEFAULT_SHORTCUT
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
