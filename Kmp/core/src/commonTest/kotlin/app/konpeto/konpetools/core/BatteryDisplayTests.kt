package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.BatteryDisplay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `BatteryDisplay.menuDisplay` の表示規則（`BatteryDisplayTests.swift` の 1:1 移管）。 */
class BatteryDisplayTests {

    private fun display(
        hasBattery: Boolean, onBattery: Boolean, charging: Boolean = false,
        percent: Int? = 50, minutes: Int? = null, toFull: Int? = null,
    ): BatteryDisplay.MenuDisplay? =
        BatteryDisplay.menuDisplay(
            hasBattery = hasBattery, isOnBattery = onBattery, isCharging = charging,
            percent = percent, remainingMinutes = minutes, minutesToFull = toFull,
        )

    @Test
    fun testNoBatteryIsHidden() {
        assertNull(display(false, false))
        assertNull(display(false, true, percent = 80, minutes = 120))
    }

    @Test
    fun testChargingWithFullEstimate() {
        val d = display(true, false, charging = true, percent = 40, toFull = 80)
        assertEquals(BatteryDisplay.MenuDisplay(text = "1:20", percent = 40, isCharging = true), d)
    }

    @Test
    fun testChargingWithoutFullEstimate() {
        // 推定なしでも表示は消えない（⚡ アイコンが充電中を示す）。テキストは空。
        val d = display(true, false, charging = true, percent = 40)
        assertEquals(BatteryDisplay.MenuDisplay(text = "", percent = 40, isCharging = true), d)
    }

    @Test
    fun testOnBatteryPrefersRemainingTime() {
        val d = display(true, true, percent = 50, minutes = 125)
        assertEquals(BatteryDisplay.MenuDisplay(text = "2:05", percent = 50), d)
    }

    @Test
    fun testOnBatteryTimeUnknownIsIconOnly() {
        val d = display(true, true, percent = 87)
        assertEquals(BatteryDisplay.MenuDisplay(text = "", percent = 87), d)
    }

    @Test
    fun testOnBatteryNothingKnown() {
        val d = display(true, true, percent = null)
        assertEquals(BatteryDisplay.MenuDisplay(text = "バッテリー", percent = null), d)
    }

    @Test
    fun testOnACNotChargingIsIconOnly() {
        val d = display(true, false, percent = 100)
        assertEquals(BatteryDisplay.MenuDisplay(text = "", percent = 100), d)
    }

    @Test
    fun testOnACBelowFullShowsBolt() {
        // M15: 接続直後は IsCharging がまだ立たない谷間。接続中かつ満タン未満なら ⚡ を出す
        // （Apple のメニューバーと同じ建て方）。
        val d = display(true, false, percent = 80)
        assertEquals(BatteryDisplay.MenuDisplay(text = "", percent = 80, isCharging = true), d)
    }

    @Test
    fun testOnACPercentUnknown() {
        val d = display(true, false, percent = null)
        assertEquals(BatteryDisplay.MenuDisplay(text = "AC", percent = null), d)
    }

    @Test
    fun testDurationFormatting() {
        assertEquals("0:05", BatteryDisplay.duration(5))
        assertEquals("0:45", BatteryDisplay.duration(45))
        assertEquals("1:00", BatteryDisplay.duration(60))
        assertEquals("2:05", BatteryDisplay.duration(125))
    }

    // MARK: - menuInfo（クリックメニュー・M13）

    @Test
    fun testMenuInfoHealthLine() {
        val m = BatteryDisplay.menuInfo(healthPercent = 94, isCharging = false,
            voltageMillivolts = null, amperageMilliamps = null)
        assertEquals("最大容量 94%", m.healthLine)
        assertNull(m.chargePowerLine)
    }

    @Test
    fun testMenuInfoChargePowerFromVoltsTimesAmps() {
        // 11.5V × 2.35A ≒ 27.0W。電流は充電中の負値（2 の補数復帰後）でも絶対値で計算。
        val m = BatteryDisplay.menuInfo(healthPercent = 84, isCharging = true,
            voltageMillivolts = 11500, amperageMilliamps = -2350)
        assertEquals("充電中 27.0 W", m.chargePowerLine)
    }

    @Test
    fun testMenuInfoChargePowerSuppressed() {
        // 非充電・実測不明・ゼロ電流・非常識値はワット行を出さない。
        assertNull(BatteryDisplay.menuInfo(healthPercent = null, isCharging = true,
            voltageMillivolts = 11500, amperageMilliamps = -2350).healthLine)
        assertNull(BatteryDisplay.menuInfo(healthPercent = 90, isCharging = false,
            voltageMillivolts = 11500, amperageMilliamps = -2350).chargePowerLine)
        assertNull(BatteryDisplay.menuInfo(healthPercent = 90, isCharging = true,
            voltageMillivolts = null, amperageMilliamps = null).chargePowerLine)
        assertNull(BatteryDisplay.menuInfo(healthPercent = 90, isCharging = true,
            voltageMillivolts = 11500, amperageMilliamps = 0).chargePowerLine)
        assertNull(BatteryDisplay.menuInfo(healthPercent = 90, isCharging = true,
            voltageMillivolts = 11500, amperageMilliamps = 30_000_000).chargePowerLine)
    }
}
