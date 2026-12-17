import Foundation

/// クリップボードに一度以上載ったテキストの履歴項目（M1 の `HistoryStore` が扱う）。
///
/// 保存は JSON 1 ファイル（D-4）。`text` と日時だけ持つ — 履歴の「辿って入力」に
/// 必要なのはこれで足りる、という割り切りが安定の来源。
public struct HistoryItem: Codable, Equatable, Sendable {
    /// 当時ペーストボードに載っていたテキスト。
    public var text: String

    /// 履歴に入った時刻。
    public var date: Date

    public init(text: String, date: Date = .now) {
        self.text = text
        self.date = date
    }
}
