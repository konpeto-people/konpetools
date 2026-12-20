import XCTest
@testable import KonpeToolsCore

/// `AppSettings`（UserDefaults 上書き・clamp）と `HistoryStore.updateMaxCount` の振る舞い。
/// 専用 suiteName を使い、実 UserDefaults を汚さない。
final class AppSettingsTests: XCTestCase {
    private var defaults: UserDefaults!
    private let suite = "KonpeToolsTests-\(UUID().uuidString)"

    override func setUpWithError() throws {
        defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
    }

    override func tearDown() {
        defaults.removePersistentDomain(forName: suite)
        defaults = nil
    }

    func testDefaultsWhenUnset() {
        let settings = AppSettings(defaults: defaults)
        XCTAssertEqual(settings.maxHistoryCount, AppSettings.defaultMaxHistoryCount)
        XCTAssertEqual(settings.pollInterval, AppSettings.defaultPollInterval, accuracy: 0.001)
        XCTAssertNil(settings.shortcutKeyCode)
        XCTAssertNil(settings.shortcutModifiers)
        XCTAssertNil(settings.shortcutDisplay)
    }

    func testRoundTrip() {
        var settings = AppSettings(defaults: defaults)
        settings.maxHistoryCount = 300
        settings.shortcutKeyCode = 4
        settings.shortcutModifiers = 2304
        settings.shortcutDisplay = "⌥⌘V"

        let reloaded = AppSettings(defaults: defaults)
        XCTAssertEqual(reloaded.maxHistoryCount, 300)
        XCTAssertEqual(reloaded.shortcutKeyCode, 4)
        XCTAssertEqual(reloaded.shortcutModifiers, 2304)
        XCTAssertEqual(reloaded.shortcutDisplay, "⌥⌘V")
    }

    func testClampProtectsAgainstExtremeAndCorruptValues() {
        var settings = AppSettings(defaults: defaults)
        settings.maxHistoryCount = 999_999
        XCTAssertEqual(settings.maxHistoryCount, 2000, "書き込み時 clamp")

        // plist を直接壊しに来た想定: 型違い・負数をねじ込んで読み取り側でも救われること
        defaults.set(-5, forKey: "maxHistoryCount")
        defaults.set("not a number", forKey: "shortcutKeyCode")
        defaults.set(-1, forKey: "shortcutModifiers")
        let reloaded = AppSettings(defaults: defaults)
        XCTAssertEqual(reloaded.maxHistoryCount, 1)
        XCTAssertNil(reloaded.shortcutKeyCode, "型違いは未設定扱い")
        XCTAssertNil(reloaded.shortcutModifiers, "負数は未設定扱い")
    }

    func testClearShortcut() {
        var settings = AppSettings(defaults: defaults)
        settings.shortcutKeyCode = 8
        settings.shortcutDisplay = "⌃⌘C"
        settings.clearShortcut()
        let reloaded = AppSettings(defaults: defaults)
        XCTAssertNil(reloaded.shortcutKeyCode)
        XCTAssertNil(reloaded.shortcutDisplay)
    }

    func testPerIdUserShortcutRoundTripAndClear() {
        let settings = AppSettings(defaults: defaults)
        XCTAssertNil(settings.userShortcut(id: "tile-left"), "未設定は nil（シェルが既定を使う）")

        settings.setUserShortcut(id: "tile-left", keyCode: 123, modifiers: 256, display: "⌘←")
        let got = settings.userShortcut(id: "tile-left")
        XCTAssertEqual(got?.keyCode, 123)
        XCTAssertEqual(got?.modifiers, 256)
        XCTAssertEqual(got?.display, "⌘←")

        // id が違えば独立。
        XCTAssertNil(settings.userShortcut(id: "tile-right"))

        settings.clearUserShortcut(id: "tile-left")
        XCTAssertNil(AppSettings(defaults: defaults).userShortcut(id: "tile-left"))
    }

    func testPerIdUserShortcut壊れ値は未設定扱い() {
        // 3 値揃って初めて「設定済み」。欠け・負数・型違いは nil として救う。
        defaults.set(123, forKey: "shortcut.tile-left.keyCode")
        defaults.set(-1, forKey: "shortcut.tile-left.modifiers")
        defaults.set("⌘←", forKey: "shortcut.tile-left.display")
        XCTAssertNil(AppSettings(defaults: defaults).userShortcut(id: "tile-left"), "負数は未設定扱い")

        defaults.removeObject(forKey: "shortcut.tile-left.modifiers")
        defaults.set(256, forKey: "shortcut.tile-left.modifiers")
        defaults.removeObject(forKey: "shortcut.tile-left.display")
        XCTAssertNil(AppSettings(defaults: defaults).userShortcut(id: "tile-left"), "表示欠けは設定済みと見なさない")
    }

    func testTilingDragRestore既定trueと書き込み往復() {
        XCTAssertTrue(AppSettings(defaults: defaults).tilingDragRestoreEnabled, "既定は ON（甜品）")
        let settings = AppSettings(defaults: defaults)
        settings.tilingDragRestoreEnabled = false
        XCTAssertFalse(AppSettings(defaults: defaults).tilingDragRestoreEnabled, "off が保存・再読込で保持")
    }

    func testDebugLog既定offと書き込み往復() {
        XCTAssertFalse(AppSettings(defaults: defaults).debugLogEnabled, "既定 OFF（通常は書かない）")
        let settings = AppSettings(defaults: defaults)
        settings.debugLogEnabled = true
        XCTAssertTrue(AppSettings(defaults: defaults).debugLogEnabled, "ON が保存・再読込で保持")
    }
}

/// 設定からの上限その場反映（縮小時に尾を落として save するか）。
final class HistoryStoreMaxCountTests: XCTestCase {
    private var directory: URL!

    override func setUpWithError() throws {
        directory = FileManager.default.temporaryDirectory
            .appendingPathComponent("MaxCountTests-\(UUID().uuidString)", isDirectory: true)
    }

    override func tearDownWithError() throws {
        try? FileManager.default.removeItem(at: directory)
    }

    func testUpdateMaxCountShrinksAndPersists() {
        let store = HistoryStore(directory: directory, maxCount: 10)
        for text in ["a", "b", "c", "d", "e"] { store.add(text) }
        XCTAssertEqual(store.count, 5)

        store.updateMaxCount(3)
        XCTAssertEqual(store.items.map(\.text), ["e", "d", "c"], "縮小時は古い尾が落ちる")

        let reloaded = HistoryStore(directory: directory, maxCount: 10)
        reloaded.load()
        XCTAssertEqual(reloaded.count, 3, "縮小結果が save されている")
    }

    func testUpdateMaxCountGrowingKeepsItems() {
        let store = HistoryStore(directory: directory, maxCount: 3)
        for text in ["a", "b", "c", "d", "e"] { store.add(text) }
        XCTAssertEqual(store.count, 3)

        store.updateMaxCount(10)
        XCTAssertTrue(store.add("f"))
        XCTAssertEqual(store.count, 4, "拡大後は上限まで積める")
    }
}
