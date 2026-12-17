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

    func testAddSkipsSameAsLatest() {
        let store = makeStore()
        XCTAssertTrue(store.add("same"))
        XCTAssertFalse(store.add("same"), "直前と同じテキストは追加しない（重複寄せ）")
        XCTAssertTrue(store.add("other"))
        XCTAssertTrue(store.add("same"), "間に別テキストが入れば再追加される")
        XCTAssertEqual(store.items.map(\.text), ["same", "other", "same"])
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
}
