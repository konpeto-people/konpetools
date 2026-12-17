import AppKit
import Carbon.HIToolbox
import KonpeToolsCore

/// 履歴パネル開閉ショートカットの唯一の定義置き（既定 **⌘⌥V**。2026-12-17 ユーザー希望で ⌘⇧V から変更）。
/// ユーザー上書き（AppSettings 経由）は M3。Carbon 側とメニュー側で値がズレないよう 1 箇所に寄せる。
private enum HistoryToggleShortcut {
    static let keyCode = UInt32(kVK_ANSI_V)
    /// Carbon 修飾キー（⌘⌥）。
    static let carbonModifiers = UInt32(cmdKey | optionKey)
    /// AppKit メニュー表示用の修飾キー（同じ ⌘⌥ を別表現で）。
    static let menuMask: NSEvent.ModifierFlags = [.command, .option]
}

/// KonpeTools のシェル本体。NSStatusItem・モジュール登録・ホットキー結線を持つ。
///
/// M2: ⌘⌥V で履歴パネル（nonactivating）を開き、選べば貼付板に戻る。
/// ⌘V の自動送出は D-10 により M4（正式署名之后）。ホットキーは `HotKeyCenter` 1 個で一元管理（D-6）。
final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    /// メニューバーアイコン。
    private var statusItem: NSStatusItem!

    /// メニューのライブ表示用項目（履歴件数・ホットキー状態）。
    private var historyCountItem: NSMenuItem!
    private var hotKeyStatusItem: NSMenuItem!

    // 共有リソースは 1 instance を回す（store をまたいだ順序のズレを防ぐ）。
    /// 貼付板への唯一の穴の実装。記録（module）と戻し（engine）で同一 instance。
    private let pasteboard = MacPasteboard()

    private lazy var store = HistoryStore()
    private lazy var historyModule = ClipboardHistoryModule(bridge: pasteboard, store: store)
    private lazy var engine = PasteEngine(bridge: pasteboard, store: store)
    private lazy var panel = HistoryPanel()

    /// ホットキーはシェル内に 1 個。モジュールはここ経由で登録する（AGENTS.md）。
    private let hotKeys = HotKeyCenter.shared

    /// 登録済みモジュール。`Utility` として出稿された機能をここに積む。
    private var utilities: [any Utility] { [historyModule] }

    /// ステータスアイテムとメニューを作り、記録とホットキーを起動する。
    func applicationDidFinishLaunching(_ notification: Notification) {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)

        // ツール系アイコン（sf symbol）。画像リソースを持たない方針（軽量）。
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "wrench.and.screwdriver", accessibilityDescription: "KonpeTools")
        }

        // メニュー: バージョン・モジュール数・履歴件数・ホットキー状態・履歴表示・終了。
        let menu = NSMenu()
        menu.delegate = self // openMenu でライブ項目を更新するため
        menu.addItem(withTitle: "KonpeTools v\(appVersion)", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "モジュール: \(utilities.count)", action: nil, keyEquivalent: "")
        historyCountItem = menu.addItem(
            withTitle: "履歴: \(store.count) 件", action: nil, keyEquivalent: ""
        )
        hotKeyStatusItem = menu.addItem(
            withTitle: hotKeys.statusSummary, action: nil, keyEquivalent: ""
        )
        menu.addItem(.separator())
        // ローカルショートカット。アプリ前面時だけの表示用で、実運用は Carbon ホットキーが使われる。
        let showHistoryItem = menu.addItem(withTitle: "履歴を表示…", action: #selector(showHistory), keyEquivalent: "v")
        showHistoryItem.keyEquivalentModifierMask = HistoryToggleShortcut.menuMask
        menu.addItem(withTitle: "終了", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        statusItem.menu = menu

        historyModule.start()

        // ⌘⌥V = 履歴パネル開閉。Carbon なので権限不要（D-6）。
        // 戻り値（成否）は破棄してよい — 失敗は hotKeys.failedIDs に残りメニューに出る。
        _ = hotKeys.register(
            id: "history-toggle",
            keyCode: HistoryToggleShortcut.keyCode,
            modifiers: HistoryToggleShortcut.carbonModifiers
        ) { [weak self] in
            self?.toggleHistoryPanel()
        }
    }

    /// メニューを開く直前。履歴件数とホットキー状態を最新にしておく。
    func menuNeedsUpdate(_ menu: NSMenu) {
        historyCountItem.title = "履歴: \(store.count) 件"
        hotKeyStatusItem.title = hotKeys.statusSummary
    }

    /// ⌘⌥V（Carbon）とメニュー項目の共用入口。パネル開閉。
    @objc private func showHistory() {
        toggleHistoryPanel()
    }

    private func toggleHistoryPanel() {
        panel.toggle(store: store, engine: engine)
    }

    /// Info.plist の MARKETING_VERSION。無ければ development と出す。
    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }
}
