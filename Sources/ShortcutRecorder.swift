import AppKit
import Carbon.HIToolbox

/// 「クリック → 次のキー入力を capture」の自前ショートカット録音コントロール（M3）。
///
/// ローカルキー監視なので権限不要。拾った keyCode + 修飾キーを **Carbon 生整数**で返す —
/// 変換はこのシェル側でやり、Core には生値だけ渡す（D-11）。
/// 録音中は Esc でキャンセル。modifier 単体押下（⌘ だけ等）は無視して待ち続ける。
final class ShortcutRecorder: NSButton {
    /// 録音成功時: (keyCode, Carbon 修飾キー, 表示文字列 "⌥⌘V")。
    var onChange: ((UInt32, UInt32, String) -> Void)?

    /// 失敗ロールバック後に元の表示へ戻すための直近表示。
    private(set) var display: String = "" {
        didSet { title = display }
    }

    private var isRecording = false
    private var monitor: Any?

    /// 現在表示中のショートカット文字列（例 "⌥⌘V"）をセットする（初期化・ロールバック用）。
    func setDisplay(_ text: String) {
        display = text
    }

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        bezelStyle = .rounded
        setButtonType(.momentaryPushIn)
        title = "ショートカットを記録"
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not used")
    }

    @objc func startRecording() {
        guard !isRecording else { return }
        isRecording = true
        title = "キーを押してください…（Esc で中止）"
        // ローカル監視: このアプリ（設定 window）に届いたキーだけを見る。権限不要。
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self else { return event }
            if event.keyCode == UInt16(kVK_Escape) {
                self.stopRecording()
                return nil
            }
            let carbon = Self.carbonModifiers(from: event.modifierFlags)
            // 修飾キー単体の keyDown や、修飾なしの単発キーは「ショートカット」として採らない。
            let command = event.modifierFlags.contains(.command)
            let option = event.modifierFlags.contains(.option)
            let control = event.modifierFlags.contains(.control)
            // 修飾キーなしの単発キーはショートカットとして採らない（shift は他と組めば可）。
            guard command || option || control, carbon != 0 else { return nil }
            guard let key = event.charactersIgnoringModifiers?.first, !key.isWhitespace else {
                return nil
            }
            self.stopRecording()
            let text = Self.displayString(modifiers: event.modifierFlags, key: key)
            self.display = text
            self.onChange?(UInt32(event.keyCode), carbon, text)
            return nil
        }
    }

    private func stopRecording() {
        isRecording = false
        NSEvent.removeMonitor(monitor as Any)
        monitor = nil
        title = display.isEmpty ? "ショートカットを記録" : display
    }

    // MARK: - 変換（シェル側の解釈。D-11）

    /// NSEvent の修飾キー → Carbon の修飾キービット（RegisterEventHotKey に渡す形）。
    private static func carbonModifiers(from flags: NSEvent.ModifierFlags) -> UInt32 {
        var carbon: UInt32 = 0
        if flags.contains(.command) { carbon |= UInt32(cmdKey) }
        if flags.contains(.option) { carbon |= UInt32(optionKey) }
        if flags.contains(.control) { carbon |= UInt32(controlKey) }
        if flags.contains(.shift) { carbon |= UInt32(shiftKey) }
        return carbon
    }

    /// 表示文字列（Apple HIG の順: ⌃⌥⇧⌘ + 大文字キー）。
    private static func displayString(modifiers: NSEvent.ModifierFlags, key: Character) -> String {
        var text = ""
        if modifiers.contains(.control) { text += "⌃" }
        if modifiers.contains(.option) { text += "⌥" }
        if modifiers.contains(.shift) { text += "⇧" }
        if modifiers.contains(.command) { text += "⌘" }
        return text + String(key).uppercased()
    }
}
