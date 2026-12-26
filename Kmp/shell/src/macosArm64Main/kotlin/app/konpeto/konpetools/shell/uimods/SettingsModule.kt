@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.uimods

import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.core.api.KeyValueStore
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.SettingsFormTarget
import platform.AppKit.NSEventModifierFlagCommand
import platform.AppKit.NSEventModifierFlagControl
import platform.AppKit.NSEventModifierFlagOption
import platform.AppKit.NSEventModifierFlagShift

/**
 * 設定窓（`ui/components` の [SettingsFormWindow]）と core の [AppSettings] を結線するモジュール
 * （P2-R1・C）。Swift 版 Utility の「出稿」思想どおり、設定窓は部品で、値の行き先はここ。
 *
 * 結線方針:
 * - **件数上限**: [AppSettings.maxHistoryCount]（1..2000 clamp・既定 200）へ直行。
 *   窓が渡す値は必ず [clampCount] を通る（散在リテラル防止・core の範囲定数を使用）
 * - **ショートカット**: 録音部品は **NSEvent modifierFlags** を渡す（KeyRecorder の契約）。
 *   ここ [AppSettings.shortcutModifiers] に保存するのは **Carbon 生値**
 *   （`RegisterEventHotKey` が欲しい形・Swift 側 `HistoryToggleShortcut.carbonModifiers` と同一体系）。
 *   NSEvent→Carbon の換算は結線側（= ここ）の責務で、UI 部品も core もビットの意味を知らない（D-11）
 * - **ログイン時起動**: AppSettings にキーは無い（Swift 版も SMAppService/LaunchAgent の実体側
 *   状態が正）。実体（LaunchAgent 登録）は shell/system（B）の領域なので、ここでは
 *   **意図のフラグを [KeyValueStore] に保存するだけ**。B はこのフラグを読み実体を合わせる。
 *   AppSettings は変更禁止（冻结）のため、キー定数はここに集約する（他処に文字列を撒かない）
 *
 * @param settings 実設定（core AppSettings。穴は [store] と同じもので注入すること）
 * @param store 生ストア（autostart フラグ用。製品 = [PreferencesKeyValueStore]、
 *              自己検証 = [MemoryKeyValueStore] を注入して実設定を汚さない）
 */
class SettingsModule(
    val settings: AppSettings,
    private val store: KeyValueStore,
) : SettingsFormTarget {

    /// 件数上限（core の clamp に委ね、UI には Long で受け渡し）。
    override var maxHistoryCount: Long
        get() = settings.maxHistoryCount.toLong()
        set(value) {
            settings.maxHistoryCount = value.toInt()
        }

    /// 保存済み表示文字列。未設定なら本番既定 ⌥⌘V（Swift `HistoryToggleShortcut` と同じ既定）。
    override val shortcutDisplay: String
        get() = settings.shortcutDisplay ?: DEFAULT_SHORTCUT_DISPLAY

    /// ログイン時起動の「意図」フラグ（実体適用は B。既定 OFF）。
    override var autostartEnabled: Boolean
        get() = store.boolean(forKey = KEY_LOGIN_LAUNCH) ?: false
        set(value) = store.setBoolean(forKey = KEY_LOGIN_LAUNCH, value = value)

    /// core の範囲定数を通す（下限 1・上限 2000・M3 実機で下限 10 クランプが不評だった経緯）。
    override fun clampCount(raw: Long): Long =
        raw.coerceIn(
            AppSettings.MAX_HISTORY_COUNT_RANGE.first.toLong(),
            AppSettings.MAX_HISTORY_COUNT_RANGE.last.toLong(),
        )

    /// 録音確定: keyCode はそのまま（kVK は NSEvent/Carbon 共通）、modifiers は
    /// NSEvent → Carbon 換算して生値保存。表示文字列は再表示用（意味は持たせない）。
    override fun commitShortcut(keyCode: Long, modifiers: ULong, display: String) {
        settings.shortcutKeyCode = keyCode.coerceIn(0L, UInt.MAX_VALUE.toLong()).toUInt()
        settings.shortcutModifiers = toCarbonModifiers(modifiers)
        settings.shortcutDisplay = display
    }

    /// 「既定に戻す」= 保存を消してシェル既定（⌥⌘V）へ（Swift の removeObject と同じ意味）。
    override fun resetShortcut() {
        settings.clearShortcut()
    }

    /// 履歴窓タイトルに添える注記（例 `（上限 200）`）。窓側は文字列を渡されるだけ。
    fun historyTitleSuffix(): String = "（上限 ${settings.maxHistoryCount}）"

    // MARK: - NSEvent ⇔ Carbon 換算（解釈境界はシェル・D-11）

    /**
     * NSEvent modifierFlags → Carbon modifiers（`RegisterEventHotKey` の要求形）。
     * 対応は ⌃⌥⇧⌘ の 4 つだけ（Carbon のショートカットで使える実用域）。
     * 値は Carbon HITypes の cmdKey/shiftKey/optionKey/controlKey（Swift 側
     * `HistoryToggleShortcut.carbonModifiers` が使っているのと同体系）。
     */
    fun toCarbonModifiers(nseventFlags: ULong): UInt {
        var carbon = 0u
        if (nseventFlags and NSEventModifierFlagCommand != 0uL) carbon = carbon or CARBON_COMMAND_KEY
        if (nseventFlags and NSEventModifierFlagShift != 0uL) carbon = carbon or CARBON_SHIFT_KEY
        if (nseventFlags and NSEventModifierFlagOption != 0uL) carbon = carbon or CARBON_OPTION_KEY
        if (nseventFlags and NSEventModifierFlagControl != 0uL) carbon = carbon or CARBON_CONTROL_KEY
        return carbon
    }

    companion object {
        /// ログイン時起動の「意図」フラグキー（実体は B の LaunchAgent。名前だけここで保持）。
        const val KEY_LOGIN_LAUNCH = "loginLaunchEnabled"

        /// 本番既定ショートカットの表示（⌥⌘V。記号は `\u` エスケープ・mojibake 対策済み）。
        val DEFAULT_SHORTCUT_DISPLAY: String = KeySymbols.OPTION + KeySymbols.COMMAND + "V"

        /// 本番既定の keyCode（kVK_ANSI_V = 9。B 側が shortcutKeyCode 未設定時に使う基準）。
        const val DEFAULT_SHORTCUT_KEY_CODE: Long = 9L

        // Carbon HITypes の修飾キー生値（cmdKey/shiftKey/optionKey/controlKey）
        const val CARBON_COMMAND_KEY = 0x0100u
        const val CARBON_SHIFT_KEY = 0x0200u
        const val CARBON_OPTION_KEY = 0x0800u
        const val CARBON_CONTROL_KEY = 0x1000u
    }
}

// MARK: - save/load 往復自己検証（facade public・main 結線は司会）

/**
 * [SettingsModule] の save/load 往復を **メモリストアで**検証する口（実設定を汚さない）。
 *
 * 検査内容:
 * 1. 件数上限の保存→再読込と clamp（0 → 下限 1 / 5000 → 上限 2000）
 * 2. ショートカット保存（⌥⌘V 相当）→ Carbon 生値（cmdKey|optionKey = 0x900）と
 *    表示文字列が保存され、**新しい AppSettings インスタンス**（= 再読込）でも同じ値
 * 3. `resetShortcut` で未設定に戻り、表示が既定（⌥⌘V）へフォールバック
 * 4. autostart フラグの OFF→ON→OFF 往復
 *
 * 司会向け結線例（Main.kt・1 行級）:
 * ```kotlin
 * val module = SettingsModule(AppSettings(PreferencesKeyValueStore()), PreferencesKeyValueStore())
 * val settingsWindow = SettingsFormWindow(target = module, /* ... */)
 * ```
 * 検証だけ走らせるなら:
 * ```kotlin
 * println(settingsModuleSelfTest())
 * ```
 */
fun settingsModuleSelfTest(): Boolean {
    val store = MemoryKeyValueStore()
    val module = SettingsModule(AppSettings(store), store)
    var ok = true

    fun check(label: String, condition: Boolean) {
        println("uimods-selftest $label = $condition")
        ok = ok && condition
    }

    // 1) 件数上限: 保存→再読込 + clamp 境界
    module.maxHistoryCount = 123L
    val reloaded = SettingsModule(AppSettings(store), store)
    check("件数上限 保存/再読込 123", reloaded.maxHistoryCount == 123L)
    check("件数上限 clamp 0→1", reloaded.clampCount(0L) == 1L)
    check("件数上限 clamp 5000→2000", reloaded.clampCount(5000L) == 2000L)

    // 2) ショートカット: NSEvent(⌥⌘) → Carbon 0x900 + 表示 + keyCode。再読込でも維持
    val optionCommand = platform.AppKit.NSEventModifierFlagOption or
        platform.AppKit.NSEventModifierFlagCommand
    module.commitShortcut(keyCode = 9L, modifiers = optionCommand, display = "⌥⌘V")
    check("Carbon 換算 ⌥⌘→0x900", reloaded.settings.shortcutModifiers == 0x900u)
    check("keyCode 保存 9", reloaded.settings.shortcutKeyCode == 9u)
    check("表示 保存 ⌥⌘V", reloaded.shortcutDisplay == "⌥⌘V")

    // 3) reset で未設定 → 既定表示フォールバック
    reloaded.resetShortcut()
    val afterReset = SettingsModule(AppSettings(store), store)
    check("reset で shortcutModifiers 消滅", afterReset.settings.shortcutModifiers == null)
    check("reset で既定表示 ⌥⌘V", afterReset.shortcutDisplay == SettingsModule.DEFAULT_SHORTCUT_DISPLAY)

    // 4) autostart 意図フラグ往復（実体は B。保存だけ）
    check("autostart 初期 OFF", !afterReset.autostartEnabled)
    afterReset.autostartEnabled = true
    check("autostart ON 再読込", SettingsModule(AppSettings(store), store).autostartEnabled)
    afterReset.autostartEnabled = false
    check("autostart OFF 再読込", !SettingsModule(AppSettings(store), store).autostartEnabled)

    println("uimods-selftest: ${if (ok) "PASS" else "FAIL"}")
    return ok
}
