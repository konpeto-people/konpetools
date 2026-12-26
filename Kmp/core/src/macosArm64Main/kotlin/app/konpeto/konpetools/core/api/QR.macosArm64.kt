package app.konpeto.konpetools.core.api

// QR 行列の actual（CIQRCodeGenerator・ECC=M。Swift `Sources/PresentationQR.swift` の手順 1:1）。
// D-7 境界: platform.CoreImage / CoreGraphics を触るのはこのソースセットだけ（HttpServerEngine と同じ「OS プリミティブの穴」）。
// 実測の癖（kb-presentation §7）: extent はモジュール数+2（内蔵 quiet zone 1px を上下左右から剥がす）、
// CGBitmapContext は左下原点なので y を反転して行優先にする。
// cinterop の癖: `filterWithName` / `createCGImage` は CoreImage のカテゴリ由来で、K/N では
// **package レベルの top-level extension** として出る（`import platform.CoreImage.filterWithName` 等が要る・実測）。
// KVC の `setValue:forKey:` は platform klib に生えていないので、入力は
// `filterWithName:withInputParameters:`（inputMessage / inputCorrectionLevel）で一度に渡す（Swift と同じ CIQRCodeGenerator）。

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.cValue
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceGray
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGRect
import platform.CoreImage.CIContext
import platform.CoreImage.CIFilter
import platform.CoreImage.createCGImage
import platform.CoreImage.filterWithName
import platform.Foundation.NSData
import platform.Foundation.create

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal actual fun presentationQRMatrix(text: String): List<List<Boolean>>? {
    if (text.isEmpty()) return null
    val bytes = text.encodeToByteArray()
    val message = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert<ULong>()) }
    val inputs = mapOf<Any?, Any?>("inputMessage" to message, "inputCorrectionLevel" to "M")
    val filter = CIFilter.filterWithName("CIQRCodeGenerator", withInputParameters = inputs) ?: return null
    val output = filter.outputImage ?: return null
    val context = CIContext.context()
    val cg = context.createCGImage(output, fromRect = output.extent) ?: return null
    val w = CGImageGetWidth(cg).toInt()
    val h = CGImageGetHeight(cg).toInt()
    if (w < 21 || h != w) return null

    val buffer = ByteArray(w * h)
    val drawn = buffer.usePinned { pin ->
        val bitmap = CGBitmapContextCreate(
            data = pin.addressOf(0),
            width = w.convert<ULong>(),
            height = h.convert<ULong>(),
            bitsPerComponent = 8u.convert<ULong>(),
            bytesPerRow = w.convert<ULong>(),
            space = CGColorSpaceCreateDeviceGray(),
            bitmapInfo = 0u, // CGImageAlphaInfo.none（グレースケール・アルファ無し）
        )
        if (bitmap == null) {
            false
        } else {
            // CGRectMake は C マクロなので cinterop に無い — 構造体フィールドを直接埋める
            val rect = cValue<CGRect> {
                origin.x = 0.0
                origin.y = 0.0
                size.width = w.toDouble()
                size.height = h.toDouble()
            }
            CGContextDrawImage(bitmap, rect, cg)
            true
        }
    }
    if (!drawn) return null
    // 内蔵 quiet zone（上下左右 1px）を剥がす。空行/空列がそのまま残っている前提（Swift 実測 §7）
    if (w < 23) return null
    val n = w - 2
    return List(n) { row ->
        val y = h - 2 - row // 反転 + 上 1px ストリップ（行 0 = 一番上）
        List(n) { col -> buffer[y * w + (col + 1)].toInt() and 0xff < 128 }
    }
}
