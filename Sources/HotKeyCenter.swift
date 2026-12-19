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

    /// 1 キー分の登録状態。suspend/resume で再登録する必要があるので
    /// keyCode/modifiers も保持する（ref だけでは再登録できない）。
    private struct Entry {
        let carbonID: UInt32
        let id: String
        let keyCode: UInt32
        let modifiers: UInt32
        let handler: () -> Void
        var ref: EventHotKeyRef?
    }

    /// numericID（自動採番）→ 登録済みキー。
    private var entries: [UInt32: Entry] = [:]
    private var nextID: UInt32 = 1
    private var eventHandlerRef: EventHandlerRef?
    /// 録音中の一時退避状態（suspendAll/resumeAll の二重実行防止）。
    private var isSuspended = false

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

        guard let ref = registerCarbonKey(carbonID: numericID, keyCode: keyCode, modifiers: modifiers) else {
            failedIDs.append(id)
            return false
        }
        entries[numericID] = Entry(
            carbonID: numericID, id: id, keyCode: keyCode, modifiers: modifiers, handler: handler, ref: ref
        )
        return true
    }

    /// id を指定して登録解除（ショートカット変更時の old 除去用）。
    func unregister(id: String) {
        guard let numericID = entries.first(where: { $0.value.id == id })?.key else { return }
        if let ref = entries[numericID]?.ref {
            UnregisterEventHotKey(ref)
        }
        entries.removeValue(forKey: numericID)
        failedIDs.removeAll { $0 == id }
    }

    /// 全キーを一時退避（**ショートカット録音中**に呼ぶ）。Carbon ホットキーはキーウィンドウより
    /// 手前の層でキーを消費するため、見かけ上無視するだけでは録音コントロールにキーが届かない。
    /// 設定しようとしているキーが自アプリの動作として発火もしない（実体験どおりの UX）。
    /// 登録解除だけで再登録は `resumeAll()`。
    func suspendAll() {
        guard !isSuspended else { return }
        isSuspended = true
        for numericID in entries.keys {
            if let ref = entries[numericID]?.ref {
                UnregisterEventHotKey(ref)
            }
            entries[numericID]?.ref = nil
        }
    }

    /// 退避から復帰（録音終了時）。再登録に失敗したキーは failedIDs に出る
    /// （数秒の録音中に他所へ取られる確率は低いが、万一はメニューの衝突表示で可視化）。
    func resumeAll() {
        guard isSuspended else { return }
        for numericID in entries.keys {
            guard var entry = entries[numericID], entry.ref == nil else { continue }
            if let ref = registerCarbonKey(
                carbonID: entry.carbonID, keyCode: entry.keyCode, modifiers: entry.modifiers
            ) {
                entry.ref = ref
                failedIDs.removeAll { $0 == entry.id }
            } else if !failedIDs.contains(entry.id) {
                failedIDs.append(entry.id)
            }
            entries[numericID] = entry
        }
        isSuspended = false
    }

    /// `RegisterEventHotKey` 1 件分（`register` の初回登録と `resumeAll` の再登録で共有）。
    /// 成功で `EventHotKeyRef`、失敗（他アプリ衝突等）で nil。成否の扱い（failedIDs 等）は呼び出し側。
    private func registerCarbonKey(carbonID: UInt32, keyCode: UInt32, modifiers: UInt32) -> EventHotKeyRef? {
        var ref: EventHotKeyRef?
        let hotKeyID = EventHotKeyID(signature: signature, id: carbonID)
        let status = RegisterEventHotKey(keyCode, modifiers, hotKeyID, GetEventDispatcherTarget(), 0, &ref)
        guard status == noErr else { return nil }
        return ref
    }

    /// 全登録の状態を 1 行で（メニュー表示用）。
    var statusSummary: String {
        if failedIDs.isEmpty {
            return "ホットキー: \(entries.count) 件登録"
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
        guard status == noErr, let entry = entries[hotKeyID.id] else { return }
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
