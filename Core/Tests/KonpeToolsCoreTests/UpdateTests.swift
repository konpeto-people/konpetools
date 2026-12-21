import XCTest
@testable import KonpeToolsCore

/// R6 自己アップデートの更新判定（`Update.swift`）。
/// JSON フィクスチャは実応答（v0.4.0・2026-12-21 実測）の形を再現している。
final class UpdateTests: XCTestCase {

    /// 実 `/releases/latest` 応答の最小再現（v0.4.0 + 配布 zip）。
    private let latestJSON = """
    {
      "tag_name": "v0.4.0",
      "name": "v0.4.0",
      "draft": false,
      "prerelease": false,
      "assets": [
        {
          "name": "KonpeTools-0.4.0-Release.zip",
          "size": 318184,
          "browser_download_url": "https://github.com/konpeto-people/konpetools/releases/download/v0.4.0/KonpeTools-0.4.0-Release.zip"
        }
      ],
      "zipball_url": "https://api.github.com/repositories/zipball/v0.4.0"
    }
    """

    private func release(_ json: String) throws -> ReleaseInfo {
        try JSONDecoder().decode(ReleaseInfo.self, from: Data(json.utf8))
    }

    func testデコードは実応答の形から最小フィールドだけ取る() throws {
        let info = try release(latestJSON)
        XCTAssertEqual(info.tagName, "v0.4.0")
        XCTAssertEqual(info.assets.count, 1)
        XCTAssertEqual(info.assets[0].name, "KonpeTools-0.4.0-Release.zip")
    }

    func test現行が古ければ更新先が出る() throws {
        let decision = SelfUpdate.decide(release: try release(latestJSON), currentVersion: "0.3.9")
        guard case .update(let target) = decision else { return XCTFail("update が出るはず: \(decision)") }
        XCTAssertEqual(target.version, "0.4.0")
        XCTAssertEqual(target.downloadURL.absoluteString,
                       "https://github.com/konpeto-people/konpetools/releases/download/v0.4.0/KonpeTools-0.4.0-Release.zip")
    }

    func test現行と同じか新しければ更新なし() throws {
        XCTAssertEqual(SelfUpdate.decide(release: try release(latestJSON), currentVersion: "0.4.0"), .upToDate)
        XCTAssertEqual(SelfUpdate.decide(release: try release(latestJSON), currentVersion: "0.4.1"), .upToDate)
    }

    /// Publish 後・`gh release upload` 前の谷間: タグだけ新しければ zip を待って見送り。
    func testタグ先行でzip未uploadなら見送り() throws {
        let json = """
        {"tag_name": "v0.5.0", "assets": [{"name": "source-only.txt", "browser_download_url": "https://x/notes.txt"}]}
        """
        let decision = SelfUpdate.decide(release: try release(json), currentVersion: "0.4.1")
        XCTAssertEqual(decision, .waitingAsset(version: "0.5.0"))
    }

    /// http（非 TLS）の URL しか無いアセットは信用しない → 見送り（改ざん・転送防御）。
    func testhttps以外は見送り() throws {
        let json = """
        {"tag_name": "v0.5.0", "assets": [{"name": "KonpeTools-0.5.0-Release.zip",
          "browser_download_url": "http://example.com/KonpeTools-0.5.0-Release.zip"}]}
        """
        XCTAssertEqual(SelfUpdate.decide(release: try release(json), currentVersion: "0.4.1"),
                       .waitingAsset(version: "0.5.0"))
    }

    func testdevビルドとプレリリースは更新対象外() throws {
        // dev ビルド（Info.plist 読めず "development"）が本番 zip で上書きされる事故を防ぐ
        XCTAssertEqual(SelfUpdate.decide(release: try release(latestJSON), currentVersion: "development"), .upToDate)
        // プレリリースタグは数値パース不能 → newer判定 false → 更新なし
        let json = """
        {"tag_name": "v1.0.0-beta.1", "assets": [{"name": "KonpeTools-1.0.0-beta.1-Release.zip",
          "browser_download_url": "https://x/a.zip"}]}
        """
        XCTAssertEqual(SelfUpdate.decide(release: try release(json), currentVersion: "0.4.1"), .upToDate)
    }

    func testバージョン比較の数値セマンティクス() {
        XCTAssertTrue(SelfUpdate.isVersion("v0.10.0", newerThan: "0.9.9"))   // 文字列比較では逆転する
        XCTAssertTrue(SelfUpdate.isVersion("0.4.1", newerThan: "0.4"))       // 0 補完で等価より上
        XCTAssertFalse(SelfUpdate.isVersion("0.4", newerThan: "0.4.0"))      // 同版は false
        XCTAssertFalse(SelfUpdate.isVersion("0.4.0", newerThan: "development")) // parse 不能は false
        XCTAssertNil(SelfUpdate.parseVersion(""))
        XCTAssertNil(SelfUpdate.parseVersion("v"))
    }

    func testアセット名は配布zipの命名と一致() {
        // scripts/build.sh: dist/KonpeTools-$VER-Release.zip
        XCTAssertEqual(SelfUpdate.assetName(version: "0.4.0"), "KonpeTools-0.4.0-Release.zip")
    }
}
