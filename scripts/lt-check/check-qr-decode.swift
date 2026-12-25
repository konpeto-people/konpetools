#!/usr/bin/env swift
// QR SVG → ラスタ → Vision で復号し、中身が期待文字列と一致するか見る（plan-presentation-server.md P-C / P23 §4.3）。
// 使い: swift check-qr-decode.swift <svg ファイル> <期待する URL>
// 標準出力に yes / no。
//
// KonpeTools の QR は CIQRCodeGenerator + 自作 SVG（PresentationQR.swift）で、npm qrcode との
// byte 一致は契約しない（生成器が違う）。代わりに「実際にスキャナが読める形で、正しい URL が
// 載っているか」を契約する。余白（margin 2）が欠けていれば Vision は読めないので、
// この検査は余白の正確さも同時に確かめていることになる。
//
// SVG の y 軸は上→下、CGContext は左下原点 → 描くときに y を反転する（ここを間違えると読めない）

import Foundation
import CoreImage
import Vision

let args = CommandLine.arguments
guard args.count == 3, let svg = try? String(contentsOfFile: args[1], encoding: .utf8) else {
    print("no"); exit(0)
}
let expected = args[2]

// viewBox="0 0 S S" の S（モジュール単位の正味サイズ）
guard let vb = svg.range(of: "viewBox=\"0 0 "),
      let vbEnd = svg[vb.upperBound...].firstIndex(of: "\"") else { print("no"); exit(0) }
let sizeText = String(svg[vb.upperBound..<vbEnd]).split(separator: " ")
guard sizeText.count >= 2, let size = Int(sizeText[0]), size == Int(sizeText[1]), size > 0 else { print("no"); exit(0) }

// 暗色モジュールの矩形: "M{x} {y}h{w}v1H...z"（行内の連続を 1 矩形にまとめた形）
var rects: [(x: Int, y: Int, w: Int, h: Int)] = []
let pattern = try! NSRegularExpression(pattern: #"M(\d+) (\d+)h(\d+)v(\d+)"#)
let ns = svg as NSString
for m in pattern.matches(in: svg, range: NSRange(location: 0, length: ns.length)) {
    func g(_ i: Int) -> Int { Int(ns.substring(with: m.range(at: i)))! }
    rects.append((g(1), g(2), g(3), g(4)))
}
guard !rects.isEmpty else { print("no"); exit(0) }

// 1 モジュール 10px でラスタ化（余白 2 モジュール = 20px がそのまま白地として効く）
let scale = 10, dim = size * scale
let cs = CGColorSpaceCreateDeviceRGB()
guard let ctx = CGContext(data: nil, width: dim, height: dim, bitsPerComponent: 8, bytesPerRow: 0,
                          space: cs, bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { print("no"); exit(0) }
ctx.setFillColor(CGColor(red: 1, green: 1, blue: 1, alpha: 1))
ctx.fill(CGRect(x: 0, y: 0, width: dim, height: dim))
ctx.setFillColor(CGColor(red: 0, green: 0, blue: 0, alpha: 1))
for r in rects {
    // SVG 座標（上→下）→ CGContext 座標（左下原点）へ y 反転
    ctx.fill(CGRect(x: r.x * scale, y: (size - r.y - r.h) * scale, width: r.w * scale, height: r.h * scale))
}
guard let cg = ctx.makeImage() else { print("no"); exit(0) }

let request = VNDetectBarcodesRequest()
request.symbologies = [.qr]
let handler = VNImageRequestHandler(ciImage: CIImage(cgImage: cg), options: [:])
do { try handler.perform([request]) } catch { print("no"); exit(0) }
// この SDK の VNBarcodeObservation は payloadStringValue（ObjC ヘッダ由来。payloadString は無い — 実測）
let payloads = (request.results ?? []).compactMap(\.payloadStringValue)
print(payloads.contains(expected) ? "yes" : "no")
