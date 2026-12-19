import Foundation

/// 画面「使用領域」（visibleFrame）に規格化した矩形。各辺 0...1、**y 起点は上**（画面座標系）。
/// Cocoa 座標（左下原点）への変換はシェル責任 — Core は OS 依存を持たない（D-7）。
public struct UnitRect: Equatable, Sendable {
    public var x, y, w, h: Double

    public init(x: Double, y: Double, w: Double, h: Double) {
        self.x = x
        self.y = y
        self.w = w
        self.h = h
    }
}

/// 標準タイル配置（ユーザー指定 2026-12-19・D-13 / D-15）: 左右半分（上下余裕なし全高）と
/// 4 隅 1/4 と最大化、縦 1/3・2/3（全高。D-15 で追加、既定キーなし・メニューから）。
public enum Tile: Equatable, Sendable, CaseIterable {
    case leftHalf, rightHalf
    case topLeft, topRight, bottomLeft, bottomRight
    case maximized
    case leftThird, centerThird, rightThird
    case leftTwoThirds, rightTwoThirds

    /// 規格化矩形（y=上起点）。
    public var unit: UnitRect {
        switch self {
        case .leftHalf: return UnitRect(x: 0, y: 0, w: 0.5, h: 1)
        case .rightHalf: return UnitRect(x: 0.5, y: 0, w: 0.5, h: 1)
        case .topLeft: return UnitRect(x: 0, y: 0, w: 0.5, h: 0.5)
        case .topRight: return UnitRect(x: 0.5, y: 0, w: 0.5, h: 0.5)
        case .bottomLeft: return UnitRect(x: 0, y: 0.5, w: 0.5, h: 0.5)
        case .bottomRight: return UnitRect(x: 0.5, y: 0.5, w: 0.5, h: 0.5)
        case .maximized: return UnitRect(x: 0, y: 0, w: 1, h: 1)
        case .leftThird: return UnitRect(x: 0, y: 0, w: 1.0 / 3.0, h: 1)
        case .centerThird: return UnitRect(x: 1.0 / 3.0, y: 0, w: 1.0 / 3.0, h: 1)
        case .rightThird: return UnitRect(x: 2.0 / 3.0, y: 0, w: 1.0 / 3.0, h: 1)
        case .leftTwoThirds: return UnitRect(x: 0, y: 0, w: 2.0 / 3.0, h: 1)
        case .rightTwoThirds: return UnitRect(x: 1.0 / 3.0, y: 0, w: 2.0 / 3.0, h: 1)
        }
    }
}

/// タイルの純ロジック（矩形表・照合）。AX や NSScreen には触れない — 適用はシェル。
public enum Tiling {
    /// 照合の許容（画面幅・高さに対する比）。AX 適用の subpixel ズレや
    /// 枠線・影の補正を許す。これよりずれたら「そのタイルではない」扱い。
    public static let tolerance = 0.02

    /// ウィンドウ（規格化枠）が tile と許容内で一致するか。
    public static func matches(_ window: UnitRect, _ tile: Tile, tolerance: Double = tolerance) -> Bool {
        let u = tile.unit
        return abs(window.x - u.x) <= tolerance
            && abs(window.y - u.y) <= tolerance
            && abs(window.w - u.w) <= tolerance
            && abs(window.h - u.h) <= tolerance
    }

    /// どのタイル位置にもいるか（最大化含む）。「今の枠はタイル由来で、浮元に戻る余地があるか」の判定に使う。
    public static func isTiled(_ window: UnitRect) -> Bool {
        Tile.allCases.contains { matches(window, $0) }
    }

    /// 最大化中か（≈使用領域いっぱい）。最大化↔復元トグルの判定に使う。
    public static func isMaximized(_ window: UnitRect, tolerance: Double = tolerance) -> Bool {
        matches(window, .maximized, tolerance: tolerance)
    }
}
