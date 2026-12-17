import AppKit
import KonpeToolsCore

/// KonpeTools のシェル本体。NSStatusItem とモジュール登録を持つ。
///
/// M1: クリップボード履歴記録モジュールを登録・起動する。履歴を出す・ペーストするのは M2、
/// ホットキーは `HotKeyCenter`（M2）で一元登録する（D-6）。
final class AppDelegate: NSObject, NSApplicationDelegate, NSMenuDelegate {
    /// メニューバーアイコン。
    private var statusItem: NSStatusItem!

    /// 履歴件数表示用メニュー項目。メニューを開くたびに更新する（記録が生きていることの目視口）。
    private var historyCountItem: NSMenuItem!

    /// クリップボード履歴記録モジュール（M1 の主役）。
    private let historyModule = ClipboardHistoryModule()

    /// 登録済みモジュール。`Utility` として出稿された機能をここに積む。
    private var utilities: [any Utility] { [historyModule] }

    /// ステータスアイテムとメニューを作り、記録モジュールを起動する。
    func applicationDidFinishLaunching(_ notification: Notification) {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)

        // ツール系アイコン（sf symbol）。画像リソースを持たない方針（軽量）。
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "wrench.and.screwdriver", accessibilityDescription: "KonpeTools")
        }

        // メニュー: バージョン・モジュール数・履歴件数・終了。M2 以降ここでモジュールが出稿する。
        let menu = NSMenu()
        menu.delegate = self // openMenu で件数を更新するため
        menu.addItem(withTitle: "KonpeTools v\(appVersion)", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "モジュール: \(utilities.count)", action: nil, keyEquivalent: "")
        historyCountItem = menu.addItem(
            withTitle: "履歴: \(historyModule.store.count) 件", action: nil, keyEquivalent: ""
        )
        menu.addItem(.separator())
        menu.addItem(withTitle: "終了", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        statusItem.menu = menu

        historyModule.start()
    }

    /// メニューを開く直前。履歴件数を最新にしておく。
    func menuNeedsUpdate(_ menu: NSMenu) {
        historyCountItem.title = "履歴: \(historyModule.store.count) 件"
    }

    /// Info.plist の MARKETING_VERSION。無ければ development と出す。
    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }
}
