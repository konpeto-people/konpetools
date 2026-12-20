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

    func testOnACBelowFullShowsBolt() {
        // M15: 接続直後は IsCharging がまだ立たない谷間。接続中かつ満タン未満なら ⚡ を出す
        // （Apple のメニューバーと同じ建て方）。
        let d = display(true, false, percent: 80)
        XCTAssertEqual(d, BatteryDisplay.MenuDisplay(text: "", percent: 80, isCharging: true))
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

    // MARK: - menuInfo（クリックメニュー・M13）

    func testMenuInfoHealthLine() {
        let m = BatteryDisplay.menuInfo(healthPercent: 94, isCharging: false,
                                        voltageMillivolts: nil, amperageMilliamps: nil)
        XCTAssertEqual(m.healthLine, "最大容量 94%")
        XCTAssertNil(m.chargePowerLine)
    }

    func testMenuInfoChargePowerFromVoltsTimesAmps() {
        // 11.5V × 2.35A ≒ 27.0W。電流は充電中の負値（2 の補数復帰後）でも絶対値で計算。
        let m = BatteryDisplay.menuInfo(healthPercent: 84, isCharging: true,
                                        voltageMillivolts: 11500, amperageMilliamps: -2350)
        XCTAssertEqual(m.chargePowerLine, "充電中 27.0 W")
    }

    func testMenuInfoChargePowerSuppressed() {
        // 非充電・実測不明・ゼロ電流・非常識値はワット行を出さない。
        XCTAssertNil(BatteryDisplay.menuInfo(healthPercent: nil, isCharging: true,
                                             voltageMillivolts: 11500, amperageMilliamps: -2350).healthLine)
        XCTAssertNil(BatteryDisplay.menuInfo(healthPercent: 90, isCharging: false,
                                             voltageMillivolts: 11500, amperageMilliamps: -2350).chargePowerLine)
        XCTAssertNil(BatteryDisplay.menuInfo(healthPercent: 90, isCharging: true,
                                             voltageMillivolts: nil, amperageMilliamps: nil).chargePowerLine)
        XCTAssertNil(BatteryDisplay.menuInfo(healthPercent: 90, isCharging: true,
                                             voltageMillivolts: 11500, amperageMilliamps: 0).chargePowerLine)
        XCTAssertNil(BatteryDisplay.menuInfo(healthPercent: 90, isCharging: true,
                                             voltageMillivolts: 11500, amperageMilliamps: 30_000_000).chargePowerLine)
    }
}
