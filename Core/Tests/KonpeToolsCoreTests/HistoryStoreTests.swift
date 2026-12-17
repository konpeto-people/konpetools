import XCTest
@testable import KonpeToolsCore

/// `HistoryStore` の振る舞い: 追加 / 直前重複スキップ / 上限頭打ち / JSON 往復 / 壊れ JSON。
/// 各テスト専用の一時ディレクトリを使い、実 Application Support は触らない。
final class HistoryStoreTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("HistoryStoreTests-\(UUID().uuidString)", isDirectory: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    /// 件数上限の既定値を持つテスト用ストア。
    private func makeStore(maxCount: Int = 3) -> HistoryStore {
        HistoryStore(directory: directory, maxCount: maxCount)
    }

    func testAddPrependsNewestFirst() {
        let store = makeStore()
        XCTAssertTrue(store.add("one"))
        XCTAssertTrue(store.add("two"))
        XCTAssertEqual(store.items.map(\.text), ["two", "one"])
    }

    func testAddMovesExistingToFront() {
        let store = makeStore()
        XCTAssertTrue(store.add("a"))
        XCTAssertTrue(store.add("b"))
        XCTAssertTrue(store.add("c"))
        XCTAssertEqual(store.items.map(\.text), ["c", "b", "a"])

        // b を再選択 → [b, c, a]（重複を作らず先頭へ移動。ユーザー要望の LRU 挙動）
        XCTAssertTrue(store.add("b"))
        XCTAssertEqual(store.items.map(\.text), ["b", "c", "a"])

        // 先頭がそのまま再選択 → 変化なし（false）。直後重複のノイズもこれで消える
        XCTAssertFalse(store.add("b"))
        XCTAssertEqual(store.items.map(\.text), ["b", "c", "a"])
        XCTAssertEqual(store.count, 3, "一意性が保たれ件数が増えない")
    }

    func testAddSkipsBlankText() {
        let store = makeStore()
        XCTAssertFalse(store.add(""))
        XCTAssertFalse(store.add("   \n\t "), "空白のみのテキストは履歴に入れない")
        XCTAssertEqual(store.count, 0)
    }

    func testAddTrimsSurroundingWhitespace() {
        let store = makeStore()
        XCTAssertTrue(store.add("  hello \n"))
        XCTAssertEqual(store.items.first?.text, "hello")
    }

    func testCapDropsOldest() {
        let store = makeStore(maxCount: 3)
        for text in ["a", "b", "c", "d"] {
            store.add(text)
        }
        XCTAssertEqual(store.count, 3)
        XCTAssertEqual(store.items.map(\.text), ["d", "c", "b"], "古い尾が落ちる")
    }

    func testSaveLoadRoundTrip() throws {
        let store = makeStore()
        store.add("first")
        store.add("second")

        let reloaded = makeStore()
        reloaded.load()
        XCTAssertEqual(reloaded.items.map(\.text), ["second", "first"])
        let savedDate = try XCTUnwrap(store.items.first?.date)
        let loadedDate = try XCTUnwrap(reloaded.items.first?.date)
        XCTAssertEqual(loadedDate.timeIntervalSince1970, savedDate.timeIntervalSince1970,
                       accuracy: 1.0, "iso8601 往復で秒オーダーの丸め以内")
    }

    func testLoadCorruptedJSONStartsEmpty() throws {
        let store = makeStore()
        store.add("keep-me")
        try "not json {{{".data(using: .utf8)!.write(to: store.fileURL)

        let reloaded = makeStore()
        reloaded.load()
        XCTAssertEqual(reloaded.count, 0, "壊れた JSON では空開始（起動が最優先）")
        XCTAssertTrue(reloaded.add("fresh"), "空開始後も普通に追加できる")
    }

    func testLoadWithoutFileStartsEmpty() {
        let store = makeStore()
        store.load() // ファイル無しで落ちないこと
        XCTAssertEqual(store.count, 0)
    }

    func testLoadDedupesKeepingMostRecent() throws {
        // 重複込みの旧ファイル [a, b, b, z]（新しい順）→ 最初の出現だけ残して [a, b, z]
        let store = makeStore()
        let base = Date()
        let legacy = ["a", "b", "b", "z"].enumerated()
            .map { HistoryItem(text: $0.element, date: base - Double($0.offset)) }
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601 // 保存フォーマットに合わせる
        try FileManager.default.createDirectory(at: store.fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try encoder.encode(legacy).write(to: store.fileURL)

        let reloaded = makeStore()
        reloaded.load()
        XCTAssertEqual(reloaded.items.map(\.text), ["a", "b", "z"], "重複は出现位置が新しい方だけ残す")
    }
}
