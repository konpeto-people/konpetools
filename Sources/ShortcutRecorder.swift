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

    /// Esc で中止したとき（onChange は通らない）。状態行のメッセージ戻しなど用。
    var onCancel: (() -> Void)?

    /// 失敗ロールバック後に元の表示へ戻すための直近表示。
    private(set) var display: String = "" {
        didSet { title = display }
    }

    private var isRecording = false
    private var monitor: Any?

    /// 同時に 1 つの録音のみ（別レコーダをクリックしたら旧録音は中止）。
    /// 2 つのローカル monitor が同じキー入力を二度食べると、1 回の録音で 2 機能が動く事故になる。
    private static var recording: ShortcutRecorder?

    /// 録音中の録音コントロールを中止する（設定 window を閉じるとき —
    /// 閉じた後にグローバルホットキーが退避されたままになるのを防ぐ）。
    static func cancelActiveRecording() {
        recording?.stopRecording()
    }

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
        Self.recording?.stopRecording()
        Self.recording = self
        // 録音中はこのアプリのグローバルホットキーを一時退避 — そうしないと、設定しようとして
        // 押したキー（例 ⌘←）が Carbon に消費されて録れず、しかもタイルが発火する。
        HotKeyCenter.shared.suspendAll()
        isRecording = true
        title = "キーを押してください…（Esc で中止）"
        // ローカル監視: このアプリ（設定 window）に届いたキーだけを見る。権限不要。
        monitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self else { return event }
            if event.keyCode == UInt16(kVK_Escape) {
                self.stopRecording()
                self.onCancel?()  // 中止連絡（状態行の復元用）。onChange は発火しない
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
        if Self.recording === self {
            Self.recording = nil
            HotKeyCenter.shared.resumeAll()
        }
    }

    // MARK: - 変換（シェル側の解釈。D-11）

    /// 表示記号 ⇔ 修飾キーの対応表（Apple HIG の順 ⌃⌥⇧⌘）。
    /// **組み立て（`displayString`）と解析（AppDelegate `syncMenuShortcutDisplay`）で共有する
    /// 単一のデータ源** — 記号の追加・変更はこの表だけ触ればよい。
    static let modifierSymbols: [(symbol: String, flag: NSEvent.ModifierFlags)] = [
        ("⌃", .control), ("⌥", .option), ("⇧", .shift), ("⌘", .command),
    ]

    /// NSEvent の修飾キー → Carbon の修飾キービット（RegisterEventHotKey に渡す形）。
    private static func carbonModifiers(from flags: NSEvent.ModifierFlags) -> UInt32 {
        var carbon: UInt32 = 0
        if flags.contains(.command) { carbon |= UInt32(cmdKey) }
        if flags.contains(.option) { carbon |= UInt32(optionKey) }
        if flags.contains(.control) { carbon |= UInt32(controlKey) }
        if flags.contains(.shift) { carbon |= UInt32(shiftKey) }
        return carbon
    }

    /// 表示文字列（`modifierSymbols` の順 = Apple HIG の順: ⌃⌥⇧⌘ + キー）。
    private static func displayString(modifiers: NSEvent.ModifierFlags, key: Character) -> String {
        var text = ""
        for entry in modifierSymbols where modifiers.contains(entry.flag) {
            text += entry.symbol
        }
        return text + keySymbol(key)
    }

    /// 特殊キー → 記号。矢印キー等の charactersIgnoringModifiers は私的領域コード（0xF7xx）で、
    /// そのまま表示するとグリフがなく「?」になる（実測）。未収録のキーは大文字化フォールバック。
    private static func keySymbol(_ key: Character) -> String {
        switch key.unicodeScalars.first?.value ?? 0 {
        case 0xF700: return "↑"  // NSUpArrowFunctionKey
        case 0xF701: return "↓"  // NSDownArrowFunctionKey
        case 0xF702: return "←"  // NSLeftArrowFunctionKey
        case 0xF703: return "→"  // NSRightArrowFunctionKey
        case 0xF728: return "⌦"  // 前方削除
        case 0x7F: return "⌫"    // Backspace
        case 0x0D, 0x03: return "↩"  // Return
        case 0x09: return "⇥"  // Tab
        case 0x20: return "␣"  // Space
        default: return String(key).uppercased()
        }
    }
}
