import XCTest

@testable import KonpeToolsCore

/// `PresentationJSONEncode` のバイト契約 golden（レビュー#8）。
/// 期待値は**実 bun（1.4.4）の `JSON.stringify` 実測出力**を固定したもので、手書きではない。
/// ここが壊れると autosave / SSE data 行 / export の TS 相互運用契約が音もなく壊れる
/// （既存の snapshot golden は制御文字を含まない正常系の型付き encode しか見ていなかった）
final class PresentationJSONEncodeTests: XCTestCase {
    // --- string(): JSON.stringify とのエスケープ一致 -----------------------------------

    func test文字列エスケープはJSONstringifyと一致() {
        // 期待値は bun 実測（前後の `"` も含めて string() の戻り値）。
        // 制御文字は小文字 hex の \u00xx、\b \t \n \f \r は短縮形、
        // " \ 以外はそのまま（/ も日本語も絵文字もエスケープしない）
        XCTAssertEqual(PresentationJSONEncode.string("plain ascii"), ###""plain ascii""###)
        XCTAssertEqual(PresentationJSONEncode.string("日本語 🎉 emoji"), ###""日本語 🎉 emoji""###)
        XCTAssertEqual(PresentationJSONEncode.string("quote \" backslash \\ slash /"),
                       ###""quote \" backslash \\ slash /""###)
        XCTAssertEqual(PresentationJSONEncode.string("tab\tnew\nline\r cr feedform\u{0C} backspace\u{08}"),
                       ###""tab\tnew\nline\r cr feedform\f backspace\b""###)
        XCTAssertEqual(PresentationJSONEncode.string("nul\u{00} ctrl\u{01}\u{1F} unitsep\u{1F}"),
                       ###""nul\u0000 ctrl\u0001\u001f unitsep\u001f""###)
    }

    func testU2028とU2029はエスケープせずそのまま出す() {
        // ES2019 (JSON superset) 以降、JSON.stringify は U+2028/2029 を raw で出す。
        // SSE の data 行はこの raw 出力に依存している（エスケープされたら契約変更）
        let compact = PresentationJSONEncode.string("a\u{2028}b\u{2029}c")
        XCTAssertEqual(compact, "\"a\u{2028}b\u{2029}c\"")
        XCTAssertFalse(compact.contains("\\u"))
    }

    // --- pretty(): JSON.stringify(x, null, 2) 一致 --------------------------------------

    /// bun `JSON.stringify(obj)` の実測 compact 入力
    private let prettyCompact = #"{"a":1,"b":"x{y}z,\"a\":b,c","c":{},"d":[],"e":[1,[2,{"k v":": , {\"}"}]],"nested":{"deep":{"arr":["}","{","\"\\\""]}},"empty str":""}"#

    /// 同 obj の `JSON.stringify(obj, null, 2)` 実測出力
    private let prettyGolden = #"""
    {
      "a": 1,
      "b": "x{y}z,\"a\":b,c",
      "c": {},
      "d": [],
      "e": [
        1,
        [
          2,
          {
            "k v": ": , {\"}"
          }
        ]
      ],
      "nested": {
        "deep": {
          "arr": [
            "}",
            "{",
            "\"\\\""
          ]
        }
      },
      "empty str": ""
    }
    """#

    func testprettyは文字列内の括弧コンマを誤爆させない() {
        // 文字列の中の `{ } , : "` でインデントや改行が変わってはいけない。
        // 空の {} [] は 1 行維持。コロン後 1 空格（JSON.stringify と同じ）
        XCTAssertEqual(PresentationJSONEncode.pretty(prettyCompact), prettyGolden)
    }

    func testprettyはトップレベル配列と空コンテナも一致() {
        let compact = #"[{"a":[1,{}]},[],"x"]"#
        let golden = #"""
        [
          {
            "a": [
              1,
              {}
            ]
          },
          [],
          "x"
        ]
        """#
        XCTAssertEqual(PresentationJSONEncode.pretty(compact), golden)
    }

    // --- encode(PresentationJSON): 透過 JSON の決定性 ------------------------------------

    func test透過JSONはキーソート順で決定性を出す() throws {
        // オブジェクトのキー順は入力順を保持しない代わりに**アルファベット順**で固定
        // （signal 中継の決定性。byte 一致契約はないが、同じ入力→同じ出力でなければならない）
        let data = Data(#"{"b":1,"a":[{"y":null,"x":"'"}],"z":[1.5,-2.25,true,false,[1,2],null]}"#.utf8)
        let v = try JSONDecoder().decode(PresentationJSON.self, from: data)
        XCTAssertEqual(PresentationJSONEncode.encode(v),
                       #"{"a":[{"x":"'","y":null}],"b":1,"z":[1.5,-2.25,true,false,[1,2],null]}"#)
        // 同じ入力の再エンコードは同一（ソート安定性）
        XCTAssertEqual(PresentationJSONEncode.encode(v), PresentationJSONEncode.encode(v))
    }

    func test透過JSONの数値は整数値なら整数形() {
        XCTAssertEqual(PresentationJSONEncode.encode(.number(300)), "300")
        XCTAssertEqual(PresentationJSONEncode.encode(.number(-7)), "-7")
        XCTAssertEqual(PresentationJSONEncode.encode(.number(1.5)), "1.5")
        XCTAssertEqual(PresentationJSONEncode.encode(.number(0)), "0")
        // 範囲外は double 形のまま（intValue が nil を返す境界と非対称にならない。レビュー#6 系）
        XCTAssertEqual(PresentationJSONEncode.encode(.number(1e300)), "1e+300")
    }
}
