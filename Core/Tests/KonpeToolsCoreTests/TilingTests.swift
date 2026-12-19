import XCTest

@testable import KonpeToolsCore

/// Tiling の純ロジックテスト（循環・照合許容・矩形表の対称）。
final class TilingTests: XCTestCase {
    func test左列は半分か_ら2分3の1分3へ周回する() {
        let cycle = Tiling.leftCycle
        // 頭（新しいウィンドウ等、どこにも一致しない）は半分から。
        let fresh = UnitRect(x: 0.1, y: 0.2, w: 0.4, h: 0.5)
        XCTAssertEqual(Tiling.next(in: cycle, window: fresh), .leftHalf)
        XCTAssertEqual(Tiling.next(in: cycle, window: Tile.leftHalf.unit), .leftTwoThirds)
        XCTAssertEqual(Tiling.next(in: cycle, window: Tile.leftTwoThirds.unit), .leftThird)
        XCTAssertEqual(Tiling.next(in: cycle, window: Tile.leftThird.unit), .leftHalf)
    }

    func test右列は左列の左右対称() {
        XCTAssertEqual(Tiling.next(in: Tiling.rightCycle, window: Tile.rightHalf.unit), .rightTwoThirds)
        XCTAssertEqual(Tiling.next(in: Tiling.rightCycle, window: Tile.rightTwoThirds.unit), .rightThird)
        XCTAssertEqual(Tile.rightThird.unit.x + Tile.rightThird.unit.w, 1, accuracy: 0.000001)
        // 2/3 列は逆端から 1/3 の位置に始まる（隙間なく並ぶ）。
        XCTAssertEqual(Tile.rightTwoThirds.unit.x, 1.0 / 3.0, accuracy: 0.000001)
        XCTAssertEqual(Tile.leftTwoThirds.unit.w + Tile.rightThird.unit.w, 1, accuracy: 0.000001)
    }

    func test許容内なら一致_外れたら不一致() {
        let nudged = UnitRect(x: 0, y: 0, w: 0.5 + Tiling.tolerance / 2, h: 1)
        XCTAssertTrue(Tiling.matches(nudged, .leftHalf))
        let moved = UnitRect(x: 0.05, y: 0, w: 0.5, h: 1)
        XCTAssertFalse(Tiling.matches(moved, .leftHalf))
    }

    func test最大化判定は使用領域いっぱい() {
        XCTAssertTrue(Tiling.isMaximized(Tile.maximized.unit))
        XCTAssertTrue(Tiling.isMaximized(UnitRect(x: 0.005, y: 0, w: 0.995, h: 1)))
        XCTAssertFalse(Tiling.isMaximized(Tile.leftHalf.unit))
    }
}
