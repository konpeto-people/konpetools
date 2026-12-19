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

    func test三分と三分の二の矩形は全高で画面を隙間なく敷く() {
        // 1/3 左・中央・右で幅 1 を隙間なく敷く（D-15）。
        XCTAssertEqual(
            Tile.leftThird.unit.w + Tile.centerThird.unit.w + Tile.rightThird.unit.w,
            1, accuracy: 0.000001
        )
        XCTAssertEqual(Tile.leftThird.unit.x + Tile.leftThird.unit.w, Tile.centerThird.unit.x, accuracy: 0.000001)
        XCTAssertEqual(Tile.centerThird.unit.x + Tile.centerThird.unit.w, Tile.rightThird.unit.x, accuracy: 0.000001)
        XCTAssertEqual(Tile.rightThird.unit.x + Tile.rightThird.unit.w, 1, accuracy: 0.000001)
        // 2/3 は 1/3 の位置から幅 2/3（左寄り・右寄り）。すべて全高。
        XCTAssertEqual(Tile.leftTwoThirds.unit.x + Tile.leftTwoThirds.unit.w, 2.0 / 3.0, accuracy: 0.000001)
        XCTAssertEqual(Tile.rightTwoThirds.unit.x + Tile.rightTwoThirds.unit.w, 1, accuracy: 0.000001)
        for tile in [Tile.leftThird, Tile.centerThird, Tile.rightThird, Tile.leftTwoThirds, Tile.rightTwoThirds] {
            XCTAssertEqual(tile.unit.h, 1, accuracy: 0.000001)
            XCTAssertTrue(Tiling.isTiled(tile.unit))
        }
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
