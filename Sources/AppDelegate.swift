import AppKit
import KonpeToolsCore

/// KonpeTools のシェル本体。NSStatusItem とモジュール登録を持つ（M0）。
///
/// M1 以降: `utilities` にクリップボード履歴モジュールを積む。ホットキーは
/// `HotKeyCenter`（M2）で一元登録する（D-6）。
final class AppDelegate: NSObject, NSApplicationDelegate {
    /// メニューバーアイコン。
    private var statusItem: NSStatusItem!

    /// 登録済みモジュール。M0 は空（登録の穴を示すため `Utility` は import 済み）。
    private let utilities: [any Utility] = []

    /// ステータスアイテムとメニューを作る。ここはまだ機能を持たない足場。
    func applicationDidFinishLaunching(_ notification: Notification) {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)

        // ツール系アイコン（sf symbol）。画像リソースを持たない方針（軽量）。
        if let button = statusItem.button {
            button.image = NSImage(systemSymbolName: "wrench.and.screwdriver", accessibilityDescription: "KonpeTools")
        }

        // メニュー: バージョン表示・モジュール数・終了。M1 以降ここでモジュールが出稿する。
        let menu = NSMenu()
        menu.addItem(withTitle: "KonpeTools v\(appVersion)", action: nil, keyEquivalent: "")
        menu.addItem(withTitle: "モジュール: \(utilities.count)（M1 以降に積む）", action: nil, keyEquivalent: "")
        menu.addItem(.separator())
        menu.addItem(withTitle: "終了", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        statusItem.menu = menu
    }

    /// Info.plist の MARKETING_VERSION。無ければ development と出す。
    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }
}
