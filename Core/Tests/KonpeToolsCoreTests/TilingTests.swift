import XCTest

@testable import KonpeToolsCore

/// Tiling の純ロジックテスト（矩形表の敷き詰め・照合許容・タイル判定）。
final class TilingTests: XCTestCase {
    func test半分と四分の矩形は画面を隙間なく敷く() {
        XCTAssertEqual(Tile.leftHalf.unit.w + Tile.rightHalf.unit.w, 1, accuracy: 0.000001)
        XCTAssertEqual(Tile.topLeft.unit.x + Tile.topLeft.unit.w, Tile.topRight.unit.x, accuracy: 0.000001)
        XCTAssertEqual(Tile.topLeft.unit.y + Tile.topLeft.unit.h, Tile.bottomLeft.unit.y, accuracy: 0.000001)
        XCTAssertEqual(Tile.bottomRight.unit.x + Tile.bottomRight.unit.w, 1, accuracy: 0.000001)
        XCTAssertEqual(Tile.bottomRight.unit.y + Tile.bottomRight.unit.h, 1, accuracy: 0.000001)
        // 半分は上下余裕なし（全高）。
        XCTAssertEqual(Tile.leftHalf.unit.h, 1, accuracy: 0.000001)
    }

    func test許容内なら一致_外れたら不一致() {
        let nudged = UnitRect(x: 0, y: 0, w: 0.5 + Tiling.tolerance / 2, h: 1)
        XCTAssertTrue(Tiling.matches(nudged, .leftHalf))
        let moved = UnitRect(x: 0.05, y: 0, w: 0.5, h: 1)
        XCTAssertFalse(Tiling.matches(moved, .leftHalf))
    }

    func testタイル位置の判定() {
        XCTAssertTrue(Tiling.isTiled(Tile.topLeft.unit))
        XCTAssertTrue(Tiling.isTiled(Tile.maximized.unit))
        XCTAssertFalse(Tiling.isTiled(UnitRect(x: 0.1, y: 0.2, w: 0.4, h: 0.5)))
    }

    func test最大化判定は使用領域いっぱい() {
        XCTAssertTrue(Tiling.isMaximized(Tile.maximized.unit))
        XCTAssertTrue(Tiling.isMaximized(UnitRect(x: 0.005, y: 0, w: 0.995, h: 1)))
        XCTAssertFalse(Tiling.isMaximized(Tile.leftHalf.unit))
    }
}
