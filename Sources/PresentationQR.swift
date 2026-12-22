import Foundation
import CoreImage
import CoreImage.CIFilterBuiltins

/// QR を SVG で生成する（フロントに QR ライブラリを入れない — band 制限、P23 §4.3）。
/// 行列は `CIQRCodeGenerator`（ECC=M）から取る。実測済みの癖（`kb-presentation.md` §7）:
/// - extent は **モジュール数 + 2**（1 モジュールの quiet zone を内蔵して出す）→ 抽出時に剥がす
/// - CGContext は左下原点 → 行優先の行列にするには y を反転する
/// 描き出しの見た目は npm qrcode の `margin:2` と揃える（自分の margin 2 を外側に描く）。
/// **byte 一致の契約はしない**（生成器が違うため）。中身の契約は Vision 復号検査
/// `scripts/lt-check/check-qr-decode.swift` で確かめる（参加者 URL がそのまま読めること）
enum PresentationQR {
    /// 暗色モジュールの行列（行優先・上から）。quiet zone 内蔵分を剥がした「QR 本体」だけ
    static func matrix(text: String) -> [[Bool]]? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        let context = CIContext()
        guard let cg = context.createCGImage(output, from: output.extent) else { return nil }
        let w = cg.width, h = cg.height
        guard w >= 21, h == w else { return nil }
        var buffer = [UInt8](repeating: 0, count: w * h)
        guard let bitmap = CGContext(data: &buffer, width: w, height: h, bitsPerComponent: 8,
                                     bytesPerRow: w, space: CGColorSpaceCreateDeviceGray(),
                                     bitmapInfo: CGImageAlphaInfo.none.rawValue) else { return nil }
        bitmap.draw(cg, in: CGRect(x: 0, y: 0, width: w, height: h))
        // 内蔵 quiet zone（上下左右 1px）を剥がす。空行/空列がそのまま残っている前提（実測 §7）
        guard w >= 23 else { return nil }
        let n = w - 2
        var result: [[Bool]] = []
        result.reserveCapacity(n)
        for row in 0..<n {
            let y = h - 2 - row // 反転 + 上 1px ストリップ（行 0 = 一番上）
            var line: [Bool] = []
            line.reserveCapacity(n)
            for col in 0..<n {
                line.append(buffer[y * w + (col + 1)] < 128)
            }
            result.append(line)
        }
        return result
    }

    /// 行列 → SVG 文字列。行内の連続暗色を 1 つの長方形にまとめる（npm qrcode の combine と同じ狙い）
    static func svg(matrix: [[Bool]], margin: Int = 2) -> String {
        let n = matrix.count
        let size = n + margin * 2
        var path = ""
        for (row, line) in matrix.enumerated() {
            var col = 0
            while col < n {
                if line[col] {
                    let start = col
                    while col < n, line[col] { col += 1 }
                    let y = row + margin
                    path += "M\(start + margin) \(y)h\(col - start)v1H\(start + margin)z"
                } else {
                    col += 1
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 \(size) \(size)\" shape-rendering=\"crispEdges\">"
            + "<rect width=\"\(size)\" height=\"\(size)\" fill=\"#ffffff\"/>"
            + "<path fill=\"#000000\" d=\"\(path)\"/></svg>"
    }

    static func svg(text: String) -> String? {
        guard let matrix = matrix(text: text) else { return nil }
        return svg(matrix: matrix)
    }
}
