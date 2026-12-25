import XCTest

@testable import KonpeToolsCore

/// LT-System `packages/shared/src/index.test.ts` のトークン / id 生成のポート
final class PresentationRandomTests: XCTestCase {
    func test22文字のbase64urlでisTokenShapeが機能する() {
        let token = PresentationRandom.newToken()
        XCTAssertEqual(token.count, 22)
        XCTAssertTrue(PresentationRandom.isTokenShape(token))
    }

    func test短い長い記号混じりは形だけで弾く() {
        XCTAssertFalse(PresentationRandom.isTokenShape("short"))
        XCTAssertFalse(PresentationRandom.isTokenShape(String(repeating: "A", count: 23)))
        XCTAssertFalse(PresentationRandom.isTokenShape(String(repeating: "A", count: 21) + "+"))
        XCTAssertFalse(PresentationRandom.isTokenShape(nil))
    }

    func testトークン1000個作っても衝突しない() {
        let set = Set((0..<1000).map { _ in PresentationRandom.newToken() })
        XCTAssertEqual(set.count, 1000)
    }

    func testnewIdはprefixが付いて短く揃う() {
        let id = PresentationRandom.newId(prefix: "c")
        XCTAssertTrue(id.hasPrefix("c_"), id)
        // TS は 6 バイトを 2 桁 base36 で 12 字。形式（字母 [0-9a-z]）も揃える（autosave 相互読込で入ってくる）
        XCTAssertEqual(id.count, "c_".count + 12)
        let body = id.dropFirst(2)
        XCTAssertTrue(body.allSatisfy { $0.isASCII && ($0.isNumber || ("a"..."z").contains($0)) }, id)
        let set = Set((0..<1000).map { _ in PresentationRandom.newId(prefix: "c") })
        XCTAssertEqual(set.count, 1000)
    }
}
