import XCTest
@testable import KonpeToolsCore

/// `BatteryDisplay.menuDisplay` の表示規則（M12）。テーブルで分岐を押さえる。
final class BatteryDisplayTests: XCTestCase {
    private func display(
        _ hasBattery: Bool, _ onBattery: Bool, _ charging: Bool = false,
        percent: Int? = 50, minutes: Int? = nil, toFull: Int? = nil
    ) -> BatteryDisplay.MenuDisplay? {
        BatteryDisplay.menuDisplay(
            hasBattery: hasBattery, isOnBattery: onBattery, isCharging: charging,
            percent: percent, remainingMinutes: minutes, minutesToFull: toFull
        )
    }

    func testNoBatteryIsHidden() {
        XCTAssertNil(display(false, false))
        XCTAssertNil(display(false, true, percent: 80, minutes: 120))
    }

    func testChargingWithFullEstimate() {
        let d = display(true, false, /* charging */ true, percent: 40, toFull: 80)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "1:20", percent: 40, isCharging: true))
    }

    func testChargingWithoutFullEstimate() {
        // 推定なしでも表示は消えない（⚡ アイコンが充電中を示す）。テキストは空。
        let d = display(true, false, true, percent: 40)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "", percent: 40, isCharging: true))
    }

    func testOnBatteryPrefersRemainingTime() {
        let d = display(true, true, percent: 50, minutes: 125)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "2:05", percent: 50))
    }

    func testOnBatteryTimeUnknownIsIconOnly() {
        let d = display(true, true, percent: 87)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "", percent: 87))
    }

    func testOnBatteryNothingKnown() {
        let d = display(true, true, percent: nil)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "バッテリー", percent: nil))
    }

    func testOnACNotChargingIsIconOnly() {
        let d = display(true, false, percent: 100)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "", percent: 100))
    }

    func testOnACPercentUnknown() {
        let d = display(true, false, percent: nil)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "AC", percent: nil))
    }

    func testDurationFormatting() {
        XCTAssertEqual(BatteryDisplay.duration(5), "0:05")
        XCTAssertEqual(BatteryDisplay.duration(45), "0:45")
        XCTAssertEqual(BatteryDisplay.duration(60), "1:00")
        XCTAssertEqual(BatteryDisplay.duration(125), "2:05")
    }
}
