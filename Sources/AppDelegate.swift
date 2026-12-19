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
        case nextDisplay
        case prevDisplay
    }

    /// 1 キー分。id は保存・HotKeyCenter 共通の安定識別子（表示名が変わっても変えない）。
    struct Binding {
        let id: String
        /// 設定 window での行ラベル。
        let label: String
        let keyCode: UInt32
        let mods: UInt32
        let display: String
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
        Binding(id: "tile-prev-display", label: "前のディスプレイへ",
                keyCode: UInt32(kVK_LeftArrow), mods: UInt32(controlKey | optionKey | shiftKey), display: "⌃⌥⇧←", kind: .prevDisplay),
        Binding(id: "tile-next-display", label: "次のディスプレイへ",
                keyCode: UInt32(kVK_RightArrow), mods: UInt32(controlKey | optionKey | shiftKey), display: "⌃⌥⇧→", kind: .nextDisplay),
    ]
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
        let mine = Bundle.main.bundleIdentifier ?? AppIdentity.bundleID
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
        pastePermissionItem.title = pastePermissionTitle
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
    private func applyTilingHotkeys() {
        for binding in TilingShortcuts.bindings {
            let user = settings.userShortcut(id: binding.id)
            let keyCode = user?.keyCode ?? binding.keyCode
            let mods = user?.modifiers ?? binding.mods
            let display = user?.display ?? binding.display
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

    /// タイルホットキー発火の dispatch（動作はキー表の Kind が持つ）。
    private func fireTiling(_ kind: TilingShortcuts.Kind) {
        switch kind {
        case .tile(let tile): tiling.apply(tile)
        case .toggleMaximize: tiling.toggleMaximize()
        case .nextDisplay: tiling.sendToDisplay(offset: 1)
        case .prevDisplay: tiling.sendToDisplay(offset: -1)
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
    private func resetTilingShortcut(id: String) -> Bool {
        guard let binding = TilingShortcuts.bindings.first(where: { $0.id == id }) else { return false }
        guard applyTilingKey(
            id: id, keyCode: binding.keyCode, mods: binding.mods, display: binding.display
        ) else { return false }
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
    private func restoreTilingHotkey(
        id: String, binding: TilingShortcuts.Binding,
        to previous: (keyCode: UInt32, mods: UInt32, display: String)?
    ) {
        let back = previous ?? (binding.keyCode, binding.mods, binding.display)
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
        window.show()
    }

    /// Info.plist の MARKETING_VERSION。無ければ development と出す。
    private var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }
}
