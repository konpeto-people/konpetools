package app.konpeto.konpetools.core.api

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * P0 足場のスモークテスト。契約スタブの「実装済み部分」（データ型・定数・タイル表）が
 * 動ことと、**kotlin.test が macosArm64 で実行できること**（A の 123 本移管の配管確認）を証明する。
 * A はこのファイルを 1:1 移管テストへ置き換える際に削除してよい。
 */
class ContractSmokeTest {

    @Test
    fun historyItemEquality() {
        val a = HistoryItem(text = "hello", dateMillis = 100L)
        val b = HistoryItem(text = "hello", dateMillis = 100L)
        assertEquals(a, b)
    }

    @Test
    fun tileUnitsAreNormalized() {
        assertEquals(0.5, Tile.LEFT_HALF.unit.w)
        assertEquals(1.0, Tile.MAXIMIZED.unit.h)
        assertTrue(Tile.LEFT_HALF.isHalf)
        assertTrue(!Tile.MAXIMIZED.isHalf)
    }

    @Test
    fun defaultsMatchSwift() {
        // Swift 側既定値との一致（散在リテラル禁止・AGENTS.md の集約置き）
        assertEquals(200, AppSettings.DEFAULT_MAX_HISTORY_COUNT)
        assertEquals(0.5, AppSettings.DEFAULT_POLL_INTERVAL)
        assertEquals(8787, PresentationDefaults.PORT)
        assertEquals(1..2000, AppSettings.MAX_HISTORY_COUNT_RANGE)
        assertEquals(60_000L, PresentationDefaults.AUTOSAVE_EVERY_MS)
        assertEquals("KonpeTools-0.7.0-Release.zip", SelfUpdate.assetName("0.7.0"))
    }

    @Test
    fun themeRoundTrip() {
        assertEquals(PresentationTheme.LIGHT, PresentationTheme.fromRaw("light"))
        assertNull(PresentationTheme.fromRaw("auto"))
    }
}
