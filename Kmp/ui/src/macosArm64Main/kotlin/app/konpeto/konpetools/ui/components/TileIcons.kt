@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.core.api.UnitRect
import kotlinx.cinterop.useContents
import platform.AppKit.NSBezierPath
import platform.AppKit.NSColor
import platform.AppKit.NSImage
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * タイルメニュー項目の間取りミニ図（Swift `AppDelegate.tileIcon/tileGrid/tileDiagram/
 * drawTileDiagram` の移植・246-353 行）。
 *
 * 画面枠を家族単位のセルに仕切り、対象領域=濃塗り・残り=薄色で描く 22×15 の template 画像。
 * template にしておくとメニューハイライト（青背景）で自動反転する（Swift と同じ意図）。
 *
 * 描画は **lazy な drawingHandler 版**（Swift の現行形と同じ。表示時に必要スケールで
 * 再ラスタライズされるため、生成自体はヘッドレス環境でも描画コンテキストを要しない）。
 * 格子割り = タイルの属する家族（半分=2 列・4 隅=2×2・最大化=1×1・1/3 と 2/3=3 列）。
 * 塗るセルは core [Tile.unit]（規格化矩形・y=上起点）から決める — unit の表は core が
 * 単一データ源（散在リテラル禁止）。2/3 系は 3 列中 2 セル塗りに見える。
 */
object TileIcons {

    /** ミニ図のキャンバスサイズ（Swift tileDiagram と同一）。 */
    const val WIDTH: Double = 22.0
    const val HEIGHT: Double = 15.0

    /** タイル種別からミニ図 template 画像を作る（メニュー項目・設定窓の行アイコン共用）。 */
    fun tileIcon(tile: Tile): NSImage {
        val (cols, rows) = tileGrid(tile)
        return tileDiagram(tile.unit, cols, rows)
    }

    /// アイコンの格子割り = タイルの属する家族（Swift `tileGrid` と 1:1）。
    /// どのセルが塗られるかは [Tile.unit] の矩形から決まる。
    fun tileGrid(tile: Tile): Pair<Int, Int> = when (tile) {
        Tile.LEFT_HALF, Tile.RIGHT_HALF -> 2 to 1
        Tile.TOP_LEFT, Tile.TOP_RIGHT, Tile.BOTTOM_LEFT, Tile.BOTTOM_RIGHT -> 2 to 2
        Tile.MAXIMIZED -> 1 to 1
        Tile.LEFT_THIRD, Tile.CENTER_THIRD, Tile.RIGHT_THIRD,
        Tile.LEFT_TWO_THIRDS, Tile.RIGHT_TWO_THIRDS -> 3 to 1
    }

    /// 22×15 の枠に cols×rows の仕切りセルを描く lazy 画像。`UnitRect` は y=上起点、
    /// 描画コンテキストは左下原点なので [drawTileDiagram] 側でセル行を反転して置く。
    ///
    /// 生成口は `+imageWithSize:flipped:drawingHandler:`（K/N 名 `NSImage.imageWithSize`）。
    /// `-initWithSize:flipped:drawingHandler:` は本 klib で constructor 未導出（実測・§17）で、
    /// ファクトリ側が導出されていた。生成は lazy（表示時に描画＝ヘッドレス生成も安全）。
    fun tileDiagram(unit: UnitRect, cols: Int, rows: Int): NSImage {
        val image = NSImage.imageWithSize(
            size = CGSizeMake(WIDTH, HEIGHT),
            flipped = false,
            drawingHandler = { _ ->
                drawTileDiagram(unit, cols, rows)
                true
            },
        ) ?: NSImage(size = CGSizeMake(WIDTH, HEIGHT)) // 万一の nil は無地枠で救う（常駐は落ちない）
        image.template = true // メニューハイライトで自動反転（Swift isTemplate と同じ）
        return image
    }

    /**
     * 現グラフィックコンテキスト（左下原点）への描画本体（Swift `drawTileDiagram` の数値 1:1）。
     * 枠=alpha0.8 太さ1.3 の角丸ストローク、セル=field（枠から inset 2.2・gap 1.3）を
     * cols×rows に割り、活性セル alpha0.95 / 非活性 alpha0.28（薄すぎるとメニューで
     * invisible になるため下限を確保 — Swift コメントの実測値）。
     */
    private fun drawTileDiagram(unit: UnitRect, cols: Int, rows: Int) {
        val outer = CGRectMake(1.0, 1.0, 20.0, 13.0)
        val border = NSBezierPath.bezierPathWithRoundedRect(outer, 2.0, 2.0)
        border.lineWidth = 1.3
        NSColor.blackColor().colorWithAlphaComponent(0.8).setStroke()
        border.stroke()
        // field = 枠から内側へ 2.2 縮めた描画領域。gap 1.3 でセルに割る。
        val fx = outer.useContents { origin.x } + 2.2
        val fy = outer.useContents { origin.y } + 2.2
        val fw = outer.useContents { size.width } - 2.2 * 2
        val fh = outer.useContents { size.height } - 2.2 * 2
        val gap = 1.3
        val cw = (fw - gap * (cols - 1)) / cols
        val ch = (fh - gap * (rows - 1)) / rows
        // unit が覆うセル範囲（端数浮動小数は丸めてセル番号へ。Swift と同じ段階分解）。
        val c0 = floor(unit.x * cols).toInt()
        val c1 = max(c0 + 1, ((unit.x + unit.w) * cols).roundToInt())
        val r0 = floor(unit.y * rows).toInt()
        val r1 = max(r0 + 1, ((unit.y + unit.h) * rows).roundToInt())
        for (col in 0 until cols) {
            for (row in 0 until rows) {
                val cell = CGRectMake(
                    fx + col * (cw + gap),
                    fy + fh - row * (ch + gap) - ch, // row 0 = 上段（左下原点で反転）
                    cw,
                    ch,
                )
                val active = col >= c0 && col < c1 && row >= r0 && row < r1
                NSColor.blackColor().colorWithAlphaComponent(if (active) 0.95 else 0.28).setFill()
                NSBezierPath.bezierPathWithRoundedRect(cell, 1.0, 1.0).fill()
            }
        }
    }
}
