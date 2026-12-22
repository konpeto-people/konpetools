import AppKit
import Carbon.HIToolbox
import KonpeToolsCore

/// 履歴パネル開閉ショートカットの**シェル既定**（⌘⌥V。ユーザー上書きは AppSettings — D-11）。
/// Carbon 数値の解釈はシェル責任。ここだけに置き、散在させない。
private enum HistoryToggleShortcut {
    static let keyCode = UInt32(kVK_ANSI_V)
    static let carbonModifiers = UInt32(cmdKey | optionKey)
    static let display = "⌥⌘V"
}

/// ウィンドウタイルのキー表（M5 既定 → M6 でユーザー上書き対応）。**単一のデータ源** —
/// id・ラベル・既定キー・動作をここだけに持つ（散在リテラル禁止）。設定 window もここから行を作る。
/// ⌘ 矢印の直取りはテキスト編集操作を全アプリから奪う代償のある、ユーザー自覚済みの選択（D-13）。
/// ユーザー上書きは AppSettings の per-id 生値（D-11）。
enum TilingShortcuts {
    /// ホットキーの動作種別（登録ループから here dispatch）。
    enum Kind: Equatable {
        case tile(Tile)
        case toggleMaximize
    }

    /// 1 キー分。id は保存・HotKeyCenter 共通の安定識別子（表示名が変わっても変えない）。
    /// keyCode/mods/display が nil = **既定キーなし**（D-15。メニューからは使えて、
    /// キーが欲しい人だけ設定タブで録音する。グローバルホットキーの奪取を増やさないため）。
    struct Binding {
        let id: String
        /// 設定 window での行ラベル。
        let label: String
        let keyCode: UInt32?
        let mods: UInt32?
        let display: String?
        let kind: Kind
    }

    /// 既定の全キー。この順が設定 window の表示順になる。
    static let bindings: [Binding] = [
        Binding(id: "tile-left", label: "左半分",
                keyCode: UInt32(kVK_LeftArrow), mods: UInt32(cmdKey), display: "⌘←", kind: .tile(.leftHalf)),
        Binding(id: "tile-right", label: "右半分",
                keyCode: UInt32(kVK_RightArrow), mods: UInt32(cmdKey), display: "⌘→", kind: .tile(.rightHalf)),
        Binding(id: "tile-max", label: "最大化 ↔ 復元",
                keyCode: UInt32(kVK_UpArrow), mods: UInt32(cmdKey), display: "⌘↑", kind: .toggleMaximize),
        Binding(id: "tile-top-left", label: "左上 1/4",
                keyCode: UInt32(kVK_LeftArrow), mods: UInt32(cmdKey | controlKey), display: "⌘⌃←", kind: .tile(.topLeft)),
        Binding(id: "tile-top-right", label: "右上 1/4",
                keyCode: UInt32(kVK_RightArrow), mods: UInt32(cmdKey | controlKey), display: "⌘⌃→", kind: .tile(.topRight)),
        Binding(id: "tile-bottom-left", label: "左下 1/4",
                keyCode: UInt32(kVK_LeftArrow), mods: UInt32(cmdKey | shiftKey), display: "⌘⇧←", kind: .tile(.bottomLeft)),
        Binding(id: "tile-bottom-right", label: "右下 1/4",
                keyCode: UInt32(kVK_RightArrow), mods: UInt32(cmdKey | shiftKey), display: "⌘⇧→", kind: .tile(.bottomRight)),
        // 縦 1/3・2/3（D-15）。既定キーなし = メニュー（グラフィカルサブメニュー）で即使える。
        Binding(id: "tile-left-third", label: "左 1/3",
                keyCode: nil, mods: nil, display: nil, kind: .tile(.leftThird)),
        Binding(id: "tile-center-third", label: "中央 1/3",
                keyCode: nil, mods: nil, display: nil, kind: .tile(.centerThird)),
        Binding(id: "tile-right-third", label: "右 1/3",
                keyCode: nil, mods: nil, display: nil, kind: .tile(.rightThird)),
        Binding(id: "tile-left-two-thirds", label: "左 2/3",
                keyCode: nil, mods: nil, display: nil, kind: .tile(.leftTwoThirds)),
        Binding(id: "tile-right-two-thirds", label: "右 2/3",
                keyCode: nil, mods: nil, display: nil, kind: .tile(.rightTwoThirds)),
    ]
}

/// KonpeTools のシェル本体。NSStatusItem・モジュール登録・ホットキー・設定結線を持つ。
///
/// M3: 設定（件数上限・ショートカット・ログイン時起動）と単一インスタンスガード。
/// ⌘V の自動送出は D-10 により M4（正式署名後）。ホットキーは `HotKeyCenter` 1 個（D-6）。
final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    /// メニューバーアイコン。
    private var statusItem: NSStatusItem!

    /// メニューのライブ表示用項目（デバッグ表示は Help タブへ移り、貼付権行のみ残った）。
    private var showHistoryItem: NSMenuItem!
    private var pastePermissionItem: NSMenuItem!

    // 共有リソースは 1 instance を回す。
    private let pasteboard = MacPasteboard()
    private let settings = AppSettings()
    private lazy var store = HistoryStore(maxCount: settings.maxHistoryCount)
    private lazy var historyModule = ClipboardHistoryModule(
        bridge: pasteboard, store: store, interval: settings.pollInterval
    )
    private lazy var engine = PasteEngine(bridge: pasteboard, store: store)
    private lazy var panel = HistoryPanel()
    private lazy var settingsWindow = SettingsWindow(settings: settings)
    private lazy var tiling = TilingCenter()
    private lazy var battery = BatteryCenter(settings: settings)
    private lazy var updater = Updater()
    private lazy var presentation = PresentationModule()
    private let hotKeys = HotKeyCenter.shared

    /// 現在登録中のホットキー表示（ホットキー衝突時にもそのまま見せる）。
    private var hotkeyDisplay = HistoryToggleShortcut.display

    /// 登録済みモジュール。`Utility` として出稿された機能をここに積む。
    /// `updater` は設定タブを出さないが、モジュール登録の規約どおりここ数に含める
    /// （ヘルプタブの「モジュール: N 件」の実態と一致させる）。
    private var utilities: [any Utility] { [historyModule, tiling, battery, updater, presentation] }

    /// ステータスアイテムとメニューを作り、記録とホットキーを起動する。
    func applicationDidFinishLaunching(_ notification: Notification) {
        // 単一インスタンスガード（D-12）: LaunchAgent と手動起動の二重起動を止める。
        let mine = Bundle.main.bundleIdentifier ?? AppIdentity.bundleID
        let others = NSRunningApplication.runningApplications(withBundleIdentifier: mine)
            .filter { $0.processIdentifier != getpid() }
        guard others.isEmpty else {
            NSApp.terminate(nil)
            return
        }

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
        installEditMenu() // ⌘C/⌘V を効かせる（LSUIElement は放置だと編集メニューが無い）
        DiagLog.log("launch pid=\(getpid()) dragRestore=\(settings.tilingDragRestoreEnabled)")

        // ツール系アイコン（sf symbol）。画像リソースを持たない方針（軽量）。
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "wrench.and.screwdriver", accessibilityDescription: "KonpeTools")
        }

        // メニュー: タイル（1/3・2/3 は最上位直置き）→ ウィンドウタイル submenu →
        // 履歴表示 → 設定 → 貼付権限 → 終了。バージョン・モジュール数・履歴件数・
        // ホットキーのデバッグ表示は設定の「ヘルプ」タブへ移した（ユーザー指示 2026-12-19）。
        let menu = NSMenu()
        menu.delegate = self
        // 縦 1/3・2/3 系は既定キーなしでもクリック 1 回で行き着けるよう最上位に置く。
        for binding in TilingShortcuts.bindings where Self.isTopLevel(binding) {
            menu.addItem(makeTileItem(binding))
        }
        // 残りのタイル操作は「その他…」サブメニュー（D-15。名称変更・区切り線なしは
        // ユーザー指示 2026-12-19）。項目 = 間取りミニ図 + ラベル。ステータスメニューは
        // フォーカスを奪わないので、クリックすると作業中の frontmost ウィンドウにそのまま効く。
        let tileMenuItem = menu.addItem(withTitle: "その他…", action: nil, keyEquivalent: "")
        let tileMenu = NSMenu()
        for binding in TilingShortcuts.bindings where !Self.isTopLevel(binding) {
            tileMenu.addItem(makeTileItem(binding))
        }
        tileMenuItem.submenu = tileMenu
        menu.addItem(.separator())
        // ローカルショートカットの表示。実運用のグローバルホットキーは Carbon 側（ここは同一値に同期する）。
        showHistoryItem = menu.addItem(
            withTitle: "履歴を表示…", action: #selector(showHistory), keyEquivalent: "v"
        )
        showHistoryItem.keyEquivalentModifierMask = [.command, .option]
        menu.addItem(withTitle: "設定…", action: #selector(openSettings), keyEquivalent: ",")
        // 貼付権限（アクセシビリティ）の状態表示と誘導。未許可クリックでシステム設定へ。
        // 初回構築時にも実態を見ておく（menuNeedsUpdate でも毎回更新）。
        pastePermissionItem = menu.addItem(
            withTitle: pastePermissionTitle,
            action: #selector(openPastePermissionSettings), keyEquivalent: ""
        )
        // 自己アップデートの手動確認（R6）。自動確認（1 日 1 回）は Updater 内部。
        menu.addItem(withTitle: "アップデートを確認…", action: #selector(checkForUpdates), keyEquivalent: "")
        // プレゼンツール（M17・D-18）: 配管の操作盤。項目は稼働状態で組み替える（menuNeedsUpdate）
        let presentationItem = menu.addItem(withTitle: "プレゼンツール…", action: nil, keyEquivalent: "")
        presentationItem.submenu = presentation.submenu
        menu.addItem(.separator())
        menu.addItem(withTitle: "終了", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        statusItem.menu = menu

        historyModule.start()
        battery.start()
        updater.start()
        applyInitialHotkey()
        applyTilingHotkeys()
        presentation.checkFunnelLeak() // funnel を開いたまま死亡した痕跡の警告（次回起動時に拾う）
    }

    /// アプリ終了（Cmd-Q・「終了」メニュー）。プレゼンが動いていれば**保存 → funnel を閉じて**から
    /// 終わる。繋がないと開いたまま終了した（実測事故 2026-12-22）。kill -9 はここを通らないので
    /// 証跡フラグで次回起動時に警告する（`checkFunnelLeak`）
    func applicationWillTerminate(_ notification: Notification) {
        presentation.shutdown()
    }

    /// LSUIElement アプリにはメインメニューが無く、テキストフィールドで **⌘C/⌘V が効かない**
    /// （実機指摘 2026-12-22。設定の base URL にコピペができない）。設定ウインドウ等の
    /// フォーカス中に出る最小の編集メニュー。target は nil = レスポンダチェーンでテキスト側が受ける
    private func installEditMenu() {
        let mainMenu = NSMenu()
        let editItem = mainMenu.addItem(withTitle: "編集", action: nil, keyEquivalent: "")
        let edit = NSMenu(title: "編集")
        editItem.submenu = edit
        // undo:/redo: は Selector 文字列で（NSResponder に公開定数がない）
        let items: [(String, Selector, String)] = [
            ("取り消す", Selector(("undo:")), "z"),
            ("やり直す", Selector(("redo:")), "Z"),
            ("カット", #selector(NSText.cut(_:)), "x"),
            ("コピー", #selector(NSText.copy(_:)), "c"),
            ("ペースト", #selector(NSText.paste(_:)), "v"),
            ("すべて選択", #selector(NSText.selectAll(_:)), "a"),
        ]
        for (title, sel, key) in items {
            let item = edit.addItem(withTitle: title, action: sel, keyEquivalent: key)
            item.target = nil
        }
        NSApp.mainMenu = mainMenu
    }

    /// メニューを開く直前。タイル項目は静的（実効キー表示をやめた）なので、
    /// ライブ更新は貼付権限の状態行だけ。
    func menuNeedsUpdate(_ menu: NSMenu) {
        pastePermissionItem.title = pastePermissionTitle
        presentation.refresh()
    }

    /// 貼付権限メニュー項目のタイトル。初回構築と `menuNeedsUpdate` で共有する
    /// （文言変更の片漏れを防ぐ）。
    private var pastePermissionTitle: String {
        PasteEngine.isTrustedForPaste ? "貼付権限: 許可済" : "貼付権限: 未許可（クリックで設定）"
    }

    // MARK: - ホットキー

    /// ⌘⌥V（既定）またはユーザー設定キーでパネル開閉を登録。
    private func applyInitialHotkey() {
        let keyCode = settings.shortcutKeyCode ?? HistoryToggleShortcut.keyCode
        let modifiers = settings.shortcutModifiers ?? HistoryToggleShortcut.carbonModifiers
        hotkeyDisplay = settings.shortcutDisplay ?? HistoryToggleShortcut.display
        syncMenuShortcutDisplay()
        _ = hotKeys.register(id: "history-toggle", keyCode: keyCode, modifiers: modifiers) { [weak self] in
            self?.toggleHistoryPanel()
        }
    }

    /// ウィンドウタイルのホットキー登録（キー表駆動・ユーザー上書き ?? 既定）。
    /// 衝突した id は failedIDs に出る。有効中の値は `tilingActive` に持つ（変更/ロールバック用）。
    /// 実効キーが nil（既定なし・未録音）の id は登録しない — メニューからのみ使える（D-15）。
    private func applyTilingHotkeys() {
        for binding in TilingShortcuts.bindings {
            let user = settings.userShortcut(id: binding.id)
            guard let keyCode = user?.keyCode ?? binding.keyCode,
                  let mods = user?.modifiers ?? binding.mods else { continue }
            let display = user?.display ?? binding.display ?? ""
            let ok = hotKeys.register(id: binding.id, keyCode: keyCode, modifiers: mods) { [weak self] in
                self?.fireTiling(binding.kind)
            }
            if ok {
                tilingActive[binding.id] = (keyCode, mods, display)
            }
        }
    }

    /// 有効中のタイルホットキー（id → 実効値）。変更時の衝突セルフチェックとロールバックに使う。
    private var tilingActive: [String: (keyCode: UInt32, mods: UInt32, display: String)] = [:]

    /// タイルメニュー項目の作成（最上位・サブメニュー共通）。間取りミニ図 + ラベルのみで、
    /// 実効キーの文字表示は添えない（ユーザー指示 2026-12-19）。
    /// クリックは representedObject の id からキー表を引いて発火する
    /// （ホットキー未登録の項目でも同じ口で通る）。
    private func makeTileItem(_ binding: TilingShortcuts.Binding) -> NSMenuItem {
        let item = NSMenuItem(title: binding.label, action: #selector(tileMenuClicked(_:)), keyEquivalent: "")
        item.target = self
        item.image = Self.tileIcon(for: binding.kind)
        // macOS 27 SDK ビルドではメニュー項目画像が既定で全部隠される（Apple 公式変更・
        // Settings 等の標準項目だけ免除）。ミニ図が命の項目なので常時表示を明示する
        // （2026-12-19 実機で空白確認 → API 追加で解消見込み・kb-menu-icons）。
        if #available(macOS 27.0, *) {
            item.preferredImageVisibility = .visible
        }
        item.representedObject = binding.id  // 発火時にキー表の Kind を引くための id
        return item
    }

    /// メニュー最上位に置くか。縦 1/3・2/3 系は既定キーなしでメニューが唯一の導線なので
    /// 直置き、それ以外は「その他…」サブメニューへ（ユーザー指示 2026-12-19）。
    private static func isTopLevel(_ binding: TilingShortcuts.Binding) -> Bool {
        switch binding.kind {
        case .tile(let tile):
            return [Tile.leftThird, .centerThird, .rightThird, .leftTwoThirds, .rightTwoThirds].contains(tile)
        default:
            return false
        }
    }

    @objc private func tileMenuClicked(_ sender: NSMenuItem) {
        guard let id = sender.representedObject as? String,
              let binding = TilingShortcuts.bindings.first(where: { $0.id == id }) else { return }
        fireTiling(binding.kind)
    }

    // MARK: - タイルの間取りミニ図（メニュー項目アイコン・D-15）

    /// 間取りミニ図。画面枠を家族単位のセルに仕切り、対象領域=塗り・残り=薄色で描く
    /// （ユーザー提供の参考画像風）。ディスプレイ移動は配置の意味が無いので SF Symbols の矢印。
    /// template 画像にしておくとメニューハイライト（青背景）で自動反転する。
    /// 設定タブの行アイコンからも使うため internal（ AppDelegate 専有でない描画ヘルパ ）。
    static func tileIcon(for kind: TilingShortcuts.Kind) -> NSImage? {
        switch kind {
        case .tile(let tile):
            let grid = tileGrid(tile)
            return tileDiagram(tile.unit, cols: grid.cols, rows: grid.rows)
        case .toggleMaximize:
            return tileDiagram(Tile.maximized.unit, cols: 1, rows: 1)
        }
    }

    /// アイコンの格子割り = タイルの属する家族（半分=2 列・4 隅=2×2・1/3 と 2/3=3 列）。
    /// どのセルが塗られるかは `unit` の矩形から決まるので、2/3 は 3 列中 2 セル塗りに見える。
    private static func tileGrid(_ tile: Tile) -> (cols: Int, rows: Int) {
        switch tile {
        case .leftHalf, .rightHalf: return (2, 1)
        case .topLeft, .topRight, .bottomLeft, .bottomRight: return (2, 2)
        case .maximized: return (1, 1)
        case .leftThird, .centerThird, .rightThird, .leftTwoThirds, .rightTwoThirds: return (3, 1)
        }
    }

    /// 22×15 の枠に cols×rows の仕切りセルを描く。`UnitRect` は y=上起点、
    /// 描画コンテキストは左下原点なのでセル行だけ反転して置く。
    /// lazy な drawingHandler 版（表示時に必要スケールで再ラスタライズ。この規模で
    /// 省エネ差は計測不能）。以前の空白表示は bitmap/drawingHandler の問題ではなく
    /// macOS 27 の既定画像抑制が真因で、`preferredImageVisibility = .visible` を入れて
    /// から bitmap 版・drawingHandler 版とも実機表示を確認（2026-12-19・kb-menu-icons）。
    private static func tileDiagram(_ unit: UnitRect, cols: Int, rows: Int) -> NSImage {
        let image = NSImage(size: NSSize(width: 22, height: 15), flipped: false) { _ in
            Self.drawTileDiagram(unit, cols: cols, rows: rows)
            return true
        }
        image.isTemplate = true
        return image
    }

    /// 現グラフィックコンテキスト（左下原点）への描画本体。
    private static func drawTileDiagram(_ unit: UnitRect, cols: Int, rows: Int) {
        let outer = CGRect(x: 1, y: 1, width: 20, height: 13)
        let border = NSBezierPath(roundedRect: outer, xRadius: 2, yRadius: 2)
        border.lineWidth = 1.3
        NSColor.black.withAlphaComponent(0.8).setStroke()
        border.stroke()
        let field = outer.insetBy(dx: 2.2, dy: 2.2)
        let gap: CGFloat = 1.3
        let cw = (field.width - gap * CGFloat(cols - 1)) / CGFloat(cols)
        let ch = (field.height - gap * CGFloat(rows - 1)) / CGFloat(rows)
        // unit が覆うセル範囲（端数浮動小数は丸めてセル番号へ。式を分解しないと
        // コンパイラの型推論が詰まるので段階を分ける）。
        let c0 = Int((unit.x * Double(cols)).rounded(.down))
        let c1 = max(c0 + 1, Int(((unit.x + unit.w) * Double(cols)).rounded()))
        let r0 = Int((unit.y * Double(rows)).rounded(.down))
        let r1 = max(r0 + 1, Int(((unit.y + unit.h) * Double(rows)).rounded()))
        for col in 0..<cols {
            for row in 0..<rows {
                let cell = CGRect(
                    x: field.minX + CGFloat(col) * (cw + gap),
                    y: field.maxY - CGFloat(row) * (ch + gap) - ch,  // row 0 = 上段
                    width: cw, height: ch
                )
                let active = col >= c0 && col < c1 && row >= r0 && row < r1
                // 活性=黒塗り / 非活性=薄色。薄色は薄すぎるとメニューでinvisibleになるので下限を確保。
                NSColor.black.withAlphaComponent(active ? 0.95 : 0.28).setFill()
                NSBezierPath(roundedRect: cell, xRadius: 1, yRadius: 1).fill()
            }
        }
    }

    /// タイルホットキー発火の dispatch（動作はキー表の Kind が持つ）。
    private func fireTiling(_ kind: TilingShortcuts.Kind) {
        switch kind {
        case .tile(let tile): tiling.apply(tile)
        case .toggleMaximize: tiling.toggleMaximize()
        }
    }

    /// タイルショートカット変更（設定 window から）。登録成否は `applyTilingKey` に委ね、
    /// 成功時にユーザー上書きを保存する。
    private func changeTilingShortcut(id: String, keyCode: UInt32, mods: UInt32, display: String) -> Bool {
        guard applyTilingKey(id: id, keyCode: keyCode, mods: mods, display: display) else { return false }
        settings.setUserShortcut(id: id, keyCode: keyCode, modifiers: mods, display: display)
        return true
    }

    /// 「既定に戻す」: 既定キーで再登録し、成功したらユーザー上書きを消す。
    /// 失敗時は実効値をそのまま残す（設定も消さない）。
    /// 既定キーなし（D-15）の id は「解除」: 登録を外して未設定へ戻す（再登録先が無いので常成功）。
    private func resetTilingShortcut(id: String) -> Bool {
        guard let binding = TilingShortcuts.bindings.first(where: { $0.id == id }) else { return false }
        guard let keyCode = binding.keyCode, let mods = binding.mods, let display = binding.display else {
            hotKeys.unregister(id: id)
            tilingActive.removeValue(forKey: id)
            settings.clearUserShortcut(id: id)
            return true
        }
        guard applyTilingKey(id: id, keyCode: keyCode, mods: mods, display: display) else { return false }
        settings.clearUserShortcut(id: id)
        return true
    }

    /// 指定キーで id のホットキーを再登録し `tilingActive` を更新する（変更・既定戻し共用核）。
    /// 手順: 他機能との衝突チェック → unregister → register → 失敗時は直前実効値へ復旧
    /// （`restoreTilingHotkey`。録音コントロール側の表示も巻き戻る）。
    /// 設定保存（set/clear）は成否を知って呼び出し側が行う。
    private func applyTilingKey(id: String, keyCode: UInt32, mods: UInt32, display: String) -> Bool {
        guard let binding = TilingShortcuts.bindings.first(where: { $0.id == id }) else { return false }
        // 他機能の実効キーと同一は弾く（同一プロセスの二重 Carbon 登録は挙動保証外）。
        guard !isTilingKeyUsedByOthers(id: id, keyCode: keyCode, mods: mods) else { return false }
        let previous = tilingActive[id]
        hotKeys.unregister(id: id)
        let ok = hotKeys.register(id: id, keyCode: keyCode, modifiers: mods) { [weak self] in
            self?.fireTiling(binding.kind)
        }
        if ok {
            tilingActive[id] = (keyCode, mods, display)
            return true
        }
        restoreTilingHotkey(id: id, binding: binding, to: previous)
        return false
    }

    /// 他機能（他の id）が同じ keyCode+mods を実効中か。
    private func isTilingKeyUsedByOthers(id: String, keyCode: UInt32, mods: UInt32) -> Bool {
        tilingActive.contains { otherID, value in
            otherID != id && value.keyCode == keyCode && value.mods == mods
        }
    }

    /// 登録失敗時の復旧: 直前の実効値（無ければ既定）で再登録。
    /// 直前実効値も既定キーもない（D-15 の未設定行）は何も復元しない — 未登録のまま。
    private func restoreTilingHotkey(
        id: String, binding: TilingShortcuts.Binding,
        to previous: (keyCode: UInt32, mods: UInt32, display: String)?
    ) {
        let back: (keyCode: UInt32, mods: UInt32, display: String)?
        if let previous {
            back = previous
        } else if let keyCode = binding.keyCode, let mods = binding.mods {
            back = (keyCode, mods, binding.display ?? "")
        } else {
            back = nil
        }
        guard let back else { return }
        let ok = hotKeys.register(id: id, keyCode: back.keyCode, modifiers: back.mods) { [weak self] in
            self?.fireTiling(binding.kind)
        }
        if ok {
            tilingActive[id] = back
        }
    }

    /// ショートカット変更の適用（設定ウインドウから）。失敗時は旧キーへロールバック。
    /// - Returns: 新キーで登録できたか。
    private func changeHotkey(keyCode: UInt32, modifiers: UInt32, display: String) -> Bool {
        let oldKeyCode = settings.shortcutKeyCode ?? HistoryToggleShortcut.keyCode
        let oldModifiers = settings.shortcutModifiers ?? HistoryToggleShortcut.carbonModifiers
        let oldDisplay = hotkeyDisplay

        hotKeys.unregister(id: "history-toggle")
        let ok = hotKeys.register(id: "history-toggle", keyCode: keyCode, modifiers: modifiers) { [weak self] in
            self?.toggleHistoryPanel()
        }
        if ok {
            settings.shortcutKeyCode = keyCode
            settings.shortcutModifiers = modifiers
            settings.shortcutDisplay = display
            hotkeyDisplay = display
            syncMenuShortcutDisplay()
            return true
        }
        // ロールバック: 旧キーを戻す。
        _ = hotKeys.register(id: "history-toggle", keyCode: oldKeyCode, modifiers: oldModifiers) { [weak self] in
            self?.toggleHistoryPanel()
        }
        hotkeyDisplay = oldDisplay
        return false
    }

    /// 保存済み表示（"⌥⌘V"）からメニュー項目の keyEquivalent / 修飾キーを同期する。
    /// グローバルホットキーは Carbon が持つので、メニューのそれは「同じ値に見せるため」の表示同期。
    /// 記号⇔修飾キーの対応は `ShortcutRecorder.modifierSymbols`（単一のデータ源）を使う。
    private func syncMenuShortcutDisplay() {
        var mask: NSEvent.ModifierFlags = []
        var keyChar = ""
        for ch in hotkeyDisplay {
            if let match = ShortcutRecorder.modifierSymbols.first(where: { $0.symbol == String(ch) }) {
                mask.insert(match.flag)
            } else {
                keyChar = String(ch).lowercased()
            }
        }
        guard !keyChar.isEmpty else { return }
        showHistoryItem.keyEquivalent = keyChar
        showHistoryItem.keyEquivalentModifierMask = mask
    }

    /// ヘルプタブ用の表示行（設定 window から開くたび取得）。ステータスメニューから
    /// 移設したデバッグ表示（バージョン・モジュール・履歴件数・ホットキー）。
    private var helpLines: [String] {
        let conflict = hotKeys.failedIDs.contains("history-toggle") ? "（衝突）" : ""
        return [
            "KonpeTools v\(appVersion)",
            "モジュール: \(utilities.count)",
            "履歴: \(store.count) 件",
            "ホットキー: \(hotkeyDisplay)\(conflict)",
        ]
    }

    // MARK: - メニューアクション

    @objc private func showHistory() {
        toggleHistoryPanel()
    }

    private func toggleHistoryPanel() {
        panel.toggle(store: store, engine: engine)
    }

    /// 貼付権限（アクセシビリティ）の設定へ誘導。許可済なら何もしない。
    @objc private func openPastePermissionSettings() {
        guard !PasteEngine.isTrustedForPaste else { return }
        // システムの「許可しますか」ダイアログ（一覧への追加まで）+ 設定 pane を開く。
        PasteEngine.showPermissionPrompt()
        if let url = URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility") {
            NSWorkspace.shared.open(url)
        }
    }

    /// 更新確認の手動発火（R6）。結果・失敗ともに Updater がダイアログで答える。
    @objc private func checkForUpdates() {
        updater.checkFromMenu()
    }

    @objc private func openSettings() {
        let window = settingsWindow
        window.onMaxCountChange = { [weak self] value in
            self?.store.updateMaxCount(value)
        }
        window.onShortcutChange = { [weak self] keyCode, modifiers, display in
            self?.changeHotkey(keyCode: keyCode, modifiers: modifiers, display: display) ?? false
        }
        window.onAutostartChange = { wantOn in
            wantOn ? LaunchAgent.install() : LaunchAgent.uninstall()
        }
        // タブ「メニューバー表示」のバッテリー残量チェック（M12）。値は settings に
        // 即保存済み。`BatteryCenter` が読み直してアイテムを出す/隠す。
        window.onBatteryMenuBarChange = { [weak self] _ in
            self?.battery.refresh()
        }
        window.onTilingShortcutChange = { [weak self] id, keyCode, modifiers, display in
            self?.changeTilingShortcut(id: id, keyCode: keyCode, mods: modifiers, display: display) ?? false
        }
        window.onTilingShortcutReset = { [weak self] id in
            self?.resetTilingShortcut(id: id) ?? false
        }
        window.tilingDisplaysProvider = { [weak self] in
            guard let self else { return [:] }
            return self.tilingActive.mapValues { $0.display }
        }
        // ヘルプタブ（バージョン・モジュール・履歴件数・ホットキー）。開くたびに取得する。
        window.helpLinesProvider = { [weak self] in self?.helpLines ?? [] }
        window.show()
    }

    /// Info.plist の MARKETING_VERSION。無ければ development と出す。
    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }
}
