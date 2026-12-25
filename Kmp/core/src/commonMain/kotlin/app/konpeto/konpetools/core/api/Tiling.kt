package app.konpeto.konpetools.core.api

import kotlin.math.abs
import kotlin.math.max

/**
 * 画面「使用領域」（visibleFrame）に規格化した矩形（Swift `UnitRect` の契約写し）。
 * 各辺 0...1、**y 起点は上**（画面座標系）。Cocoa 座標（左下原点）への変換はシェル責任（D-7）。
 */
data class UnitRect(val x: Double, val y: Double, val w: Double, val h: Double)

/**
 * 標準タイル配置（ユーザー指定 2026-12-19・D-13 / D-15）。
 * 左右半分（全高）と 4 隅 1/4 と最大化、縦 1/3・2/3（全高。既定キーなし・メニューから）。
 */
enum class Tile {
    LEFT_HALF, RIGHT_HALF,
    TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
    /** 使用領域いっぱい。⌘↑（id `tile-max`）はこれの冪等適用（復元経路は M19 で廃止）。 */
    MAXIMIZED,
    LEFT_THIRD, CENTER_THIRD, RIGHT_THIRD,
    LEFT_TWO_THIRDS, RIGHT_TWO_THIRDS,
    ;

    /** 半分タイルか。画面間巡回の対象はこれのみ（シェル側の巡回入口と同じゲートを使う）。 */
    val isHalf: Boolean get() = this == LEFT_HALF || this == RIGHT_HALF

    /** 規格化矩形（y=上起点）。 */
    val unit: UnitRect
        get() = when (this) {
            LEFT_HALF -> UnitRect(0.0, 0.0, 0.5, 1.0)
            RIGHT_HALF -> UnitRect(0.5, 0.0, 0.5, 1.0)
            TOP_LEFT -> UnitRect(0.0, 0.0, 0.5, 0.5)
            TOP_RIGHT -> UnitRect(0.5, 0.0, 0.5, 0.5)
            BOTTOM_LEFT -> UnitRect(0.0, 0.5, 0.5, 0.5)
            BOTTOM_RIGHT -> UnitRect(0.5, 0.5, 0.5, 0.5)
            MAXIMIZED -> UnitRect(0.0, 0.0, 1.0, 1.0)
            LEFT_THIRD -> UnitRect(0.0, 0.0, 1.0 / 3.0, 1.0)
            CENTER_THIRD -> UnitRect(1.0 / 3.0, 0.0, 1.0 / 3.0, 1.0)
            RIGHT_THIRD -> UnitRect(2.0 / 3.0, 0.0, 1.0 / 3.0, 1.0)
            LEFT_TWO_THIRDS -> UnitRect(0.0, 0.0, 2.0 / 3.0, 1.0)
            RIGHT_TWO_THIRDS -> UnitRect(1.0 / 3.0, 0.0, 2.0 / 3.0, 1.0)
        }
}

/** 半分タイル巡回の 1 歩目：目的地の画面 index（`NSScreen.screens` 順）と半分タイル。 */
data class TileStep(val screenIndex: Int, val tile: Tile)

/**
 * タイルの純ロジック（矩形表・照合。Swift `Tiling` の契約写し）。
 * AX や NSScreen には触れない — 適用はシェル。
 */
object Tiling {
    /** 照合の許容（画面幅・高さに対する比）。AX 適用の subpixel ズレや枠線・影の補正を許す。 */
    const val TOLERANCE: Double = 0.02

    /** ウィンドウ（規格化枠）が tile と許容内で一致するか。 */
    fun matches(window: UnitRect, tile: Tile, tolerance: Double = TOLERANCE): Boolean {
        val u = tile.unit
        return abs(window.x - u.x) <= tolerance &&
            abs(window.y - u.y) <= tolerance &&
            abs(window.w - u.w) <= tolerance &&
            abs(window.h - u.h) <= tolerance
    }

    /** どのタイル位置にもいるか（最大化含む）。「浮元に戻る余地があるか」の判定に使う。 */
    fun isTiled(window: UnitRect): Boolean {
        return Tile.entries.any { matches(window, it) }
    }

    /** 半分タイルの巡回表: `[メイン右] + サブ画面の(左,右)組を screens 順 + [メイン左]`。 */
    fun halfCycle(screenCount: Int): List<TileStep> {
        val steps = mutableListOf(TileStep(screenIndex = 0, tile = Tile.RIGHT_HALF))
        for (s in 1..<max(screenCount, 1)) {
            steps.add(TileStep(screenIndex = s, tile = Tile.LEFT_HALF))
            steps.add(TileStep(screenIndex = s, tile = Tile.RIGHT_HALF))
        }
        steps.add(TileStep(screenIndex = 0, tile = Tile.LEFT_HALF))
        return steps
    }

    /**
     * 現在位置から半分巡回の次歩目を返す。`direction` は ⌘→ = +1 / ⌘← = -1 で周回。
     * 巡回表のどの歩目にも当たらないなら null（呼び出し側は同画面の該当半分へフォールバック）。
     * `anchored` はシェルが「直前に自分が適用した半分タイルの位置に留まっている」と判定した歩目（M18）。
     */
    fun nextHalfCycleStep(
        screenIndex: Int, rect: UnitRect, screenCount: Int, direction: Int,
        anchored: TileStep? = null,
    ): TileStep? {
        val steps = halfCycle(screenCount = screenCount)
        var current = steps.indexOfFirst {
            it.screenIndex == screenIndex && matches(rect, it.tile)
        }
        if (current == -1 && anchored != null && anchored.screenIndex == screenIndex) {
            current = steps.indexOf(anchored)
        }
        if (current == -1) return null
        // Kotlin の % は負値で負を返すため、周回索引は明示的に正へ寄せる（Swift の (x + n) % n と同じ意図）
        val index = ((current + direction) % steps.size + steps.size) % steps.size
        return steps[index]
    }
}
