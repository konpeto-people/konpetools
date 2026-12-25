package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.core.api.TileStep
import app.konpeto.konpetools.core.api.Tiling
import app.konpeto.konpetools.core.api.UnitRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tiling の純ロジックテスト（矩形表の敷き詰め・照合許容・タイル判定・1:1 移管）。 */
class TilingTests {

    @Test
    fun test半分と四分の矩形は画面を隙間なく敷く() {
        assertEquals(1.0, Tile.LEFT_HALF.unit.w + Tile.RIGHT_HALF.unit.w, 0.000001)
        assertEquals(Tile.TOP_RIGHT.unit.x, Tile.TOP_LEFT.unit.x + Tile.TOP_LEFT.unit.w, 0.000001)
        assertEquals(Tile.BOTTOM_LEFT.unit.y, Tile.TOP_LEFT.unit.y + Tile.TOP_LEFT.unit.h, 0.000001)
        assertEquals(1.0, Tile.BOTTOM_RIGHT.unit.x + Tile.BOTTOM_RIGHT.unit.w, 0.000001)
        assertEquals(1.0, Tile.BOTTOM_RIGHT.unit.y + Tile.BOTTOM_RIGHT.unit.h, 0.000001)
        // 半分は上下余裕なし（全高）。
        assertEquals(1.0, Tile.LEFT_HALF.unit.h, 0.000001)
    }

    @Test
    fun test三分と三分の二の矩形は全高で画面を隙間なく敷く() {
        // 1/3 左・中央・右で幅 1 を隙間なく敷く（D-15）。
        assertEquals(
            1.0,
            Tile.LEFT_THIRD.unit.w + Tile.CENTER_THIRD.unit.w + Tile.RIGHT_THIRD.unit.w,
            0.000001,
        )
        assertEquals(Tile.CENTER_THIRD.unit.x, Tile.LEFT_THIRD.unit.x + Tile.LEFT_THIRD.unit.w, 0.000001)
        assertEquals(Tile.RIGHT_THIRD.unit.x, Tile.CENTER_THIRD.unit.x + Tile.CENTER_THIRD.unit.w, 0.000001)
        assertEquals(1.0, Tile.RIGHT_THIRD.unit.x + Tile.RIGHT_THIRD.unit.w, 0.000001)
        // 2/3 は 1/3 の位置から幅 2/3（左寄り・右寄り）。すべて全高。
        assertEquals(2.0 / 3.0, Tile.LEFT_TWO_THIRDS.unit.x + Tile.LEFT_TWO_THIRDS.unit.w, 0.000001)
        assertEquals(1.0, Tile.RIGHT_TWO_THIRDS.unit.x + Tile.RIGHT_TWO_THIRDS.unit.w, 0.000001)
        for (tile in listOf(Tile.LEFT_THIRD, Tile.CENTER_THIRD, Tile.RIGHT_THIRD, Tile.LEFT_TWO_THIRDS, Tile.RIGHT_TWO_THIRDS)) {
            assertEquals(1.0, tile.unit.h, 0.000001)
            assertTrue(Tiling.isTiled(tile.unit))
        }
    }

    @Test
    fun test許容内なら一致_外れたら不一致() {
        val nudged = UnitRect(x = 0.0, y = 0.0, w = 0.5 + Tiling.TOLERANCE / 2, h = 1.0)
        assertTrue(Tiling.matches(nudged, Tile.LEFT_HALF))
        val moved = UnitRect(x = 0.05, y = 0.0, w = 0.5, h = 1.0)
        assertFalse(Tiling.matches(moved, Tile.LEFT_HALF))
    }

    @Test
    fun testタイル位置の判定() {
        assertTrue(Tiling.isTiled(Tile.TOP_LEFT.unit))
        assertTrue(Tiling.isTiled(Tile.MAXIMIZED.unit))
        assertFalse(Tiling.isTiled(UnitRect(x = 0.1, y = 0.2, w = 0.4, h = 0.5)))
    }

    // MARK: - 半分タイルの画面間巡回（kb-window-tiling M8）

    @Test
    fun test巡回表はメイン右から始まりメイン左で締める() {
        assertEquals(
            listOf(
                TileStep(screenIndex = 0, tile = Tile.RIGHT_HALF), TileStep(screenIndex = 1, tile = Tile.LEFT_HALF),
                TileStep(screenIndex = 1, tile = Tile.RIGHT_HALF), TileStep(screenIndex = 0, tile = Tile.LEFT_HALF),
            ),
            Tiling.halfCycle(screenCount = 2),
        )
        // 3 画面: サブを screens 順に左→右の組で回る。
        assertEquals(
            listOf(0, 1, 1, 2, 2, 0),
            Tiling.halfCycle(screenCount = 3).map { it.screenIndex },
        )
        // 1 画面は退化して右左交互。
        assertEquals(
            listOf(TileStep(screenIndex = 0, tile = Tile.RIGHT_HALF), TileStep(screenIndex = 0, tile = Tile.LEFT_HALF)),
            Tiling.halfCycle(screenCount = 1),
        )
    }

    @Test
    fun test巡回の次歩目_前方は周回() {
        fun next(screen: Int, tile: Tile, dir: Int): TileStep? =
            Tiling.nextHalfCycleStep(screenIndex = screen, rect = tile.unit, screenCount = 2, direction = dir)
        // メイン右 →前方→ D1左 →前方→ D1右 →前方→ メイン左 →前方→ メイン右（周回）。
        assertEquals(TileStep(1, Tile.LEFT_HALF), next(0, Tile.RIGHT_HALF, 1))
        assertEquals(TileStep(1, Tile.RIGHT_HALF), next(1, Tile.LEFT_HALF, 1))
        assertEquals(TileStep(0, Tile.LEFT_HALF), next(1, Tile.RIGHT_HALF, 1))
        assertEquals(TileStep(0, Tile.RIGHT_HALF), next(0, Tile.LEFT_HALF, 1))
    }

    @Test
    fun test巡回の次歩目_後方は前方の逆() {
        fun next(screen: Int, tile: Tile): TileStep? =
            Tiling.nextHalfCycleStep(screenIndex = screen, rect = tile.unit, screenCount = 2, direction = -1)
        assertEquals(TileStep(0, Tile.LEFT_HALF), next(0, Tile.RIGHT_HALF))
        assertEquals(TileStep(1, Tile.RIGHT_HALF), next(0, Tile.LEFT_HALF))
        assertEquals(TileStep(1, Tile.LEFT_HALF), next(1, Tile.RIGHT_HALF))
        assertEquals(TileStep(0, Tile.RIGHT_HALF), next(1, Tile.LEFT_HALF))
    }

    @Test
    fun test巡回表の外は次歩目なし() {
        // 浮遊（中央付近）・4 分割・最大化は巡回外 → null（呼び出し側が現画面に適用）。
        assertNull(Tiling.nextHalfCycleStep(
            screenIndex = 0, rect = UnitRect(x = 0.2, y = 0.2, w = 0.5, h = 0.5),
            screenCount = 2, direction = 1,
        ))
        assertNull(Tiling.nextHalfCycleStep(
            screenIndex = 0, rect = Tile.BOTTOM_RIGHT.unit, screenCount = 2, direction = 1,
        ))
        assertNull(Tiling.nextHalfCycleStep(
            screenIndex = 0, rect = Tile.MAXIMIZED.unit, screenCount = 2, direction = 1,
        ))
    }

    @Test
    fun test巡回の照合は許容内の微ズレなら同じ歩目() {
        val nudged = UnitRect(x = 0.5 + Tiling.TOLERANCE / 2, y = 0.0, w = 0.5, h = 1.0)
        assertEquals(
            TileStep(0, Tile.LEFT_HALF),
            Tiling.nextHalfCycleStep(screenIndex = 1, rect = nudged, screenCount = 2, direction = 1),
        )
    }

    // MARK: - サイズ制約窓の anchored 歩目（M18・kb-window-tiling）

    @Test
    fun test巡回はanchored歩目をmatches外れの代替に使う() {
        // anchored なしは従来どおり巡回外（同画面フォールバック）のまま。
        assertNull(cycleStep(screen = 0, rect = clampedLanding, dir = 1))
        // anchored（シェルが position 基準で決めた歩目）があればそこから次歩目へ。
        assertEquals(
            TileStep(1, Tile.LEFT_HALF),
            cycleStep(screen = 0, rect = clampedLanding, dir = 1, anchored = TileStep(0, Tile.RIGHT_HALF)),
        )
        // 逆行（⌘←）も同じ歩目から回る。
        assertEquals(
            TileStep(0, Tile.LEFT_HALF),
            cycleStep(screen = 0, rect = clampedLanding, dir = -1, anchored = TileStep(0, Tile.RIGHT_HALF)),
        )
    }

    @Test
    fun test巡回のanchoredは同画面表内歩目のみ有効で実枠に劣後() {
        // 窓の実在画面と別画面の anchored は無視（跨ぎ後の誤一致防止）。
        assertNull(cycleStep(screen = 1, rect = clampedLanding, dir = 1, anchored = TileStep(0, Tile.RIGHT_HALF)))
        // 巡回表外の歩目（4 分割）の anchored は無視。
        assertNull(cycleStep(screen = 0, rect = clampedLanding, dir = 1, anchored = TileStep(0, Tile.TOP_LEFT)))
        // 実枠が歩目に一致するときは実枠が優先（anchored で現在位置を上書きしない）。
        assertEquals(
            TileStep(1, Tile.LEFT_HALF),
            cycleStep(screen = 0, rect = Tile.RIGHT_HALF.unit, dir = 1, anchored = TileStep(0, Tile.LEFT_HALF)),
        )
    }

    private companion object {
        /** サイズ制約窓（Settings 等）の clamp 着地を模した代表枠: x は半分位置だが幅が 0.5 に満たない。 */
        val clampedLanding = UnitRect(x = 0.5, y = 0.0, w = 0.33, h = 1.0)
    }
}

/** 巡回次歩目導出の呼び出し畳み（M18 の新テストで共通の `screenCount: 2` を肩代わり）。 */
private fun cycleStep(screen: Int, rect: UnitRect, dir: Int, anchored: TileStep? = null): TileStep? =
    Tiling.nextHalfCycleStep(screenIndex = screen, rect = rect, screenCount = 2, direction = dir, anchored = anchored)
