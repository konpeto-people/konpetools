@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import platform.AppKit.*
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotification
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObject
import platform.posix.getpid
import platform.posix.sleep

/// デモアプリ本体（AppDelegate 相当）。Swift 側 Sources/AppDelegate.swift の
/// 「ステータスメニュー構成・終了」を手本に、K/N で同等の骨格を作る（P1-C）。
///
/// - `NSApplication.sharedApplication` を main() で握り、delegate はここ（NSObject サブクラス）
/// - `NSStatusItem` + `NSMenu`: submenu・target-action・`menuNeedsUpdate` のライブ表示
/// - 局所イベント監視（[startKeyMonitor]）: デモショートカットと打鍵カウンタ。
///   録音部品（LocalKeyRecorder）も同じ `addLocalMonitorForEvents` の使い回し
/// - 「終了」は AppKit 標準 `terminate:` へ直結 → `applicationWillTerminate` にログ
///
/// グローバルホットキー（Carbon RegisterEventHotKey）は :bind 領域のため本デモは使わない。
/// 代替として **局所監視**（このアプリが前面の時だけ効く）でショートカットデモを実現する。
internal class DemoDelegate : NSObject(), NSApplicationDelegateProtocol, NSMenuDelegateProtocol {

    /// メニューバーアイコン（ステータスアイテム）。
    private var statusItem: NSStatusItem? = null

    /// メニューのライブ更新用項目（キー打鍵数。menuNeedsUpdate で書き換える）。
    private var keyCountItem: NSMenuItem? = null

    /// サブメニューのラジオ状態表示用（表示モード 3 択のデモ）。
    private var radioItems: List<NSMenuItem> = emptyList()

    private val settings = DemoSettings()
    private val settingsWindow = DemoSettingsWindow(settings)
    private val historyWindow = DemoHistoryWindow()

    /// アプリ全体に入っている局所キー監視のハンドル（removeMonitor に渡す）。
    private var keyMonitor: Any? = null

    /// このアプリに届いた keyDown の累計（デモ: 録音部品の動作が見える生きている行）。
    private var keyDownCount: Long = 0L

    /// 起動完了。単一インスタンスガード → ステータスメニュー → 監視 → 検証用終了フック。
    override fun applicationDidFinishLaunching(notification: NSNotification) {
        val bundleId = NSBundle.mainBundle.bundleIdentifier
        DemoLog.line("launch bundle=$bundleId pid=${getpid()} log=${DemoLog.path()}")

        // 単一インスタンスガード（Swift 側 D-12 相当）。デモ ID 同士でのみ競合する。
        if (bundleId != null) {
            val mine = getpid().toLong()
            val others = NSRunningApplication.runningApplicationsWithBundleIdentifier(bundleId)
                ?.count { ((it as NSRunningApplication).processIdentifier.toLong()) != mine } ?: 0
            if (others > 0) {
                DemoLog.line("既に同じ bundle id ($bundleId) の実例があるため終了する（単一インスタンスガード）")
                NSApplication.sharedApplication.terminate(null)
                return
            }
        }

        // ステータスアイテム（メニューバー常駐の入口）。title にデモ識別文字列を出す
        // （検証要件: 実機で本番アプリと見分けられること。SF Symbol も併用）。
        val item = NSStatusBar.systemStatusBar()
            .statusItemWithLength(NSVariableStatusItemLength)
        item.button?.title = "KD"
        item.button?.image = NSImage.imageWithSystemSymbolName(
            "wrench.and.screwdriver", accessibilityDescription = "KonpeTools K/N UI Demo",
        )
        item.menu = buildStatusMenu()
        statusItem = item

        startKeyMonitor()
        installQuitSentinel()
        DemoLog.line("ready: ステータスメニュー表示済み。⌥⌘M=メニュー / ⌥⌘S=設定窓 / ⌥⌘H=履歴窓 / Esc=窓を閉じる（アプリ前面時・局所監視）")

        // `--gui-selftest`: 開発シェルから `open --args` で叩ける GUI 実検証。
        // 設定窓（NSTabView+NSGridView）と履歴窓（NSTableView+DataSource）を実際に開き、
        // 可視状態をログへ。クラッシュせずに開けば window server 経由の生成経路は通っている。
        if (guiSelfTest) {
            settingsWindow.toggle()
            historyWindow.toggle()
            DemoLog.line(
                "gui-selftest: settingsVisible=${settingsWindow.isVisible()} " +
                    "historyVisible=${historyWindow.isVisible()} " +
                    "（設定窓=タブ2+GridView4行 / 履歴窓=テーブル5行）",
            )
            // ラウンド 2 指摘の機械検査: フォームが tab view 内に収まっているか +
            // 録音ボタンの表示（⌥⌘U）が不変か。座標と codepoint を実測してログへ出す。
            DemoLog.line("gui-selftest layout: ${settingsWindow.selfTestReport()}")
        }
    }

    /// メニュー構成（**GUI 自己テストからも同じ函数を通す** — ステータスバーを作らず
    /// NSMenu だけを返すので window server 無しでも組み立てられる）。
    internal fun buildStatusMenu(): NSMenu {
        val menu = NSMenu()
        menu.delegate = this // NSMenuDelegate: menuNeedsUpdate でライブ更新

        // ステータスメニューの keyEquivalent はアプリ前面時にだけ効く（グローバルではない）
        // ので、表示ショートカット表記 + 局所監視の二本立てにする（実運用の ⌘⌥V 相当は
        // P2 で :bind の Carbon ホットキーが担う）。
        // 自前 action は installTargetAction で runtime 登録（理由・機構は ObjCTargetAction.kt）。
        // 同一 selector への再登録はハンドラ表の差し替えだけなので buildStatusMenu 再入も安全。
        val menuAction = installTargetAction(this, "demoMenuAction:") { demoMenuAction(it) }
        val radioAction = installTargetAction(this, "demoRadioClicked:") { demoRadioClicked(it) }
        // 表示用ショートカット記号は \u エスケープ定数（SYMBOL_*）で組み立てる
        // （mojibake 対策・ラウンド 2。`--selftest` strcheck が往復不変を検証する）
        val so = SYMBOL_OPTION
        val sc = SYMBOL_COMMAND
        val showMenuItem = makeItem("メニュー表示（${so}${sc}M）", menuAction, rep = "show-menu")
        val settingsItem = makeItem("設定窓を開閉（${so}${sc}S）", menuAction, rep = "settings", key = ",")
        settingsItem.keyEquivalentModifierMask =
            NSEventModifierFlagOption.toULong() or NSEventModifierFlagCommand.toULong()
        val historyItem = makeItem("履歴リストを開閉（${so}${sc}H）", menuAction, rep = "history", key = "h")
        historyItem.keyEquivalentModifierMask =
            NSEventModifierFlagOption.toULong() or NSEventModifierFlagCommand.toULong()
        val tileItem = makeItem("ダミー操作: タイル風クリック（representedObject 参照）", menuAction, rep = "tile-dummy")

        // submenu デモ: 表示モード 3 択（state をラジオのように 1 個だけ ON）。
        val submenuParent = NSMenuItem(title = "表示モード…", action = null, keyEquivalent = "")
        val submenu = NSMenu(title = "表示モード")
        radioItems = listOf("標準", "ミニマル", "プレゼン").mapIndexed { index, label ->
            val radio = NSMenuItem(title = label, action = radioAction, keyEquivalent = "")
            radio.target = this
            radio.representedObject = index.toString()
            radio.state = if (index == 0) NSControlStateValueOn else NSControlStateValueOff
            submenu.addItem(radio)
            radio
        }
        submenuParent.submenu = submenu

        // ライブ表示行（action なし = 自動で disabled になる情報専用行。menuNeedsUpdate で更新）。
        val live = NSMenuItem(title = "打鍵数: 0（局所イベント監視）", action = null, keyEquivalent = "")
        keyCountItem = live

        val quit = NSMenuItem(title = "終了", action = TERMINATE_SEL, keyEquivalent = "q")
        quit.target = NSApplication.sharedApplication // AppKit 標準 terminate:（自前 selector なし）

        menu.addItem(showMenuItem)
        menu.addItem(settingsItem)
        menu.addItem(historyItem)
        menu.addItem(tileItem)
        menu.addItem(NSMenuItem.separatorItem())
        menu.addItem(submenuParent)
        menu.addItem(live)
        menu.addItem(NSMenuItem.separatorItem())
        menu.addItem(quit)
        return menu
    }

    /// メニュー項目 1 本（部品単位のコメント: タイトル・selector・dispatch キー）。
    private fun makeItem(title: String, action: SelRef, rep: String, key: String = ""): NSMenuItem {
        val item = NSMenuItem(title = title, action = action, keyEquivalent = key)
        item.target = this // action は installTargetAction 済みの `demoMenuAction:`（trampoline 経由）
        item.representedObject = rep // アクション側の dispatch キー
        return item
    }

    /// メニューを開く直前のライブ更新（Swift 側 menuNeedsUpdate 相当）。
    override fun menuNeedsUpdate(menu: NSMenu) {
        keyCountItem?.title = "打鍵数: $keyDownCount（局所イベント監視）"
    }

    // MARK: - メニューアクション（selector: `demoMenuAction…` / `demoRadioClicked…`）

    /// メニュー項目クリック共通 dispatch。representedObject の id で引く
    /// （Swift 側 tileMenuClicked と同じ流儀・単一のデータ源）。
    fun demoMenuAction(sender: Any?) {
        val rep = (sender as? NSMenuItem)?.representedObject?.toString() ?: return
        DemoLog.line("menu action: $rep")
        when (rep) {
            "show-menu" -> statusItem?.button?.performClick(null) // メニューを実際にポップアップ
            "settings" -> settingsWindow.toggle()
            "history" -> historyWindow.toggle()
            "tile-dummy" -> DemoLog.line("ダミータイル発火（P2 で :bind/:core と結線する場所）")
        }
    }

    /// サブメニューのラジオ選択。selector: `demoRadioClicked…`
    fun demoRadioClicked(sender: Any?) {
        val index = (sender as? NSMenuItem)?.representedObject?.toString()?.toIntOrNull() ?: return
        radioItems.forEachIndexed { i, item ->
            item.state = if (i == index) NSControlStateValueOn else NSControlStateValueOff
        }
        DemoLog.line("display mode = $index")
    }

    // MARK: - 局所イベント監視（デモショートカット + 打鍵カウンタ）

    /// `NSEvent.addLocalMonitorForEvents`（**局所**監視 = このアプリに届くキーだけ・権限不要）。
    /// グローバル監視（addGlobalMonitorForEvents）はアクセシビリティ権限が必要なので使わない。
    ///
    /// 処理順の注意（kb-hotkey-recorder）: 局所 monitor は**後から足した方が先に**受ける。
    /// 録音部品は録音開始時に別 monitor を足すので、同じキーを二重に食べない
    /// （録音側が nil を返せばここでは見えない）。
    private fun startKeyMonitor() {
        keyMonitor = NSEvent.addLocalMonitorForEventsMatchingMask(NSEventMaskKeyDown) { event ->
            keyDownCount++
            val keyCode = event?.keyCode?.toLong() ?: -1L
            val flags = event?.modifierFlags ?: 0uL
            val cmdOpt = flags and NSEventModifierFlagCommand.toULong() != 0uL &&
                flags and NSEventModifierFlagOption.toULong() != 0uL
            val ch = event?.charactersIgnoringModifiers?.firstOrNull()?.lowercaseChar() ?: ' '
            when {
                keyCode == ESC_KEYCODE -> { // Esc = 前面のデモ窓を閉じる
                    settingsWindow.closeIfKey()
                    historyWindow.closeIfKey()
                    null
                }
                cmdOpt && ch == 'm' -> { statusItem?.button?.performClick(null); null }
                cmdOpt && ch == 's' -> { settingsWindow.toggle(); null }
                cmdOpt && ch == 'h' -> { historyWindow.toggle(); null }
                else -> event // それ以外のキーは素通し（窓のテキスト入力などを壊さない）
            }
        }
    }

    // MARK: - 自動検証用終了フック（本番モジュールには入れない前提のデモ専用機構）

    /// `/tmp/konpe-ui-demo-quit` が現れたら `terminate:` を主スレッドで発火する監視。
    /// `open` 起動（GUI セッション）した実例を開発シェルから確定的に終わらせるための口で、
    /// メニュー「終了」と**同じ `terminate:` selector** を通る（終了経路の検証になる）。
    /// 実装は NSOperationQueue のバックグラウンド operation + 1 秒間隔の sentinel 走査
    /// （`kotlin.concurrent.thread` はこの stdlib 構成で使えないため Foundation 側で回す）。
    private fun installQuitSentinel() {
        val fm = NSFileManager.defaultManager
        if (fm.fileExistsAtPath(QUIT_SENTINEL)) fm.removeItemAtPath(QUIT_SENTINEL, error = null)
        val queue = NSOperationQueue()
        queue.maxConcurrentOperationCount = 1
        queue.name = "konpe-ui-demo-quit-poll"
        queue.addOperationWithBlock {
            while (true) {
                sleep(1u)
                if (fm.fileExistsAtPath(QUIT_SENTINEL)) {
                    // AppKit はメインスレッドから。mainQueue へ写してから terminate: を叩く。
                    NSOperationQueue.mainQueue.addOperationWithBlock {
                        DemoLog.line("quit sentinel 検知 → terminate: 発火（メニュー終了と同経路）")
                        fm.removeItemAtPath(QUIT_SENTINEL, error = null)
                        NSApplication.sharedApplication.terminate(null)
                    }
                    break
                }
            }
        }
    }

    /// アプリ終了（メニュー「終了」・⌘Q・sentinel 共用）。ここに残ると終了検証できない。
    override fun applicationWillTerminate(notification: NSNotification) {
        DemoLog.line("applicationWillTerminate: good bye")
    }
}

/// 自動検証用 sentinel ファイル（開発シェルから `touch` して終了させる）。
///
/// 注意: NSObject サブクラスは Kotlin の companion にフィールドを持てない
/// （「Fields are not supported for Companion of subclass of ObjC type」）ので、
/// ファイル topLevel 定数に置いてある。
private const val QUIT_SENTINEL = "/tmp/konpe-ui-demo-quit"
private const val ESC_KEYCODE = 53L
