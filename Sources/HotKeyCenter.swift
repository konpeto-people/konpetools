import AppKit
import Carbon.HIToolbox

/// Carbon ホットキー登録を全モジュール分**一元管理**する 1 個のセンター（D-6・AGENTS.md）。
///
/// 各モジュールが勝手に RegisterEventHotKey しない — 衝突検出と ID 管理を 1 箇所に寄せる。
/// Carbon は権限不要（アクセシビリティが要るのは CGEvent 送出だけ。D-6 / D-10）。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class HotKeyCenter: @unchecked Sendable {
    /// シェル内に 1 個。Carbon の C コールバックから参照する必要があるので singleton。
    static let shared = HotKeyCenter()

    /// 登録失敗（他アプリとの衝突等）した id。メニュー表示に使う。
    private(set) var failedIDs: [String] = []

    /// HotKeyID の signature（"KPTH"）。アプリ共通の接頭語なのでここで決める。
    private let signature = OSType(0x4B50_5448)

    /// id → Carbon 側の数値 ID とハンドラ。
    private var handlers: [UInt32: (id: String, handler: () -> Void)] = [:]
    private var hotKeyRefs: [UInt32: EventHotKeyRef?] = [:]
    private var nextID: UInt32 = 1
    private var eventHandlerRef: EventHandlerRef?

    private init() {}

    /// ホットキーを登録する。すでにキーが取られている場合などは false（衝突を握らない）。
    ///
    /// - Parameters:
    ///   - id: モジュール側の名前（例 `"history-toggle"`）。表示・失敗報告に使う。
    ///   - keyCode: kVK_ANSI_* 等の virtual key code。
    ///   - modifiers: cmdKey / shiftKey 等の OR。
    func register(id: String, keyCode: UInt32, modifiers: UInt32, handler: @escaping () -> Void) -> Bool {
        installEventHandlerIfNeeded()

        let numericID = nextID
        nextID += 1

        var ref: EventHotKeyRef?
        let hotKeyID = EventHotKeyID(signature: signature, id: numericID)
        let status = RegisterEventHotKey(keyCode, modifiers, hotKeyID, GetEventDispatcherTarget(), 0, &ref)
        guard status == noErr, let ref else {
            failedIDs.append(id)
            return false
        }
        handlers[numericID] = (id: id, handler: handler)
        hotKeyRefs[numericID] = ref
        return true
    }

    /// id を指定して登録解除（ショートカット変更時の old 除去用）。
    func unregister(id: String) {
        guard let numericID = handlers.first(where: { $0.value.id == id })?.key else { return }
        if let ref = hotKeyRefs[numericID] {
            UnregisterEventHotKey(ref)
        }
        hotKeyRefs[numericID] = nil
        handlers[numericID] = nil
        failedIDs.removeAll { $0 == id }
    }

    /// 全登録の状態を 1 行で（メニュー表示用）。
    var statusSummary: String {
        if failedIDs.isEmpty {
            return "ホットキー: \(handlers.count) 件登録"
        }
        return "ホットキー衝突: \(failedIDs.joined(separator: ", "))"
    }

    /// C コールバックからの入口。EventHotKeyID.id でハンドラを引く。
    fileprivate func handle(event: EventRef?) {
        guard let event else { return }
        var hotKeyID = EventHotKeyID()
        let status = GetEventParameter(
            event, EventParamName(kEventParamDirectObject), EventParamType(typeEventHotKeyID),
            nil, MemoryLayout<EventHotKeyID>.size, nil, &hotKeyID
        )
        guard status == noErr, let entry = handlers[hotKeyID.id] else { return }
        entry.handler()
    }

    /// イベントハンドラは 1 回だけインストールする（全キー共通の受け口）。
    private func installEventHandlerIfNeeded() {
        guard eventHandlerRef == nil else { return }
        var eventType = EventTypeSpec(
            eventClass: OSType(kEventClassKeyboard),
            eventKind: UInt32(kEventHotKeyPressed)
        )
        let callback: EventHandlerUPP = { _, event, _ -> OSStatus in
            HotKeyCenter.shared.handle(event: event)
            return noErr
        }
        InstallEventHandler(
            GetEventDispatcherTarget(), callback, 1, &eventType, nil, &eventHandlerRef
        )
    }
}
