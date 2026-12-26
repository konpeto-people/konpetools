@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.ui.components.HistoryPanel
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.ArrowKeys
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuDivider
import app.konpeto.konpetools.ui.components.MenuEntry
import app.konpeto.konpetools.ui.components.MenuLiveEntry
import app.konpeto.konpetools.ui.components.MenuNode
import app.konpeto.konpetools.ui.components.MenuSubmenu
import app.konpeto.konpetools.ui.components.SettingsFormWindow
import app.konpeto.konpetools.ui.components.TileIcons
import app.konpeto.konpetools.ui.components.StatusItemHost
import platform.AppKit.*
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotification
import platform.Foundation.NSOperationQueue
import platform.darwin.NSObject
import platform.posix.getpid
import platform.posix.sleep

/// デモアプリ本体（AppDelegate 相当・P2 で components の薄い消費者へ）。
///
/// P2 R1 以降の役割: 「宣言したメニュー項目（[statusMenuSpecs]）と窓パラメータを
/// components に渡す」だけ。メニュー組立・target-action 結線・窓・録音はすべて
/// `app.konpeto.konpetools.ui.components` 側（shell 結線と同じ口を消費している = デモが
/// 結線リハーサルになる構成）。
///
/// - `NSApplication.sharedApplication` を main() で握り、delegate はここ（NSObject サブクラス）
/// - `MenuController` + `StatusItemHost`: NSStatusItem+NSMenu（submenu・ライブ行込み）
/// - 局所イベント監視（[startKeyMonitor]）: デモショートカットと打鍵カウンタ
/// - 「終了」は `NSApplication.terminate:`（情報タブボタンは selector 直結、
///   メニュー項目はクロージャ経由で同じ terminate: を呼ぶ）
///
/// グローバルホットキー（Carbon RegisterEventHotKey）は :bind / shell/system（B）領域。
/// 代替として **局所監視**（このアプリが前面の時だけ効く）でショートカットデモを実現する。
internal class DemoDelegate : NSObject(), NSApplicationDelegateProtocol {

    private val settings = DemoSettings()

    /// メニュー組立（自らが NSMenuDelegate としてライブ行も更新する）。
    private val menuController = MenuController()

    /// メニューバー常駐アイコン。
    private val statusHost = StatusItemHost()

    private val settingsWindow = SettingsFormWindow(
        target = DemoSettingsTarget(settings),
        windowTitle = "KonpeTools Kotlin/Native UI デモ 設定",
        aboutText = "KonpeTools Kotlin/Native UI デモ（P2-R1)\n" +
            "bundle id: app.konpeto.konpetools.ui.demo\n" +
            "AppKit interop 検証用。本番 app.konpeto.konpetools とは別 ID（TCC 保護）",
        quitButtonTitle = "デモを終了",
        countRange = 1L..100L,
        autostartTitle = "ログイン時に起動（ダミー・ファイルは書きません）",
    )
    private val historyWindow = HistoryPanel(
        source = DummyHistorySource(),
        windowTitle = "履歴", // D-14: 正 HistoryPanel のヘッダは「履歴」のみ（一字一致で実機比較できる形に）
        titleSuffix = "",
    )

    /// アプリ全体に入っている局所キー監視のハンドル（removeMonitor に渡す）。
    private var keyMonitor: Any? = null

    /// このアプリに届いた keyDown の累計（デモ: 録音部品の動作が見える生きている行）。
    private var keyDownCount: Long = 0L

    /// R7 デモ状態: タイルデモ submenu の直近発火 id（検査・ログ用）。
    internal var tileDemoApplied: String? = null

    /// R7 デモ状態: battery ライブ行の可见フラグ（false → provider が空文字 → 行が hidden）。
    /// `--selftest` / `--gui-selftest` の menucheck がトグルして検査する。
    internal var demoBatteryVisible: Boolean = true

    /// P2-V デモ状態: クリック口付きライブ行（permission-demo）の直近値。
    /// onClick で反転する（menuV 検査が「発火→反転→再評価でタイトル変化」を検証）。
    internal var demoPermissionGranted: Boolean = false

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

        // ステータスアイテム（メニューバー常駐の入口）: 宣言 → rebuild → install。
        val byId = menuController.rebuild(statusMenuSpecs())
        byId["mode-0"]?.state = NSControlStateValueOn // ラジオ初期値（表示モード=標準）
        statusHost.install(
            title = "KD", // 検証要件: 実機で本番アプリと見分けられる識別文字列（SF Symbol 併用）
            symbolName = "wrench.and.screwdriver",
            accessibilityDescription = "KonpeTools K/N UI Demo",
            menu = menuController.menu,
        )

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
                    "（設定窓=タブ5・履歴窓=テーブル5行）",
            )
            // ラウンド 2/3 指摘の機械検査: フォームが tab view 内に収まっているか +
            // tabView がタイトルバー下に余白を持って収まるか + 録音ボタンの表示（⌥⌘U）が
            // 不変か。座標と codepoint を実測してログへ出す（components 側の検証面）。
            DemoLog.line("gui-selftest layout: ${settingsWindow.selfTestReport()}")
            // F1 検査（実機反馈ラウンド 2）: 全タブの主コンテンツ右端 ≤ tabContent 右端 +
            // ポート欄の実表示に桁区切りが無いこと。実ピクセルの見えは実機目視、
            // ここでは構造（額縁計算・読み戻し文字列）のみ自己宣言。
            val fitReport = settingsWindow.selfTestFitReport()
            val fitOk = fitReport.contains("収まり=true") && fitReport.contains("表示区切り=false")
            DemoLog.line("gui-selftest fit: $fitReport => ${if (fitOk) "PASS" else "FAIL"}")
            // P2 R2 検査: 履歴窓が Swift 版と同じオーバーレイ（borderless+nonactivating の
            // NSPanel / 透明 / floating / hudWindow ガラス）になっているかの実値ログ。
            DemoLog.line("gui-selftest historyOverlay: ${historyWindow.selfTestReport()}")
            // P2 R3 検査: 選択→貼り出し受け口（onSelect）と閉じるタイミング。
            // 正直注記: ダブルクリック／Enter の実打鍵は gui-selftest でシミュレーションできない
            // ため、Enter monitor・doubleAction と**同一の内部関数 choose(row) を direct call** して
            // 「呼ばれる→直後に閉じる」の共有中核経路を検証する（打鍵配線自体はselcheck/実機任せ）。
            var received: String? = null
            var selectCalls = 0
            historyWindow.onSelect = { text ->
                selectCalls++
                received = text
            }
            historyWindow.choose(-1L) // 未選択 = no-op（Swift の guard。呼ばず・閉じず）
            val noopOk = selectCalls == 0 && historyWindow.isVisible()
            historyWindow.choose(1L) // 2 行目確定 → 呼び出し + 直後に閉じる（Swift choose→close）
            val chosenOk =
                selectCalls == 1 &&
                received == "ダミー履歴 2 — Kotlin/Native × AppKit interop" &&
                !historyWindow.isVisible()
            DemoLog.line(
                "gui-selftest historyChoose: 空選択no-op=$noopOk(呼び出し=$selectCalls 表示維持) " +
                    "確定受領='${received ?: "なし"}' 閉じた=${!historyWindow.isVisible()} " +
                    "=> ${if (noopOk && chosenOk) "PASS" else "FAIL"}",
            )
            // P2 R4 検査: 検索欄（M16・Swift 1:1）。開き直しのフォーカス / ライブ絞り込み /
            // 選択が**表示配列基準**になること。
            // 正直注記: 検索欄への実打鍵・実 typeは gui-selftest でシミュレーションできないため、
            // 絞り込みは controlTextDidChange と**同一経路（applyFilter）へ至る setQuery の direct
            // call** で検証する。protocol override（controlTextDidChange）自体の実発火は
            // 実機打鍵でのみ確認可能（ selcheck で selector 露出は確認済みの同じ方式）。
            historyWindow.toggle() // 再オープン（= 検索クリア + 検索欄フォーカス・Swift open と同順）
            val searchReport = historyWindow.selfTestSearchReport()
            val focusOk = searchReport.contains("focusedOnSearch=true")
            historyWindow.setQuery("2")
            val qHit = historyWindow.displayedRowCount() == 1
            historyWindow.setQuery("zzz")
            val qMiss = historyWindow.displayedRowCount() == 0
            val noMatchOk = historyWindow.selfTestEmptyText() == "該当なし"
            historyWindow.choose(0L) // 0 件時の確定 = no-op（呼ばれず・閉じず。Swift guard）
            val missNoop = historyWindow.isVisible() && selectCalls == 1
            historyWindow.setQuery("")
            val qClear = historyWindow.displayedRowCount() == 5
            // 表示配列基準の選択: 「ダミー履歴 3」で 1 件にした状態の choose(0) は
            // 元行 3 行目を返さなければならない（表示行→元行マッピングの実証）
            historyWindow.setQuery("ダミー履歴 3")
            historyWindow.choose(0L)
            val mappedOk = received == "ダミー履歴 3 — Kotlin/Native × AppKit interop" &&
                selectCalls == 2 && !historyWindow.isVisible()
            val searchOk = focusOk && qHit && qMiss && noMatchOk && missNoop && qClear && mappedOk
            DemoLog.line(
                "gui-selftest historySearch: $searchReport 検索欄フォーカス=$focusOk " +
                    "'2'で1件=$qHit 'zzz'で0件=$qMiss 該当なしラベル=$noMatchOk " +
                    "0件確定no-op=$missNoop クリアで5件=$qClear " +
                    "表示基準選択(3行目受領+閉じた)=${if (mappedOk) "true(受領='$received')" else "false(受領='${received ?: "なし"}' 呼び出し=$selectCalls)"} " +
                    "=> ${if (searchOk) "PASS" else "FAIL"}",
            )
            // P2 R5 検査: 選択行の文字色反転（backgroundStyle・Swift HistoryRowView の 1:1）。
            // 正直注記: AppKit が emphasized を載せるのは「選択が active（key window あり）」
            // のときだけで、開発シェルは activate 拒否でそこへ到達できない。よって here は
            // **構造検査**（実クラス method list への `setBackgroundStyle:` 導出 + 同一 setter
            // の direct call で色が変わり戻ることを isEqual: 判定）。実選択行の反転外観は実機目視。
            val emphasisReport = historyWindow.selfTestCellEmphasis()
            val emphasisOk = emphasisReport.contains("導出=true") &&
                emphasisReport.contains("反転=true") && emphasisReport.contains("復帰=true")
            DemoLog.line(
                "gui-selftest historyCellEmphasis: $emphasisReport " +
                    "=> ${if (emphasisOk) "PASS" else "FAIL"}",
            )
            // P2 R6 検査: resignKey で閉じる（Swift resignKeyObserver の 1:1・R6）。
            // 正直注記: 実「他所クリック → OS が didResignKey を発火」は開発シェルでは
            // 作れない（パネルが key を取れないため OS 発火が起きない）ため、
            // **同一 NotificationCenter dispatch 経路への programmatic post** で
            // 「登録→発火→閉じた」の構造検査。実クリックでの自然消えは実機目視。
            val resignKeyReport = historyWindow.selfTestFireResignKey()
            val resignKeyOk = resignKeyReport.contains("発火→閉じた=true")
            DemoLog.line(
                "gui-selftest historyResignKey: $resignKeyReport " +
                    "=> ${if (resignKeyOk) "PASS" else "FAIL"}",
            )
            // P2 R7 検査: メニュー側（MenuSubmenu / 矢印 keyEquivalent / ライブ行 hidden）。
            // headless `--selftest` と同一関数（checkMenuR7）。メニューは window server 無しで
            // 組めるので検査本体は構造検証。**⌘← のグリフ描画とアイコン実表示は実機目視**。
            val menuR7Ok = checkMenuR7(this)
            DemoLog.line("gui-selftest menuR7: => ${if (menuR7Ok) "PASS" else "FAIL"}")
            // P2-V 検査: 自作アイコン（tileIcon/battery）構造 + KVC visible 焼込み read-back +
            // クリック口付きライブ行。headless と同一関数（checkMenuV）。
            // **画像の実描画（メニューでの見え）は実機目視**・自己宣言は構造と値の到達まで。
            val menuVOk = checkMenuV(this)
            DemoLog.line("gui-selftest menuV: => ${if (menuVOk) "PASS" else "FAIL"}")
            // R3 是正検査（D-9 show 意味論 / D-10 件数入力中即時反映）。窓は既に開いている
            // （このブロック冒頭 toggle）。正 SettingsWindow.show は「開き済みなら前面化のみで
            // 閉じない」→ show を叩いても isVisible が不変であること、閉じれば show で開くこと
            // を決定的に確認（toggle との差分の実証）。件数 live は selfTestCountLive 参照。
            settingsWindow.show()
            val showKeptOpen = settingsWindow.isVisible() // 開いたまま（閉じない）
            settingsWindow.show() // 二回 show も冪等（前面化のみ）
            val showKeptOpen2 = settingsWindow.isVisible()
            settingsWindow.toggle() // 閉じる（トグル口は健在）
            val toggledClosed = !settingsWindow.isVisible()
            settingsWindow.show() // show で再オープン
            val showReopened = settingsWindow.isVisible()
            val d9Ok = showKeptOpen && showKeptOpen2 && toggledClosed && showReopened
            val liveReport = settingsWindow.selfTestCountLive()
            val d10Ok = liveReport.contains("pass=true")
            DemoLog.line(
                "gui-selftest r3: D-9 show前面化不閉窗=$showKeptOpen/$showKeptOpen2 " +
                    "toggle閉じる=$toggledClosed show再開=$showReopened => ${if (d9Ok) "PASS" else "FAIL"} / " +
                    "D-10 $liveReport => ${if (d10Ok) "PASS" else "FAIL"}",
            )
        }
    }

    /// メニューを構築して NSMenu を返す（**GUI 自己テストからも同じ函数を通す** —
    /// ステータスバーを作らず NSMenu だけを組み立てられる）。再入可（rebuild は差し替え）。
    internal fun buildStatusMenu(): NSMenu {
        val byId = menuController.rebuild(statusMenuSpecs())
        byId["mode-0"]?.state = NSControlStateValueOn
        return menuController.menu
    }

    /// メニューの宣言（components.MenuKit へ渡すだけ。結線は MenuController が肩代わり）。
    /// 表示用ショートカット記号は [KeySymbols] エスケープ定数から組み立てる
    /// （mojibake 対策・ラウンド 2。`--selftest` strcheck が往復不変を検証する）。
    private fun statusMenuSpecs(): List<MenuNode> {
        val so = KeySymbols.OPTION
        val sc = KeySymbols.COMMAND
        val optCmd = NSEventModifierFlagOption or NSEventModifierFlagCommand
        return listOf(
            // ステータスメニューの keyEquivalent はアプリ前面時にだけ効く（グローバルではない）
            // ので、表示ショートカット表記 + 局所監視の二本立てにする（実運用の ⌘⌥V 相当は
            // P2 で :bind の Carbon ホットキーが担う）。
            MenuEntry(
                title = "メニュー表示（${so}${sc}M）", id = "show-menu",
                onClick = {
                    DemoLog.line("menu action: show-menu")
                    statusHost.button?.performClick(null) // メニューを実際にポップアップ
                },
            ),
            MenuEntry(
                title = "設定窓を開閉（${so}${sc}S）", id = "settings",
                onClick = { settingsWindow.toggle() },
                keyEquivalent = ",", keyEquivalentModifierMask = optCmd,
            ),
            MenuEntry(
                title = "履歴リストを開閉（${so}${sc}H）", id = "history",
                onClick = { historyWindow.toggle() },
                keyEquivalent = "h", keyEquivalentModifierMask = optCmd,
            ),
            MenuEntry(
                title = "ダミー操作: タイル風クリック（representedObject 参照）", id = "tile-dummy",
                onClick = {
                    DemoLog.line("ダミータイル発火（P2 で :bind/:core と結線する場所）")
                },
            ),
            MenuDivider,
            // submenu デモ: 表示モード 3 択（sender.menu の兄弟を radio に切り替える）。
            // R7 で MenuGroup → MenuSubmenu（同じ入れ子 + アイコン対応）。
            MenuSubmenu(
                title = "表示モード…",
                items = listOf("標準", "ミニマル", "プレゼン").mapIndexed { index, label ->
                    MenuEntry(
                        title = label, id = "mode-$index",
                        onClick = { item ->
                            item.menu?.itemArray?.forEach { sibling ->
                                (sibling as? NSMenuItem)?.state =
                                    if (sibling === item) NSControlStateValueOn else NSControlStateValueOff
                            }
                            DemoLog.line("display mode = $index")
                        },
                    )
                },
            ),
            // R7 デモ: タイル風 submenu（Swift の「その他…」タイル submenu 相当の部品形の実演）。
            // P2-V でアイコンを SF Symbol → **自作 tileIcon（画像口）**へ更新
            // （Swift makeTileItem の `item.image = tileIcon(...)` と同じ口・visible 焼込み込み）。
            // 実結線では onClick の位置に tiling.applyTile(id) が来る（司会結線例は P1-REPORT §16）。
            MenuSubmenu(
                title = "タイルデモ…",
                symbolName = "square.split.2x1",
                items = listOf(
                    MenuEntry(
                        title = "左半分", id = "tile-demo-left",
                        image = TileIcons.tileIcon(Tile.LEFT_HALF),
                        keyEquivalent = ArrowKeys.LEFT,
                        keyEquivalentModifierMask = NSEventModifierFlagCommand,
                        onClick = { tileDemoApplied = "left" },
                    ),
                    MenuEntry(
                        title = "右半分", id = "tile-demo-right",
                        image = TileIcons.tileIcon(Tile.RIGHT_HALF),
                        keyEquivalent = ArrowKeys.RIGHT,
                        keyEquivalentModifierMask = NSEventModifierFlagCommand,
                        onClick = { tileDemoApplied = "right" },
                    ),
                    MenuEntry(
                        title = "最大化", id = "tile-demo-max",
                        image = TileIcons.tileIcon(Tile.MAXIMIZED),
                        keyEquivalent = ArrowKeys.UP, // R8: ↑=F700 の item 実値検証も兼ねる
                        keyEquivalentModifierMask = NSEventModifierFlagCommand,
                        onClick = { tileDemoApplied = "max" },
                    ),
                ),
            ),
            // ライブ表示行（action なし = 自動 disabled の情報行。menuNeedsUpdate で更新）。
            MenuLiveEntry(id = "keycount", titleProvider = { "打鍵数: $keyDownCount（局所イベント監視）" }),
            // R7 ライブ行デモ: 空 → 行ごと hidden（Swift BatteryModule の visible=false 相当）。
            // 切替は demoBatteryVisible（--selftest / gui-selftest がトグルして検査する）。
            MenuLiveEntry(
                id = "battery-demo",
                titleProvider = { if (demoBatteryVisible) "バッテリー 87%（デモ）" else "" },
            ),
            // P2-V デモ: クリック口付きライブ行（司会結線要件・Swift の
            // 「貼付権限: 許可済/未許可（クリックで設定）」行のデモ相当。
            // タイトル再評価と action 発火の両立を menuV 検査が検証する）。
            MenuLiveEntry(
                id = "permission-demo",
                titleProvider = {
                    if (demoPermissionGranted) "貼付権限: 許可済" else "貼付権限: 未許可（クリックで設定）"
                },
                onClick = {
                    demoPermissionGranted = !demoPermissionGranted
                    DemoLog.line(
                        "menu action: permission-demo → granted=$demoPermissionGranted（実結線ではシステム設定誘導）",
                    )
                },
            ),
            MenuDivider,
            // 終了: terminate: 直結（情報タブのボタンが selector 直結経路を維持している）。
            MenuEntry(
                title = "終了", id = "quit",
                onClick = { NSApplication.sharedApplication.terminate(null) },
                keyEquivalent = "q",
            ),
        )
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
            val cmdOpt = flags and NSEventModifierFlagCommand != 0uL &&
                flags and NSEventModifierFlagOption != 0uL
            val ch = event?.charactersIgnoringModifiers?.firstOrNull()?.lowercaseChar() ?: ' '
            when {
                keyCode == ESC_KEYCODE -> { // Esc = 前面のデモ窓を閉じる
                    settingsWindow.closeIfKey()
                    historyWindow.closeIfKey()
                    null
                }
                cmdOpt && ch == 'm' -> { statusHost.button?.performClick(null); null }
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
