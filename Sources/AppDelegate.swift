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

/// ウィンドウタイルのホットキー既定（**ユーザー指定 2026-12-19・D-13**）。ここだけに置く。
/// ⌘ 矢印の直取りは ⌘←/→（行頭/行末カーソル）等のテキスト編集を全アプリから奪う代償を
/// ユーザーが自覚のうえ選択。他アプリのグローバルキーと衝突したら failedIDs に出る。
private enum TilingShortcuts {
    /// 左右半分・最大化（⌘←/→/↑）。
    static let half = UInt32(cmdKey)
    /// 上側 1/4（⌘⌃←/→）。
    static let topQuarter = UInt32(cmdKey | controlKey)
    /// 下側 1/4（⌘⇧←/→）。
    static let bottomQuarter = UInt32(cmdKey | shiftKey)
    /// ディスプレイ間移動（⌃⌥⇧←/→・指定リスト外なので従来のまま維持）。
    static let crossDisplay = UInt32(controlKey | optionKey | shiftKey)
}

/// KonpeTools のシェル本体。NSStatusItem・モジュール登録・ホットキー・設定結線を持つ。
///
/// M3: 設定（件数上限・ショートカット・ログイン時起動）と単一インスタンスガード。
/// ⌘V の自動送出は D-10 により M4（正式署名之后）。ホットキーは `HotKeyCenter` 1 個（D-6）。
final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    /// メニューバーアイコン。
    private var statusItem: NSStatusItem!

    /// メニューのライブ表示用項目。
    private var historyCountItem: NSMenuItem!
    private var hotKeyStatusItem: NSMenuItem!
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
    private let hotKeys = HotKeyCenter.shared

    /// 現在登録中のホットキー表示（ホットキー衝突時にもそのまま見せる）。
    private var hotkeyDisplay = HistoryToggleShortcut.display

    /// 登録済みモジュール。`Utility` として出稿された機能をここに積む。
    private var utilities: [any Utility] { [historyModule, tiling] }

    /// ステータスアイテムとメニューを作り、記録とホットキーを起動する。
    func applicationDidFinishLaunching(_ notification: Notification) {
        // 単一インスタンスガード（D-12）: LaunchAgent と手動起動の二重起動を止める。
        let mine = Bundle.main.bundleIdentifier ?? "app.konpeto.konpetools"
        let others = NSRunningApplication.runningApplications(withBundleIdentifier: mine)
            .filter { $0.processIdentifier != getpid() }
        guard others.isEmpty else {
            NSApp.terminate(nil)
            return
        }

        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)

        // ツール系アイコン（sf symbol）。画像リソースを持たない方針（軽量）。
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "wrench.and.screwdriver", accessibilityDescription: "KonpeTools")
        }

        // メニュー: バージョン・モジュール数・履歴件数・ホットキー・履歴表示・設定・終了。
        let menu = NSMenu()
        menu.delegate = self
        menu.addItem(withTitle: "KonpeTools v\(appVersion)", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "モジュール: \(utilities.count)", action: nil, keyEquivalent: "")
        historyCountItem = menu.addItem(
            withTitle: "履歴: \(store.count) 件", action: nil, keyEquivalent: ""
        )
        hotKeyStatusItem = menu.addItem(withTitle: hotkeyStatusText(), action: nil, keyEquivalent: "")
        menu.addItem(.separator())
        // ローカルショートカットの表示。実運用の全局キーは Carbon 側（这里是同一値に同期する）。
        showHistoryItem = menu.addItem(
            withTitle: "履歴を表示…", action: #selector(showHistory), keyEquivalent: "v"
        )
        showHistoryItem.keyEquivalentModifierMask = [.command, .option]
        menu.addItem(withTitle: "設定…", action: #selector(openSettings), keyEquivalent: ",")
        // 貼付権限（アクセシビリティ）の状態表示と誘導。未許可クリックでシステム設定へ。
        // 初回構築時にも実態を見ておく（menuNeedsUpdate でも毎回更新）。
        pastePermissionItem = menu.addItem(
            withTitle: PasteEngine.isTrustedForPaste ? "貼付権限: 許可済" : "貼付権限: 未許可（クリックで設定）",
            action: #selector(openPastePermissionSettings), keyEquivalent: ""
        )
        // ウィンドウタイル（M5）の使い方表示。静的（権限は⌘Vと同一なので項目は兼ねる）。
        menu.addItem(withTitle: "タイル: ⌘←/→ 半・⌘⌃←/→ 上1/4・⌘⇧←/→ 下1/4・⌘↑ 最大化",
                     action: nil, keyEquivalent: "")
        menu.addItem(.separator())
        menu.addItem(withTitle: "終了", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        statusItem.menu = menu

        historyModule.start()
        applyInitialHotkey()
        applyTilingHotkeys()
    }

    /// メニューを開く直前。ライブ項目を更新する。
    func menuNeedsUpdate(_ menu: NSMenu) {
        historyCountItem.title = "履歴: \(store.count) 件"
        hotKeyStatusItem.title = hotkeyStatusText()
        pastePermissionItem.title = PasteEngine.isTrustedForPaste
            ? "貼付権限: 許可済"
            : "貼付権限: 未許可（クリックで設定）"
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

    /// ウィンドウタイルのホットキー（ユーザー指定 2026-12-19・D-13）。衝突した id は failedIDs に出る。
    private func applyTilingHotkeys() {
        let tiles: [(id: String, keyCode: UInt32, mods: UInt32, tile: Tile)] = [
            ("tile-left", UInt32(kVK_LeftArrow), TilingShortcuts.half, .leftHalf),
            ("tile-right", UInt32(kVK_RightArrow), TilingShortcuts.half, .rightHalf),
            ("tile-max", UInt32(kVK_UpArrow), TilingShortcuts.half, .maximized),
            ("tile-top-left", UInt32(kVK_LeftArrow), TilingShortcuts.topQuarter, .topLeft),
            ("tile-bottom-left", UInt32(kVK_LeftArrow), TilingShortcuts.bottomQuarter, .bottomLeft),
            ("tile-top-right", UInt32(kVK_RightArrow), TilingShortcuts.topQuarter, .topRight),
            ("tile-bottom-right", UInt32(kVK_RightArrow), TilingShortcuts.bottomQuarter, .bottomRight),
        ]
        for entry in tiles {
            _ = hotKeys.register(id: entry.id, keyCode: entry.keyCode, modifiers: entry.mods) { [weak self] in
                if entry.tile == .maximized {
                    self?.tiling.toggleMaximize()  // ⌘↑ は再押下でタイル前へ復元
                } else {
                    self?.tiling.apply(entry.tile)
                }
            }
        }
        // ディスプレイ間移動（指定リストになかったので従来キーを維持）。
        _ = hotKeys.register(id: "tile-next-display", keyCode: UInt32(kVK_RightArrow), modifiers: TilingShortcuts.crossDisplay) { [weak self] in
            self?.tiling.sendToDisplay(offset: 1)
        }
        _ = hotKeys.register(id: "tile-prev-display", keyCode: UInt32(kVK_LeftArrow), modifiers: TilingShortcuts.crossDisplay) { [weak self] in
            self?.tiling.sendToDisplay(offset: -1)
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
    /// 全局キーは Carbon が持つので、メニューのそれは「同じ値に見せるため」の表示同期。
    private func syncMenuShortcutDisplay() {
        let symbols: [(String, NSEvent.ModifierFlags)] = [
            ("⌃", .control), ("⌥", .option), ("⇧", .shift), ("⌘", .command),
        ]
        var mask: NSEvent.ModifierFlags = []
        var keyChar = ""
        for ch in hotkeyDisplay {
            if let match = symbols.first(where: { $0.0 == String(ch) }) {
                mask.insert(match.1)
            } else {
                keyChar = String(ch).lowercased()
            }
        }
        guard !keyChar.isEmpty else { return }
        showHistoryItem.keyEquivalent = keyChar
        showHistoryItem.keyEquivalentModifierMask = mask
    }

    private func hotkeyStatusText() -> String {
        if hotKeys.failedIDs.contains("history-toggle") {
            return "ホットキー衝突: \(hotkeyDisplay)"
        }
        return "ホットキー: \(hotkeyDisplay)"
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
        window.show()
    }

    /// Info.plist の MARKETING_VERSION。無ければ development と出す。
    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }
}
