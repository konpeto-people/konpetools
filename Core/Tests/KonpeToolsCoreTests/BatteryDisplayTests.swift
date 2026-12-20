import XCTest
@testable import KonpeToolsCore

/// `BatteryDisplay.menuDisplay` の表示規則（M12）。テーブルで分岐を押さえる。
final class BatteryDisplayTests: XCTestCase {
    private func display(
        _ hasBattery: Bool, _ onBattery: Bool, _ charging: Bool = false,
        percent: Int? = 50, minutes: Int? = nil
    ) -> BatteryDisplay.MenuDisplay? {
        BatteryDisplay.menuDisplay(
            hasBattery: hasBattery, isOnBattery: onBattery, isCharging: charging,
            percent: percent, remainingMinutes: minutes
        )
    }

    func testNoBatteryIsHidden() {
        XCTAssertNil(display(false, false))
        XCTAssertNil(display(false, true, percent: 80, minutes: 120))
    }

    func testChargingTakesPrecedence() {
        let d = display(true, false, /* charging */ true, minutes: 30)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "充電中", level: .charging))
    }

    func testOnBatteryPrefersRemainingTime() {
        let d = display(true, true, percent: 50, minutes: 125)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "2:05", level: .mid))
    }

    func testOnBatteryFallsBackToPercent() {
        let d = display(true, true, percent: 87)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "87%", level: .high))
    }

    func testOnBatteryNothingKnown() {
        let d = display(true, true, percent: nil)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "バッテリー", level: .full))
    }

    func testOnACNotChargingShowsPercent() {
        let d = display(true, false, percent: 100)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "100%", level: .full))
    }

    func testDurationFormatting() {
        XCTAssertEqual(BatteryDisplay.duration(5), "0:05")
        XCTAssertEqual(BatteryDisplay.duration(45), "0:45")
        XCTAssertEqual(BatteryDisplay.duration(60), "1:00")
        XCTAssertEqual(BatteryDisplay.duration(125), "2:05")
    }

    func testPercentBuckets() {
        XCTAssertEqual(BatteryDisplay.bucket(nil), .full)  // 不明は満タン扱い
        XCTAssertEqual(BatteryDisplay.bucket(0), .empty)
        XCTAssertEqual(BatteryDisplay.bucket(12), .empty)
        XCTAssertEqual(BatteryDisplay.bucket(13), .low)
        XCTAssertEqual(BatteryDisplay.bucket(37), .low)
        XCTAssertEqual(BatteryDisplay.bucket(38), .mid)
        XCTAssertEqual(BatteryDisplay.bucket(62), .mid)
        XCTAssertEqual(BatteryDisplay.bucket(63), .high)
        XCTAssertEqual(BatteryDisplay.bucket(87), .high)
        XCTAssertEqual(BatteryDisplay.bucket(88), .full)
    }
}
