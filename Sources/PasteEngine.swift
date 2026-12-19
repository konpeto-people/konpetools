import AppKit
import ApplicationServices
import Carbon.HIToolbox
import KonpeToolsCore

/// 履歴からペーストボードへ戻し、権限があれば ⌘V を自動送出するエンジン（D-10 の M4 分）。
///
/// 権限（アクセシビリティ）が無い場合は送出せず従来どおり手動 ⌘V に委ねる（fallback）。
/// 送出不要ならアプリは権限 0 個のまま — 「持って初めて効く」機能として落とせる。
/// 戻したら `store.add` で選んだ項目を最新に繰り上げる（文面グローバル一意・LRU）。
/// 自書き込みループ防止は `MacPasteboard` の目印 type に任せる。
final class PasteEngine {
    /// 初回誘導ダイアログは 1 セッション 1 回（選ぶたびに促すと煩わしいため）。
    private static var didPromptThisSession = false

    /// 繰り上げ先の履歴。UI（件数表示）と同じインスタンスを共有する。
    let store: HistoryStore

    private let bridge: any PasteboardBridge

    init(bridge: any PasteboardBridge, store: HistoryStore) {
        self.bridge = bridge
        self.store = store
    }

    /// 選んだ履歴を貼付板に戻し、可能なら ⌘V を自動送出する。
    /// 呼び出し側（HistoryPanel）はこれの直後に panel を閉じる —
    /// 送出は小遅延後なので「閉じきってから打たれる」（plan のリスク項対策）。
    func selectAndSend(_ text: String) {
        returnToPasteboard(text)
        if AXIsProcessTrusted() {
            scheduleCmdV()
        } else {
            promptForPermissionOnce()
        }
    }

    /// 選んだ履歴をペーストボードへ書き戻し、履歴上の位置を最新へ繰り上げる
    /// （送出なし。テストや fallback 用にはこちらも使える）。
    func returnToPasteboard(_ text: String) {
        bridge.writeForPaste(text)
        store.add(text)
    }

    /// ⌘V を小遅延で送出（フォーカス移動・panel 閉じの確定を待つ）。
    private func scheduleCmdV() {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.06) {
            Self.postCmdV()
        }
    }

    /// アクセシビリティ権限の初回誘導（システムダイアログ）。1 セッション 1 回。
    private func promptForPermissionOnce() {
        guard !Self.didPromptThisSession else { return }
        Self.didPromptThisSession = true
        Self.showPermissionPrompt()
    }

    /// 権限誘導ダイアログを出す（メニューからの再実行もここ）。
    /// プロンプト自体は TCC の「許可」ではない — 一覧に出て ON にするのはユーザー。
    static func showPermissionPrompt() {
        let options = [kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String: true] as CFDictionary
        _ = AXIsProcessTrustedWithOptions(options)
    }

    /// 現在の権限状態（メニュー表示用）。
    static var isTrustedForPaste: Bool { AXIsProcessTrusted() }

    /// CGEvent で ⌘V を送る。権限が無いと他アプリには効かない（握らず無害に失敗する）。
    private static func postCmdV() {
        let source = CGEventSource(stateID: .combinedSessionState)
        let vKey = CGKeyCode(kVK_ANSI_V)
        guard let down = CGEvent(keyboardEventSource: source, virtualKey: vKey, keyDown: true),
              let up = CGEvent(keyboardEventSource: source, virtualKey: vKey, keyDown: false) else {
            return
        }
        down.flags = .maskCommand
        up.flags = .maskCommand
        down.post(tap: .cghidEventTap)
        up.post(tap: .cghidEventTap)
    }
}
