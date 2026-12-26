// konpeShell 常駐本体の結線（所有: 司会・P2）。
// NSApplication(.accessory) の GUI セッション接続の上で、3 体の部品を登録する:
//   StatusItemHost/MenuController（C components）+ SettingsModule（C uimods・実 plist）
//   + HistoryPanel（C components・データソースは clipboard 結線まで空）
//   + BatteryModule（B system・:core BatteryDisplay + :bind reader）
//   + BindHotKeys（B facade・HotKeyCenter 相当の一元管理）
// 教訓（kb-kotlin-native §7）: ホットキーの投递には NSApplication 起動が前提。
// 登録は applicationDidFinishLaunching 以降（本番 Swift と同じタイミング）。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindHotKeys
import app.konpeto.konpetools.bind.facade.HotKeyRegisterResult
import app.konpeto.konpetools.core.api.AppSettings
import app.konpeto.konpetools.shell.system.BatteryModule
import app.konpeto.konpetools.shell.uimods.PreferencesKeyValueStore
import app.konpeto.konpetools.shell.uimods.SettingsModule
import app.konpeto.konpetools.ui.components.HistoryPanel
import app.konpeto.konpetools.ui.components.HistoryRowSource
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuDivider
import app.konpeto.konpetools.ui.components.MenuEntry
import app.konpeto.konpetools.ui.components.MenuLiveEntry
import app.konpeto.konpetools.ui.components.MenuNode
import app.konpeto.konpetools.ui.components.SettingsFormWindow
import app.konpeto.konpetools.ui.components.StatusItemHost
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.AppKit.NSEventModifierFlagCommand
import platform.AppKit.NSEventModifierFlagOption
import platform.Foundation.NSNotification
import platform.AppKit.NSStatusItem
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.posix.fflush

private const val TAG = "konpe-shell"

/// 履歴データソースの暫定実装（P2 の移植順ではクリップボード記録が先頭だが、
/// clipboard モジュール結線まで**常に 0 件**）。空状態の表示仕様は C が部品側で担保済み。
private object EmptyHistorySource : HistoryRowSource {
    override fun rowCount(): Int = 0
    override fun textAt(index: Int): String = ""
}

/// 常駐アプリ本体。NSApplication の delegate として、GUI セッション接続が確立した
/// 直後（applicationDidFinishLaunching）にメニュー・ホットキー・窓を構築する。
/// `--gui-selftest` では構築結果を自己検査して 2.5s 後に自動終了する（司会・HEADLESS 検証口）。
@OptIn(ExperimentalForeignApi::class)
class ShellApplication(private val guiSelfTest: Boolean) : NSObject(), NSApplicationDelegateProtocol {

    // --- 結線するモジュール群（生成順: store → settings → 各部品） ---
    private val prefs = PreferencesKeyValueStore()
    private val settingsModule = SettingsModule(AppSettings(prefs), prefs)
    private val settings: AppSettings get() = settingsModule.settings
    private val battery = BatteryModule()

    private val menuController = MenuController()
    private val statusHost = StatusItemHost()

    private val historyPanel = HistoryPanel(
        source = EmptyHistorySource,
        windowTitle = "貼付履歴",
        titleSuffix = settingsModule.historyTitleSuffix(),
    )
    private val settingsWindow = SettingsFormWindow(
        target = settingsModule,
        windowTitle = "KonpeTools 設定",
        aboutText = "KonpeTools Kotlin/Native shell（M22・P2 結線中）",
        quitButtonTitle = "KonpeTools を終了",
        // 件数 stepper の可動域は core の範囲定数から（散在リテラル禁止）
        countRange = AppSettings.MAX_HISTORY_COUNT_RANGE.let { it.first.toLong()..it.last.toLong() },
        // LaunchAgent 実体（B BindLaunchAgent）の適用結線は次ラウンド。表示と値の保存だけ先行
        autostartTitle = "ログイン時に起動（次のラウンドで実体化）",
    )

    private var statusItem: NSStatusItem? = null
    private var launchError: String? = null

    override fun applicationDidFinishLaunching(notification: NSNotification) {
        println("$TAG NSApp launched (Accessory) — GUI セッション接続確立")
        try {
            buildMenuAndStatusItem()
            registerGlobalShortcut()
        } catch (t: Throwable) {
            launchError = t.message ?: t.toString()
            println("$TAG FAIL: 結線に失敗: $launchError")
        }
        fflush(null)

        if (guiSelfTest) {
            // 2.5s 後に自己検査 → 自動終了（terminate: は run() に戻らないので結果はここで印字）
            val whenNano = dispatch_time(0uL, 2_500_000_000L)
            dispatch_after(whenNano, dispatch_get_main_queue()) { runGuiSelfTestAndQuit() }
        } else {
            println("$TAG ready: メニュー常駐。履歴=⌥⌘V / 設定=⌘, / 終了はメニューから")
            fflush(null)
        }
    }

    // MARK: - 構築

    /** メニュー宣言（C の MenuKit に流すだけ。部品の作り込みは ui/components）。 */
    private fun buildMenuAndStatusItem() {
        val optCmd = NSEventModifierFlagOption or NSEventModifierFlagCommand
        val nodes = buildList<MenuNode> {
            if (settings.batteryMenuBarEnabled) {
                // ライブ行: メニューを開く直前に MenuController が再評価する（B BatteryModule）
                add(MenuLiveEntry("battery") { battery.currentMenuState().buttonText })
                add(MenuDivider)
            }
            add(
                MenuEntry("貼付履歴…", "history", { historyPanel.toggle() },
                    keyEquivalent = "v", keyEquivalentModifierMask = optCmd),
            )
            add(
                MenuEntry("設定…", "settings", { settingsWindow.toggle() },
                    keyEquivalent = ",", /* 既定 mask = ⌘ で表示も ⌘, になる */),
            )
            add(MenuDivider)
            add(
                MenuEntry("KonpeTools を終了", "quit", { quit() },
                    keyEquivalent = "q"),
            )
        }
        menuController.rebuild(nodes)
        statusItem = statusHost.install(
            title = "Konpe",
            symbolName = "list.clipboard", // SF Symbol。未取得でも title が残る
            accessibilityDescription = "KonpeTools",
            menu = menuController.menu,
        )
        println("$TAG status item installed・menuItems=${menuController.menu.numberOfItems}")
    }

    /** グローバルホットキー（履歴トグル）。設定の Carbon 生値、未設定ならシェル既定 ⌥⌘V。 */
    private fun registerGlobalShortcut() {
        val keyCode = settings.shortcutKeyCode ?: SettingsModule.DEFAULT_SHORTCUT_KEY_CODE.toUInt()
        val modifiers = settings.shortcutModifiers
            ?: (SettingsModule.CARBON_OPTION_KEY or SettingsModule.CARBON_COMMAND_KEY)
        val display = settings.shortcutDisplay ?: SettingsModule.DEFAULT_SHORTCUT_DISPLAY
        when (val r = BindHotKeys.register("paste-history", keyCode, modifiers) { historyPanel.toggle() }) {
            is HotKeyRegisterResult.Registered -> println("$TAG hotkey REGISTERED $display（一元管理 registeredCount=${BindHotKeys.registeredCount}）")
            is HotKeyRegisterResult.Failed -> {
                // 衝突等: 履歴トグル無しでも常駐は継続（メニューからは開ける）。FAIL 行で検査可能に
                println("$TAG FAIL: hotkey 登録失敗 $display status=${r.status}（${r.reason}）")
            }
        }
    }

    /** 終了 1 経路: ホットキー全解除 → terminate（メニュー項目と同一経路）。 */
    private fun quit() {
        BindHotKeys.unregisterAll()
        NSApplication.sharedApplication.terminate(null)
    }

    // MARK: - --gui-selftest（司会 HEADLESS 検証口）

    private fun runGuiSelfTestAndQuit() {
        val results = mutableListOf<Pair<String, Boolean>>()
        fun check(label: String, ok: Boolean, detail: String = "") {
            results += label to ok
            println("$TAG selfcheck $label ok=$ok${if (detail.isNotEmpty()) " ($detail)" else ""}")
        }
        check("launch", launchError == null, launchError ?: "")
        check("statusItem", statusItem != null)
        check("menuItems>=4", menuController.menu.numberOfItems >= 4, "n=${menuController.menu.numberOfItems}")
        check("hotkey", BindHotKeys.registeredCount == 1, BindHotKeys.statusSummary())
        // 窓の開閉（accessory でも makeKeyAndOrderFront は効う — ui デモ実測の挙動）
        settingsWindow.toggle()
        val sv = settingsWindow.isVisible()
        settingsWindow.toggle()
        check("settingsOpenClose", sv && !settingsWindow.isVisible())
        historyPanel.toggle()
        val hv = historyPanel.isVisible()
        historyPanel.toggle()
        check("historyOpenClose", hv && !historyPanel.isVisible())
        if (settings.batteryMenuBarEnabled) {
            val st = battery.currentMenuState()
            // AC 給電フル充電などで Swift 版も非表示になる状態は normal。
            // visible=true なら文言が入っていること、が整合性の検査（なし機/満充電は visible=false）
            check(
                "batteryConsistent", if (st.visible) st.buttonText.isNotEmpty() else true,
                "visible=${st.visible} via=${st.reading.via} percent=${st.percent ?: "-"}",
            )
        }
        val failed = results.count { !it.second }
        if (failed == 0 && launchError == null) {
            println("$TAG shell-gui: PASS (${results.size} 項目)")
        } else {
            println("$TAG shell-gui: FAIL failed=$failed")
        }
        fflush(null)
        quit()
    }
}
