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
import app.konpeto.konpetools.core.api.HistoryStore
import app.konpeto.konpetools.shell.system.BatteryModule
import app.konpeto.konpetools.shell.system.TilingModule
import app.konpeto.konpetools.shell.uimods.PreferencesKeyValueStore
import app.konpeto.konpetools.shell.uimods.SettingsModule
import app.konpeto.konpetools.ui.components.HistoryPanel
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuDivider
import app.konpeto.konpetools.ui.components.MenuEntry
import app.konpeto.konpetools.ui.components.MenuLiveEntry
import app.konpeto.konpetools.ui.components.MenuNode
import app.konpeto.konpetools.ui.components.SettingsFormTarget
import app.konpeto.konpetools.ui.components.SettingsFormWindow
import app.konpeto.konpetools.ui.components.StatusItemHost
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.AppKit.NSEventModifierFlagCommand
import platform.AppKit.NSEventModifierFlagOption
import platform.AppKit.NSPasteboard
import platform.AppKit.NSStatusItem
import platform.Foundation.NSNotification
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.posix.fflush

private const val TAG = "konpe-shell"

/// 常駐アプリ本体。NSApplication の delegate として、GUI セッション接続が確立した
/// 直後（applicationDidFinishLaunching）にメニュー・ホットキー・窓を構築する。
/// `--gui-selftest` では構築結果を自己検査して 2.5s 後に自動終了する（司会・HEADLESS 検証口）。
@OptIn(ExperimentalForeignApi::class)
class ShellApplication(
    private val guiSelfTest: Boolean,
    private val clipSelfTest: Boolean = false,
) : NSObject(), NSApplicationDelegateProtocol {

    // --- 結線するモジュール群（生成順: store → settings → 各部品） ---
    private val prefs = PreferencesKeyValueStore()
    private val settingsModule = SettingsModule(AppSettings(prefs), prefs)
    private val settings: AppSettings get() = settingsModule.settings
    private val battery = BatteryModule()

    // AX タイル（B・shell/system）。既定キー ⌘←→↑・4 隅を BindHotKeys 一元管理に登録する
    // （Swift AppDelegate.TilingShortcuts と同じ既定・同じ「常に登録」）。設定 OFF ゲートは
    // R3（core に tilingEnabled キーが無い — Swift も常時登録なので既定 true で一致）。
    private val tiling = TilingModule()

    // クリップボード記録（P2 移植順の先頭）。既定ディレクトリ = Swift 版と同じ
    // Application Support/KonpeTools で、**history.json を共有する**（移行期間の連続性重視。
    // Swift 版と同時起動すると last-writer-wins で競合するため同時運用しないこと）。
    // --clip-selftest ときだけ /tmp の使い捨て store（本番履歴を汚さない）
    private val clipboard = ClipboardModule(
        bridge = MacPasteboardBridge,
        store = HistoryStore(
            directory = if (clipSelfTest) "/tmp/konpe-clip-selftest" else HistoryStore.defaultDirectory(),
            maxCount = settingsModule.settings.maxHistoryCount,
        ),
        settings = settingsModule.settings,
    )

    private val menuController = MenuController()
    private val statusHost = StatusItemHost()

    /**
     * 設定窓から見た結線先。SettingsModule へ全部委譲するが、**ログイン時起動の
     * set だけ LaunchAgent 実体化（KonpeAutostart）を走らせる**（Swift と同じ「切ったら効く」
     * 即時反映。facade が本番 label を常に拒否するので demo ID のみ実体化される）。
     */
    private val settingsFormTarget = object : SettingsFormTarget by settingsModule {
        override var autostartEnabled: Boolean
            get() = settingsModule.autostartEnabled
            set(value) {
                settingsModule.autostartEnabled = value // 意図フラグは先に保存（Swift と同じ）
                val msg = KonpeAutostart.apply(value)
                println("$TAG autostart apply enabled=$value -> ${msg ?: "ok"}（label=${KonpeAutostart.currentState().label ?: "-"}）")
                fflush(null)
            }
    }

    private val historyPanel = HistoryPanel(
        source = clipboard.rowSource, // 実データ供給（0 件なら部品側の空状態表示）
        windowTitle = "貼付履歴",
        titleSuffix = settingsModule.historyTitleSuffix(),
    )
    private val settingsWindow = SettingsFormWindow(
        target = settingsFormTarget,
        windowTitle = "KonpeTools 設定",
        aboutText = "KonpeTools Kotlin/Native shell（M22・P2 結線中）",
        quitButtonTitle = "KonpeTools を終了",
        // 件数 stepper の可動域は core の範囲定数から（散在リテラル禁止）
        countRange = AppSettings.MAX_HISTORY_COUNT_RANGE.let { it.first.toLong()..it.last.toLong() },
        // LaunchAgent 実体は settingsFormTarget ラッパで即適用（KonpeAutostart・demo label のみ）
        autostartTitle = "ログイン時に起動（LaunchAgent・demo ラベルのみ実体化）",
    )

    private var statusItem: NSStatusItem? = null
    private var launchError: String? = null

    override fun applicationDidFinishLaunching(notification: NSNotification) {
        println("$TAG NSApp launched (Accessory) — GUI セッション接続確立")
        try {
            buildMenuAndStatusItem()
            registerGlobalShortcut()
            registerTilingShortcuts()
            // クリップボード記録開始（メイン RunLoop Timer・D-5 のポーリング）
            clipboard.onHistoryChanged = { historyPanel.refresh() }
            // 選択確定→貼り出し（閉じる処理は部品内。Swift と同じ順序:
            // selectAndSend（書込+⌘V 小遅延）→ 部品 orderOut → 遅延切れ ⌘V が前面アプリへ）
            historyPanel.onSelect = { text -> clipboard.selectAndSend(text) }
            clipboard.start()
        } catch (t: Throwable) {
            launchError = t.message ?: t.toString()
            println("$TAG FAIL: 結線に失敗: $launchError")
        }
        fflush(null)

        if (guiSelfTest) {
            // 2.5s 後に自己検査 → 自動終了（terminate: は run() に戻らないので結果はここで印字）
            val whenNano = dispatch_time(0uL, 2_500_000_000L)
            dispatch_after(whenNano, dispatch_get_main_queue()) { runGuiSelfTestAndQuit() }
        } else if (clipSelfTest) {
            // 記録タイマーを 1 周走らせてから検査（0.5s 周期 + 余裕）
            dispatch_after(dispatch_time(0uL, 900_000_000L), dispatch_get_main_queue()) {
                runClipSelfTestAndQuit()
            }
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

    /**
     * タイル既定キー（⌘←/⌘→/⌘↑・4 隅）を一元管理に登録（B TilingModule・Swift と同じ既定）。
     * 書き込みはアクセシビリティ許可が要る（無い環境では applyTile 内 note で静かな no-op）。
     * 既存のアプリ（Swift KonpeTools や他タイルmanager）とキー衝突しうるので失敗も FAIL 行で可視化。
     */
    private fun registerTilingShortcuts() {
        val results = tiling.registerShortcuts(settingsEnabled = { true })
        val failed = results.filterIsInstance<HotKeyRegisterResult.Failed>()
        println("$TAG tiling hotkeys registered=${results.size - failed.size}/${results.size}（一元管理 registeredCount=${BindHotKeys.registeredCount}）")
        failed.forEach { println("$TAG FAIL: tiling hotkey 登録失敗 id=${it.id} status=${it.status}（${it.reason}）") }
    }

    // MARK: - --clip-selftest（記録ループの自走検査・本番 history.json は触らない）

    /**
     * 同じプロセス（= 同じペーストボードセッション）で
     * 「書き込み → ポーリング記録 → 書き戻し（self 目印）→ 再記録されない」までを検証する。
     * 開発シェルから叩く `pbcopy` は別セッションのペーストボードに当たるため、
     * 記録ループ自体の検査はプロセス内完結が確実（GUI 実機 E2E はユーザー確認項目のまま残す）。
     */
    private fun runClipSelfTestAndQuit() {
        // 実行ごとに一意マーカー（/tmp store の残数据での偽 PASS を防ぐ）
        val marker = "kotlin-clip-selftest-${platform.posix.time(null)}"
        val results = mutableListOf<Pair<String, Boolean>>()
        fun check(label: String, ok: Boolean, detail: String = "") {
            results += label to ok
            println("$TAG selfcheck $label ok=$ok${if (detail.isNotEmpty()) " ($detail)" else ""}")
        }
        // 1) 目印なしの素の書き込み → タイマーポーリング（0.5s）で記録されるはず
        val pb = NSPasteboard.generalPasteboard
        val cc0 = pb.changeCount
        pb.clearContents()
        pb.writeObjects(listOf(marker))
        val cc1 = pb.changeCount
        val direct = pb.stringForType("public.utf8-plain-text")
        println("$TAG clipdiag cc:$cc0->$cc1 direct=$direct record=${MacPasteboardBridge.stringForRecord()} bridgeCc=${MacPasteboardBridge.changeCount}")
        clipboard.pollOnce() // 周期を待てない場合の保険（timer 周りと二重でも add は冪等）
        val timerFired = clipboard.rowSource.rowCount()
        val recorded = clipboard.store.items.any { it.text == marker }
        check("clipRecorded", recorded, "rows=$timerFired")
        // 2) 書き戻し（self 目印付き）→ 直後のポーリングで**再記録されない**こと（ループ防止）
        val before = clipboard.rowSource.rowCount()
        clipboard.returnToPasteboard(marker)
        clipboard.pollOnce()
        check("clipNoSelfLoop", clipboard.rowSource.rowCount() == before, "before=$before")
        val failed = results.count { !it.second }
        println(if (failed == 0) "$TAG clip-selftest: PASS (${results.size} 項目)" else "$TAG clip-selftest: FAIL failed=$failed")
        fflush(null)
        quit()
    }

    /** 終了 1 経路: 記録停止・ホットキー全解除 → terminate（メニュー項目と同一経路）。 */
    private fun quit() {
        clipboard.stop()
        BindHotKeys.unregisterAll()
        NSApplication.sharedApplication.terminate(null)
    }

    /** 自己検査ログ用: 保存先ファイルの表示（Swift 版と同じ history.json を共有していることの確認口）。 */
    private fun clipboardStoreFileNote(): String = clipboard.store.fileURL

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
        // 履歴トグル 1 + タイル既定 7 = 8（Swift TilingShortcuts と同じ全数登録）
        check("hotkey", BindHotKeys.registeredCount == 8, BindHotKeys.statusSummary())
        // タイル: 計算一致 golden（読み取り/計算のみ・書き込みなし。B selftest の軽量版が
        // 内部で画面幾何を使うため、ここでは「モジュール生成済み＋キー全数登録」で担保し、
        // 計算 golden 本体は bind の tiling-module-selftest（HEADLESS 緑）に委ねる）
        check("tilingWired", tiling.id == "window-tiling", tiling.displayName)
        // 窓の開閉（accessory でも makeKeyAndOrderFront は効う — ui デモ実測の挙動）
        settingsWindow.toggle()
        val sv = settingsWindow.isVisible()
        settingsWindow.toggle()
        check("settingsOpenClose", sv && !settingsWindow.isVisible())
        check("clipboardRunning", clipboard.isRunning, "store=${clipboard.rowSource.rowCount()}件 file=${clipboardStoreFileNote()}")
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
        // ログイン時起動: 読み取りのみ（実体化はしない）。本番 label が混ざっていないこと +
        // .app 起動なら demo label が見えること（kexe 直実行は label=null = noop の証）
        val auto = KonpeAutostart.currentState()
        check(
            "autostartState", auto.label == null || auto.label.startsWith("app.konpeto.konpetools."),
            "label=${auto.label ?: "-"} installed=${auto.installed} ${auto.note}",
        )
        val failed = results.count { !it.second }
        if (failed == 0 && launchError == null) {
            println("$TAG shell-gui: PASS (${results.size} 項目)")        } else {
            println("$TAG shell-gui: FAIL failed=$failed")
        }
        fflush(null)
        quit()
    }
}
