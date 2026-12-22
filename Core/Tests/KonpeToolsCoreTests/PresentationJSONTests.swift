import XCTest

@testable import KonpeToolsCore

/// `PresentationJSON` の数値変換契約（レビュー#6）。
/// 外部ファイル（autosave.json）とリクエストボディの両方から入る生数値を、
/// `Int(d)` 変換で**トラップせずに**断ること。encode 側と intValue 側で
/// 同じ境界（`intSafeBound`）を見ることを固定する
final class PresentationJSONTests: XCTestCase {
    func test範囲外数値はintValueがnilでトラップしない() {
        // 1e300 は有限 Double なので isFinite を通るが Int に載らない（旧実装はここで trap）
        XCTAssertNil(PresentationJSON.number(1e300).intValue)
        XCTAssertNil(PresentationJSON.number(-1e300).intValue)
        XCTAssertNil(PresentationJSON.number(PresentationJSON.intSafeBound).intValue, "境界ちょうどは外側")
        XCTAssertNil(PresentationJSON.number(-PresentationJSON.intSafeBound).intValue)
        // 非有限は従来どおり nil
        XCTAssertNil(PresentationJSON.number(.infinity).intValue)
        XCTAssertNil(PresentationJSON.number(-Double.infinity).intValue)
        XCTAssertNil(PresentationJSON.number(.nan).intValue)
    }

    func test通常の整数は従来どおり通る() {
        XCTAssertEqual(PresentationJSON.number(300).intValue, 300)
        XCTAssertEqual(PresentationJSON.number(-7).intValue, -7)
        XCTAssertEqual(PresentationJSON.number(9.0e18).intValue, 9_000_000_000_000_000_000, "境界内は整数として通る")
        XCTAssertNil(PresentationJSON.number(1.5).intValue, "整数値でないのは従来どおり nil")
        XCTAssertNil(PresentationJSON.string("300").intValue)
    }

    func testparse経由の壊れたseqもnil落ちする() throws {
        // 実経路: autosave/リクエストと同じ JSONDecoder 入口で `seq: 1e300` を読む。
        // intValue が nil を返せば呼び出し側（fromSnapshot）の「壊れていたら新規開始」に乗る
        let data = Data(#"{"session":{"seq":1e300}}"#.utf8)
        let v = try JSONDecoder().decode(PresentationJSON.self, from: data)
        // PresentationJSON に subscript は無い（fromSnapshot と同じ pattern 分解で読む）
        guard case .object(let top) = v, case .object(let s)? = top["session"] else {
            return XCTFail("session が object として読めない")
        }
        XCTAssertNil(s["seq"]?.intValue, "1e300 は nil でなければ Int(d) トラップ経路に戻る")
    }
}
