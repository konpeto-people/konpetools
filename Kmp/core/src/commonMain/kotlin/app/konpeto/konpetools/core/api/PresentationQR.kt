package app.konpeto.konpetools.core.api

// QR を SVG で生成する（フロントに QR ライブラリを入れない — band 制限・P23 §4.3）。
// 行列は **CIQRCodeGenerator（ECC=M）から取る**（Swift `Sources/PresentationQR.swift` と同じ生成器）。
// CoreImage は OS 機能なので core 境界（D-7）に従い、common 側は expect 宣言だけ、
// actual（macosArm64Main の QR.macosArm64.kt）が platform.CoreImage を叩く。
// Swift 実測の癖（kb-presentation §7）: extent はモジュール数+2（内蔵 quiet zone 1px を剥がす）、
// CGContext は左下原点なので行優先にするため y を反転。SVG 描き出しは npm qrcode の margin:2 揃え。
// **byte 一致の契約はしない**（中身は Vision 復号検査 check-qr-decode.swift が正）。

/**
 * QR 暗色モジュールの行列（行優先・上から・quiet zone を剥がした QR 本体だけ）。
 * 生成失敗（CoreImage が使えない・入力が空）は null（呼び出し側は 501 を返す）。
 */
internal expect fun presentationQRMatrix(text: String): List<List<Boolean>>?

/** 行列 → SVG の描き出し（Swift `PresentationQR.svg(matrix:)` の 1:1。common で完結する純関数）。 */
object PresentationQRSvg {
    /** 行内の連続暗色を 1 つの長方形にまとめる（npm qrcode の combine と同じ狙い）。 */
    fun svg(matrix: List<List<Boolean>>, margin: Int = 2): String {
        val n = matrix.size
        val size = n + margin * 2
        val path = StringBuilder()
        for ((row, line) in matrix.withIndex()) {
            var col = 0
            while (col < n) {
                if (line[col]) {
                    val start = col
                    while (col < n && line[col]) col++
                    val y = row + margin
                    path.append("M").append(start + margin).append(' ').append(y)
                        .append("h").append(col - start).append("v1H").append(start + margin).append('z')
                } else {
                    col++
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $size $size\" shape-rendering=\"crispEdges\">" +
            "<rect width=\"$size\" height=\"$size\" fill=\"#ffffff\"/>" +
            "<path fill=\"#000000\" d=\"$path\"/></svg>"
    }
}

/** テキスト → SVG。行列生成の失敗は null（501 応答へ）。 */
fun presentationQRSvg(text: String): String? =
    presentationQRMatrix(text)?.let { PresentationQRSvg.svg(it) }
