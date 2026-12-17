import AppKit
import KonpeToolsCore

/// 設定ウインドウ（M3）。件数上限・履歴ショートカット・ログイン時起動の 3 項目だけ。
///
/// 値は変更即保存・即反映（OK ボタン方式にしない — 甜品は軽く）。
/// 反映の口は AppDelegate がクロージャで渡す（モジュール同士 direct 結線を避ける）。
/// 設定はフォーカスして打ち込むものなので、履歴パネルと違い通常 titled window。
final class SettingsWindow: NSObject, NSWindowDelegate, NSTextFieldDelegate {
    // MARK: - 反映口（AppDelegate 結線）

    /// 件数上限の変更（新上限）。
    var onMaxCountChange: ((Int) -> Void)?
    /// ショートカット変更（keyCode, Carbon 修飾, 表示）。false を返すと失敗＝ロールバック。
    var onShortcutChange: ((UInt32, UInt32, String) -> Bool)?
    /// ログイン時起動の切替。true=install。返り値は失敗文言（nil=成功）。
    var onAutostartChange: ((Bool) -> String?)?

    // MARK: - 部品

    private var window: NSWindow?
    private let countField = NSTextField()
    private let stepper = NSStepper()
    private let recorder = ShortcutRecorder()
    private let autostartCheck = NSButton(checkboxWithTitle: "ログイン時に起動", target: nil, action: nil)
    private let statusLabel = NSTextField(labelWithString: "")
    private let settings: AppSettings

    init(settings: AppSettings) {
        self.settings = settings
    }

    /// ウインドウを開く（開き済みなら前面に出すだけ）。
    func show() {
        if window == nil { build() }
        guard let window else { return }
        refreshFromSettings()
        window.center()
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    /// 設定ウインドウからの操作は閉じてもアプリを終了しない。
    func windowShouldClose(_ sender: NSWindow) -> Bool {
        recorder.setDisplay(currentRecorderText())
        return true
    }

    // MARK: - 組み立て

    private func build() {
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 380, height: 240),
            styleMask: [.titled, .closable],
            backing: .buffered,
            defer: false
        )
        window.title = "KonpeTools 設定"
        window.isReleasedWhenClosed = false
        window.delegate = self

        let content = NSView()

        // 件数上限: 数字フィールド + stepper（1〜2000、AppSettings 側でも clamp）。
        // 入力中は controlTextDidChange で即反映、Enter / フォーカスアウトで正規化。
        let countLabel = NSTextField(labelWithString: "履歴の件数上限:")
        countField.alignment = .right
        countField.delegate = self
        countField.target = self
        countField.action = #selector(countFieldChanged)
        stepper.minValue = 1
        stepper.maxValue = 2000
        stepper.increment = 1
        stepper.target = self
        stepper.action = #selector(stepperChanged)

        // ショートカット: 録音コントロール。既定表示は結線側（AppDelegate）がセットする。
        let shortcutLabel = NSTextField(labelWithString: "履歴のショートカット:")
        recorder.target = self
        recorder.action = #selector(recorderClicked)
        recorder.onChange = { [weak self] keyCode, modifiers, display in
            guard let self else { return }
            let ok = self.onShortcutChange?(keyCode, modifiers, display) ?? false
            if !ok {
                // 登録失敗（衝突）は元に戻して警告表示。
                self.recorder.setDisplay(self.currentRecorderText())
                self.statusLabel.stringValue = "そのキーは登録できませんでした（衝突の可能性）。元に戻しました"
            } else {
                self.statusLabel.stringValue = ""
            }
        }

        // ログイン時起動（LaunchAgent install/uninstall）。
        autostartCheck.target = self
        autostartCheck.action = #selector(autostartToggled)
        let note = NSTextField(labelWithString: "※ .app を移動したら、チェックを外して入れ直してください")
        note.font = .systemFont(ofSize: 10)
        note.textColor = .secondaryLabelColor
        statusLabel.font = .systemFont(ofSize: 11)
        statusLabel.textColor = .secondaryLabelColor

        let stack = NSStackView(views: [
            row(leading: countLabel, trailing: NSStackView(views: [countField, stepper])),
            row(leading: shortcutLabel, trailing: recorder),
            autostartCheck,
            note,
            statusLabel,
        ])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        content.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: content.topAnchor, constant: 20),
            stack.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 20),
            stack.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -20),
        ])
        window.contentView = content
        self.window = window
    }

    /// 「ラベル: ── コントロール」の横 1 行。コントロール列は均等に伸びる。
    private func row(leading: NSView, trailing: NSView) -> NSView {
        let stack = NSStackView(views: [leading, trailing])
        stack.orientation = .horizontal
        stack.spacing = 8
        leading.setContentHuggingPriority(.defaultHigh, for: .horizontal)
        return stack
    }

    /// 現在の状態をフォームへ写す（表示のたびに同期）。
    private func refreshFromSettings() {
        countField.integerValue = settings.maxHistoryCount
        stepper.integerValue = settings.maxHistoryCount
        autostartCheck.state = LaunchAgent.isInstalled ? .on : .off
        statusLabel.stringValue = ""
    }

    /// ロールバック時に録音コントロールへ戻す表示（保存済みのもの）。
    private func currentRecorderText() -> String {
        settings.shortcutDisplay ?? ""
    }

    // MARK: - アクション（変更即反映）

    /// 入力中のリアルタイム反映。打っている途中の中途半端な値（空・0）は適用しない。
    func controlTextDidChange(_ notification: Notification) {
        let raw = countField.integerValue
        guard raw >= 1 else { return }
        settings.maxHistoryCount = raw
        onMaxCountChange?(settings.maxHistoryCount)
    }

    /// Enter / フォーカスアウト時の正規化（clamp 結果をフィールドと stepper に戻す）。
    @objc private func countFieldChanged() {
        let value = max(10, min(2000, countField.integerValue))
        countField.integerValue = value
        stepper.integerValue = value
        settings.maxHistoryCount = value
        onMaxCountChange?(value)
    }

    @objc private func stepperChanged() {
        countField.integerValue = stepper.integerValue
        countFieldChanged()
    }

    @objc private func recorderClicked() {
        statusLabel.stringValue = ""
        recorder.startRecording()
    }

    @objc private func autostartToggled() {
        let wantOn = autostartCheck.state == .on
        let error = onAutostartChange?(wantOn)
        if let error {
            // 失敗したらチェックを押し戻す。
            autostartCheck.state = wantOn ? .off : .on
            statusLabel.stringValue = error
        } else {
            statusLabel.stringValue = wantOn
                ? "ログイン時に起動するようになりました: \(LaunchAgent.plistURL.path)"
                : "ログイン時起動を解除しました"
        }
    }
}
