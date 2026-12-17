import Foundation
import KonpeToolsCore

/// 履歴からペーストボードへ戻すエンジン。M2 では「戻す」まで —
/// CGEvent での ⌘V 自動送出は D-10 により M4（正式署名之后）に追加する。
///
/// 戻したら `store.add` で選んだ項目を最新に繰り上げる（Maccy 的な順序更新）。
/// 自書き込みループ防止は `MacPasteboard` の目印 type に任せる（ここで二重にやらない）。
final class PasteEngine {
    /// 繰り上げ先の履歴。UI（件数表示）と同じインスタンスを共有する。
    let store: HistoryStore

    private let bridge: any PasteboardBridge

    init(bridge: any PasteboardBridge, store: HistoryStore) {
        self.bridge = bridge
        self.store = store
    }

    /// 選んだ履歴をペーストボードへ書き戻し、履歴上の位置を最新へ繰り上げる。
    func returnToPasteboard(_ text: String) {
        bridge.writeForPaste(text)
        store.add(text)
    }
}
