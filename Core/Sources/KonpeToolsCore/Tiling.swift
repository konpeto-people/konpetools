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

/// 標準タイル配置。D-8 のとおり native タイル（半/4 分割/隅/中央）はやり直さず、
/// 自前の価値がある「左右列（1/2・2/3・1/3 の 3 段）」と maximized だけ持つ。
/// 1/2 を列の先頭に置いているのは循環の入口として自然だから（Rectangle 同型）。
public enum Tile: Equatable, Sendable {
    case leftHalf, leftTwoThirds, leftThird
    case rightHalf, rightTwoThirds, rightThird
    case maximized

    /// 規格化矩形（y=上起点）。
    public var unit: UnitRect {
        switch self {
        case .leftHalf: return UnitRect(x: 0, y: 0, w: 0.5, h: 1)
        case .leftTwoThirds: return UnitRect(x: 0, y: 0, w: 2.0 / 3.0, h: 1)
        case .leftThird: return UnitRect(x: 0, y: 0, w: 1.0 / 3.0, h: 1)
        case .rightHalf: return UnitRect(x: 0.5, y: 0, w: 0.5, h: 1)
        case .rightTwoThirds: return UnitRect(x: 1.0 / 3.0, y: 0, w: 2.0 / 3.0, h: 1)
        case .rightThird: return UnitRect(x: 2.0 / 3.0, y: 0, w: 1.0 / 3.0, h: 1)
        case .maximized: return UnitRect(x: 0, y: 0, w: 1, h: 1)
        }
    }
}

/// タイルの純ロジック（矩形表・循環順序・照合）。AX や NSScreen には触れない — 適用はシェル。
/// 「今のウィンドウがどのタイルにいるか」を現枠から stateless に判定するのが肝
/// （手動でずらされた状態を復元できない代わりに、循環が頭から入り直せて自明）。
public enum Tiling {
    /// 連打循環の順序（左列）。1/3 のさらに次は周回して 1/2。
    public static let leftCycle: [Tile] = [.leftHalf, .leftTwoThirds, .leftThird]

    /// 連打循環の順序（右列・左右対称）。
    public static let rightCycle: [Tile] = [.rightHalf, .rightTwoThirds, .rightThird]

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

    /// 循環の次のタイル。現枠が循環中のタイルに一致すればその次（周回）、
    /// どれにも一致しなければ循環の頭（半分から入り直し）。
    public static func next(in cycle: [Tile], window: UnitRect) -> Tile {
        guard let index = cycle.firstIndex(where: { matches(window, $0) }) else { return cycle[0] }
        return cycle[(index + 1) % cycle.count]
    }

    /// 最大化中か（≈使用領域いっぱい）。最大化↔復元トグルの判定に使う。
    public static func isMaximized(_ window: UnitRect, tolerance: Double = tolerance) -> Bool {
        matches(window, .maximized, tolerance: tolerance)
    }
}
