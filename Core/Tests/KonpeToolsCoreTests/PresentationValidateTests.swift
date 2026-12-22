import XCTest

@testable import KonpeToolsCore

/// LT-System `packages/shared/src/index.test.ts` の validate / charLen / isTheme のポート。
/// `applySharedFrame` の分岐テストは**フロント側（Web/presentation の JS）で生存している**ため
/// ここには持たせない（Swift 版は持たない関数）
final class PresentationValidateTests: XCTestCase {
    private func json(_ s: String) -> PresentationJSON { .string(s) }

    // --- charLen -----------------------------------------------------------

    func test絵文字とサロゲートペアは1字() {
        XCTAssertEqual(PresentationValidate.charLen("🙂🙂🙂"), 3)
        XCTAssertEqual(PresentationValidate.charLen("𠮷野家"), 3) // U+20BA7 は UTF-16 length だと 2 字になる
        XCTAssertEqual("𠮷".utf16.count, 2) // JS の `String.length` と同じ基準
    }

    // --- validate ----------------------------------------------------------

    func testコメントは30字まで31字は弾く() {
        if case .ng = PresentationValidate.comment(json(String(repeating: "あ", count: PresentationLimits.comment))) {
            XCTFail("30 字は通るはず")
        }
        let over = PresentationValidate.comment(json(String(repeating: "あ", count: PresentationLimits.comment + 1)))
        guard case .ng(let error) = over else { return XCTFail("弾くはず") }
        XCTAssertTrue(error.contains("30 字まで"), error)
    }

    func test絵文字も1字として数える() {
        if case .ng = PresentationValidate.comment(json(String(repeating: "🙂", count: 30))) { XCTFail("30 絵文字は通る") }
        if case .ok = PresentationValidate.comment(json(String(repeating: "🙂", count: 31))) { XCTFail("31 絵文字は弾く") }
    }

    func test省略された任意項目は空文字必須項目はエラー() {
        // undefined は nil、null は .null として届く（ルートの `body?.field` 相当）
        if case .ok(let v) = PresentationValidate.nickname(nil) { XCTAssertEqual(v, "") } else { XCTFail("任意は通る") }
        if case .ok(let v) = PresentationValidate.topicDetail(.null) { XCTAssertEqual(v, "") } else { XCTFail("null の任意は空文字") }
        if case .ok = PresentationValidate.comment(nil) { XCTFail("必須は弾く") }
        if case .ok = PresentationValidate.nickname(.number(42)) { XCTFail("数値は弾く") }
    }

    func test改行は空白に直し前後の空白を落とす() {
        if case .ok(let v) = PresentationValidate.comment(json("あ\r\nい\u{0}う")) {
            XCTAssertEqual(v, "あ い う") // 連続する改行/NUL は 1 つの空白に潰れる
        } else { XCTFail("通るはず") }
        if case .ok(let v) = PresentationValidate.comment(json("  送る  ")) { XCTAssertEqual(v, "送る") } else { XCTFail("通るはず") }
        if case .ok = PresentationValidate.comment(json("   \n  ")) { XCTFail("空扱いですべき") }
    }

    func testNBSPと全角とFEFFだけは空扱いJSのtrim集合() {
        // ECMAScript の WhiteSpace に含まれるのに Swift の .whitespaces が落とさない代表。
        // 「これだけの投稿」が TS では空エラー（＝Swift も空扱い）で一致していなければならない。
        // U+FEFF(ZWNBSP) はレビュー#7 で判明した欠落
        for only in ["\u{00A0}", "\u{3000}", "\u{FEFF}", "\u{2007}", "\u{202F}"] {
            if case .ok = PresentationValidate.comment(json(only)) {
                XCTFail("U+\(String(only.unicodeScalars.first!.value, radix: 16)) のみは空扱いで弾くべき")
            }
        }
        // 前後の trim も JS と同じ集合で落ちる
        if case .ok(let v) = PresentationValidate.comment(json("\u{FEFF}送る\u{3000}")) {
            XCTAssertEqual(v, "送る")
        } else { XCTFail("通るはず") }
    }

    func test質問は60字議題は40と200字() {
        if case .ng = PresentationValidate.question(json(String(repeating: "質", count: 60))) { XCTFail() }
        if case .ok = PresentationValidate.question(json(String(repeating: "質", count: 61))) { XCTFail() }
        if case .ng = PresentationValidate.topicTitle(json(String(repeating: "題", count: 40))) { XCTFail() }
        if case .ng = PresentationValidate.topicDetail(json(String(repeating: "詳", count: 200))) { XCTFail() }
        if case .ok = PresentationValidate.topicDetail(json(String(repeating: "詳", count: 201))) { XCTFail() }
    }

    // --- 字幕（P22）----------------------------------------------------------

    func test字幕は120字まで() {
        if case .ng = PresentationValidate.subtitle(json(String(repeating: "あ", count: 120))) { XCTFail() }
        if case .ok = PresentationValidate.subtitle(json(String(repeating: "あ", count: 121))) { XCTFail() }
        if case .ok(let v) = PresentationValidate.subtitle(json(String(repeating: "あ", count: 120))) {
            XCTAssertEqual(PresentationValidate.charLen(v), PresentationLimits.subtitle)
        }
    }

    func test字幕の空は通す消去指示() {
        if case .ok(let v) = PresentationValidate.subtitle(json("")) { XCTAssertEqual(v, "") } else { XCTFail() }
        if case .ok(let v) = PresentationValidate.subtitle(json("   ")) { XCTAssertEqual(v, "") } else { XCTFail() }
    }

    func test字幕の改行は空白に直る() {
        if case .ok(let v) = PresentationValidate.subtitle(json("字幕\n2 行目")) {
            XCTAssertEqual(v, "字幕 2 行目")
        } else { XCTFail() }
    }

    // --- isTheme -------------------------------------------------------------

    /// `isTheme` 相当: 文字列 JSON から dark / light だけを認める（auto / white は通さない）
    func testthemeはdarkとlightだけ認める() {
        XCTAssertEqual(PresentationJSON.string("dark").themeValue, .dark)
        XCTAssertEqual(PresentationJSON.string("light").themeValue, .light)
        for bad in [PresentationJSON.string("auto"), .string("white"), .string("SYSTEM"), .string(""), .null, .number(0)] {
            XCTAssertNil(bad.themeValue, "\(bad)")
        }
        XCTAssertNil(PresentationJSON.parse(Data(#""auto""#.utf8))?.themeValue)
    }
}
