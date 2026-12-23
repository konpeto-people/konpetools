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

    // MARK: - 半分タイルの画面間巡回（kb-window-tiling M8）

    func test巡回表はメイン右から始まりメイン左で締める() {
        XCTAssertEqual(
            Tiling.halfCycle(screenCount: 2),
            [.init(screenIndex: 0, tile: .rightHalf), .init(screenIndex: 1, tile: .leftHalf),
             .init(screenIndex: 1, tile: .rightHalf), .init(screenIndex: 0, tile: .leftHalf)]
        )
        // 3 画面: サブを screens 順に左→右の組で回る。
        XCTAssertEqual(
            Tiling.halfCycle(screenCount: 3).map(\.screenIndex), [0, 1, 1, 2, 2, 0]
        )
        // 1 画面は退化して右左交互。
        XCTAssertEqual(
            Tiling.halfCycle(screenCount: 1),
            [.init(screenIndex: 0, tile: .rightHalf), .init(screenIndex: 0, tile: .leftHalf)]
        )
    }

    func test巡回の次歩目_前方は周回() {
        func next(_ screen: Int, _ tile: Tile, _ dir: Int) -> TileStep? {
            Tiling.nextHalfCycleStep(screenIndex: screen, rect: tile.unit, screenCount: 2, direction: dir)
        }
        // メイン右 →前方→ D1左 →前方→ D1右 →前方→ メイン左 →前方→ メイン右（周回）。
        XCTAssertEqual(next(0, .rightHalf, 1), .init(screenIndex: 1, tile: .leftHalf))
        XCTAssertEqual(next(1, .leftHalf, 1), .init(screenIndex: 1, tile: .rightHalf))
        XCTAssertEqual(next(1, .rightHalf, 1), .init(screenIndex: 0, tile: .leftHalf))
        XCTAssertEqual(next(0, .leftHalf, 1), .init(screenIndex: 0, tile: .rightHalf))
    }

    func test巡回の次歩目_後方は前方の逆() {
        func next(_ screen: Int, _ tile: Tile) -> TileStep? {
            Tiling.nextHalfCycleStep(screenIndex: screen, rect: tile.unit, screenCount: 2, direction: -1)
        }
        XCTAssertEqual(next(0, .rightHalf), .init(screenIndex: 0, tile: .leftHalf))
        XCTAssertEqual(next(0, .leftHalf), .init(screenIndex: 1, tile: .rightHalf))
        XCTAssertEqual(next(1, .rightHalf), .init(screenIndex: 1, tile: .leftHalf))
        XCTAssertEqual(next(1, .leftHalf), .init(screenIndex: 0, tile: .rightHalf))
    }

    func test巡回表の外は次歩目なし() {
        // 浮遊（中央付近）・4 分割・最大化は巡回外 → nil（呼び出し側が現画面に適用）。
        XCTAssertNil(Tiling.nextHalfCycleStep(
            screenIndex: 0, rect: UnitRect(x: 0.2, y: 0.2, w: 0.5, h: 0.5),
            screenCount: 2, direction: 1))
        XCTAssertNil(Tiling.nextHalfCycleStep(
            screenIndex: 0, rect: Tile.bottomRight.unit, screenCount: 2, direction: 1))
        XCTAssertNil(Tiling.nextHalfCycleStep(
            screenIndex: 0, rect: Tile.maximized.unit, screenCount: 2, direction: 1))
    }

    func test巡回の照合は許容内の微ズレなら同じ歩目() {
        let nudged = UnitRect(x: 0.5 + Tiling.tolerance / 2, y: 0, w: 0.5, h: 1)
        XCTAssertEqual(
            Tiling.nextHalfCycleStep(screenIndex: 1, rect: nudged, screenCount: 2, direction: 1),
            .init(screenIndex: 0, tile: .leftHalf)
        )
    }

    // MARK: - サイズ制約窓の anchored 歩目（M18・kb-window-tiling）

    func test巡回はanchored歩目をmatches外れの代替に使う() {
        // anchored なしは従来どおり巡回外（同画面フォールバック）のまま。
        XCTAssertNil(cycleStep(screen: 0, rect: clampedLanding, dir: 1))
        // anchored（シェルが position 基準で決めた歩目）があればそこから次歩目へ。
        XCTAssertEqual(
            cycleStep(screen: 0, rect: clampedLanding, dir: 1,
                      anchored: .init(screenIndex: 0, tile: .rightHalf)),
            .init(screenIndex: 1, tile: .leftHalf)
        )
        // 逆行（⌘←）も同じ歩目から回る。
        XCTAssertEqual(
            cycleStep(screen: 0, rect: clampedLanding, dir: -1,
                      anchored: .init(screenIndex: 0, tile: .rightHalf)),
            .init(screenIndex: 0, tile: .leftHalf)
        )
    }

    func test巡回のanchoredは同画面表内歩目のみ有効で実枠に劣後() {
        // 窓の実在画面と別画面の anchored は無視（跨ぎ後の誤一致防止）。
        XCTAssertNil(cycleStep(screen: 1, rect: clampedLanding, dir: 1,
                               anchored: .init(screenIndex: 0, tile: .rightHalf)))
        // 巡回表外の歩目（4 分割）の anchored は無視。
        XCTAssertNil(cycleStep(screen: 0, rect: clampedLanding, dir: 1,
                               anchored: .init(screenIndex: 0, tile: .topLeft)))
        // 実枠が歩目に一致するときは実枠が優先（anchored で現在位置を上書きしない）。
        XCTAssertEqual(
            cycleStep(screen: 0, rect: Tile.rightHalf.unit, dir: 1,
                      anchored: .init(screenIndex: 0, tile: .leftHalf)),
            .init(screenIndex: 1, tile: .leftHalf)
        )
    }
}

// MARK: - anchored テスト共通（重複解消 #3・#4）

/// サイズ制約窓（Settings 等）の clamp 着地を模した代表枠: x は半分位置だが幅が 0.5 に満たない。
private let clampedLanding = UnitRect(x: 0.5, y: 0, w: 0.33, h: 1)

/// 巡回次歩目導出の呼び出し畳み（M18 の新テストで共通の `screenCount: 2` を肩代わり）。
private func cycleStep(screen: Int, rect: UnitRect, dir: Int, anchored: TileStep? = nil) -> TileStep? {
    Tiling.nextHalfCycleStep(screenIndex: screen, rect: rect, screenCount: 2,
                             direction: dir, anchored: anchored)
}
