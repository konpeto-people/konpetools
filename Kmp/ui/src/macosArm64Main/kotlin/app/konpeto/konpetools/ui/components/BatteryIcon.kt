@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import kotlinx.cinterop.cValue
import kotlinx.cinterop.useContents
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSString

/// 電池マーク内にパーセントの数字を焼いたバッテリーアイコン
/// （Swift `BatteryCenter.icon/drawBolt` の移植・349-417 行・ユーザー要望 2026-12-20）。
///
/// 数字入りバッテリーは SF Symbols に無いので**自作 template 画像**（tileDiagram と
/// 同じ lazy drawingHandler 方式。メニューバーの明暗に自動追従）。見た目の最終形は
/// Swift と同じ「枠=細めの薄い線・残量バー=薄塗り・数字は素描き」— バー濃色化+ハロー版は
/// 実機で「数字が見づらい」との最終指摘で薄塗り版へ戻した経緯の数値をそのまま移植する。
///
/// - percent 不明は枠だけ描く
/// - 充電中はキャンバス左に ⚡（SF `bolt.fill`）。⚡ 区画ぶんの幅（10pt）は充電中のときだけ広げる
/// - 装配（ステータスアイテムへの反映・percent 供給）は shell/system（B）の領域。
///   ここは **純関数**（入力は percent と充電フラグだけ）
object BatteryIcon {

    /** ⚡ 区画の幅。充電中のときだけキャンバスをこれだけ広げる（Swift boltZone と同一）。 */
    const val BOLT_ZONE: Double = 10.0

    /** パーセント不明・非充電の最小キャンバス幅（Swift `width: 34 + boltZone` の下地）。 */
    const val BASE_WIDTH: Double = 34.0

    /** キャンバス高さ（Swift と同一）。 */
    const val HEIGHT: Double = 20.0

    /** 電池アイコンを作る（充電中は横幅 +[BOLT_ZONE]）。返り値は template 画像。
     *  生成は lazy drawingHandler（[TileIcons.tileDiagram] と同じ口・生成時に描画コンテキスト不要）。 */
    fun icon(percent: Int?, isCharging: Boolean): NSImage {
        val boltZone = if (isCharging) BOLT_ZONE else 0.0
        val image = NSImage.imageWithSize(
            size = CGSizeMake(BASE_WIDTH + boltZone, HEIGHT),
            flipped = false,
            drawingHandler = { _ ->
                draw(percent, isCharging, boltZone)
                true
            },
        ) ?: NSImage(size = CGSizeMake(BASE_WIDTH + boltZone, HEIGHT))
        image.template = true // メニューバーの明暗に自動追従（Swift isTemplate と同じ）
        return image
    }

    /**
     * 現グラフィックコンテキストへの描画本体（Swift の closure 内処理と 1:1・数値は
     * 実機チューニング済みのまま）。塗る順序に意味がある: バーを先に塗り、後から枠線を
     * なぞって境目を一体化する（バーと枠の間に余白を出さない）。
     */
    private fun draw(percent: Int?, isCharging: Boolean, boltZone: Double) {
        if (isCharging) drawBolt(CGRectMake(1.0, 3.5, 8.0, 13.0))
        val body = CGRectMake(1.5 + boltZone, 2.5, 26.0, 15.0)
        val lineWidth = 1.4
        val ink = NSColor.blackColor().colorWithAlphaComponent(0.6)
        val bodyX = body.useContents { origin.x }
        val bodyY = body.useContents { origin.y }
        val bodyW = body.useContents { size.width }
        val bodyH = body.useContents { size.height }

        // +極（右出っ張り）
        ink.setFill()
        NSBezierPath.bezierPathWithRoundedRect(
            CGRectMake(bodyX + bodyW + 1.0, bodyY + bodyH / 2 - 2.5, 2.4, 5.0),
            1.2, 1.2,
        ).fill()

        if (percent != null) {
            // 薄塗りバー alpha 0.45（実機チューニング 2026-12-20）。枠線ストロークの
            // 半分（lineWidth/2）内側へ入れ、幅=残量比率で塗る。
            val innerX = bodyX + lineWidth / 2
            val innerY = bodyY + lineWidth / 2
            val innerW = bodyW - lineWidth
            val innerH = bodyH - lineWidth
            val ratio = percent.coerceIn(0, 100) / 100.0
            if (ratio > 0.0) {
                NSColor.blackColor().colorWithAlphaComponent(0.45).setFill()
                NSBezierPath.bezierPathWithRoundedRect(
                    CGRectMake(innerX, innerY, innerW * ratio, innerH),
                    2.6, 2.6,
                ).fill()
            }
        }

        // 枠線（塗りの上から最後になぞるのでバーとの境目が見えない）。
        val outline = NSBezierPath.bezierPathWithRoundedRect(body, 4.0, 4.0)
        outline.lineWidth = lineWidth
        ink.setStroke()
        outline.stroke()

        if (percent == null) return
        // パーセント数字（素描き・ハローなし）。「100」だけ 1 段小さいフォント。
        // （Swift は systemFont(ofSize:weight:.bold)。K/N klib は ofSize:weight: 系が
        // 導出形の制約あるため boldSystemFontOfSize で同等の外観を狙う — 微差は実機確認）
        val text = percent.toString() as NSString
        val font = NSFont.boldSystemFontOfSize(if (percent.toString().length >= 3) 10.0 else 11.0)
        val attrs = mapOf<Any?, Any?>(
            NSFontAttributeName to font,
            NSForegroundColorAttributeName to NSColor.blackColor(),
        )
        val textSize = text.sizeWithAttributes(attrs)
        val tw = textSize.useContents { width }
        val th = textSize.useContents { height }
        // 中央寄せ + 0.6 の optical な上げ（Swift と同じ）。Swift の draw(at:) は CGPoint を
        // 取るが、K/N の drawAtPoint は CValue<CGPoint>。計算済 Doubles から作る。
        val px = bodyX + bodyW / 2 - tw / 2
        val py = bodyY + bodyH / 2 - th / 2 + 0.6
        text.drawAtPoint(platform.CoreGraphics.CGPointMake(px, py), withAttributes = attrs)
    }

    /**
     * ⚡ の充電中バッジ（SF `bolt.fill`・Swift drawBolt と同じ）。template マスクを
     * 通常コンテキストへ描画すると黒インクになる（電池マークと同じ色・alpha 0.85 に寄せる）。
     * シンボル解決失敗時は描画なし（⚡ 抜きで表示は継続 — Swift の guard 相当）。
     */
    private fun drawBolt(rect: kotlinx.cinterop.CValue<platform.CoreGraphics.CGRect>) {
        val symbol = NSImage.imageWithSystemSymbolName("bolt.fill", accessibilityDescription = "充電中")
            ?: return
        val configuration = NSImageSymbolConfiguration.configurationWithPointSize(12.0, weight = 0.4)
        val bolt = symbol.imageWithSymbolConfiguration(configuration) ?: symbol
        bolt.template = true
        // Swift の draw(in:from:operation:.sourceOver,fraction:0.85) と同一形。
        // 列挙子の K/N 導出形は `NSCompositingOperation.NSCompositingOperationSourceOver`
        // （コンパニオンメンバ形・P2-V 実測。トップレベル定数名では未導出）。
        bolt.drawInRect(
            rect,
            fromRect = cValue(),
            operation = NSCompositingOperation.NSCompositingOperationSourceOver,
            fraction = 0.85,
        )
    }
}
