import XCTest

@testable import KonpeToolsCore

/// 共有コアが standalone でテストできること（M0 の完了条件）を確認する最小の試験。
final class HistoryItemTests: XCTestCase {
    /// JSONencode → decode の往復で値が変わらないこと（D-4 の保存形式の前提）。
    func testJSON往復で等価() throws {
        let item = HistoryItem(text: "こんにちは", date: Date(timeIntervalSince1970: 1_800_000_000))
        let data = try JSONEncoder().encode(item)
        let decoded = try JSONDecoder().decode(HistoryItem.self, from: data)
        XCTAssertEqual(decoded, item)
    }
}
