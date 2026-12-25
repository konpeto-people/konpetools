package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationJSON
import app.konpeto.konpetools.core.api.ReleaseInfo
import app.konpeto.konpetools.core.api.SelfUpdate
import app.konpeto.konpetools.core.api.parsePresentationJSON
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** R6 自己アップデートの更新判定（`UpdateTests.swift` の 1:1 移管）。 */
class UpdateTests {

    /** 実 `/releases/latest` 応答の最小再現（v0.4.0 + 配布 zip）。 */
    private val latestJSON = """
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

    /** Swift の `JSONDecoder().decode(ReleaseInfo.self, ...)` 相当（キーは tag_name / assets / browser_download_url）。 */
    private fun release(json: String): ReleaseInfo {
        val top = parsePresentationJSON(json) as? PresentationJSON.Obj ?: fail("fixture が読めない")
        val tagName = (top.fields["tag_name"] as? PresentationJSON.Str)?.value ?: fail("tag_name 無し")
        val assets = (top.fields["assets"] as? PresentationJSON.Arr)?.items.orEmpty().map { element ->
            val o = element as? PresentationJSON.Obj ?: fail("asset が object でない")
            ReleaseInfo.Asset(
                name = (o.fields["name"] as? PresentationJSON.Str)?.value ?: fail("asset.name 無し"),
                browserDownloadUrl = (o.fields["browser_download_url"] as? PresentationJSON.Str)?.value ?: fail("browser_download_url 無し"),
            )
        }
        return ReleaseInfo(tagName = tagName, assets = assets)
    }

    @Test
    fun testデコードは実応答の形から最小フィールドだけ取る() {
        val info = release(latestJSON)
        assertEquals("v0.4.0", info.tagName)
        assertEquals(1, info.assets.size)
        assertEquals("KonpeTools-0.4.0-Release.zip", info.assets[0].name)
    }

    @Test
    fun test現行が古ければ更新先が出る() {
        val decision = SelfUpdate.decide(release(latestJSON), "0.3.9")
        val target = (decision as? SelfUpdate.Decision.Update)?.target ?: return fail("update が出るはず: $decision")
        assertEquals("0.4.0", target.version)
        assertEquals(
            "https://github.com/konpeto-people/konpetools/releases/download/v0.4.0/KonpeTools-0.4.0-Release.zip",
            target.downloadUrl,
        )
    }

    @Test
    fun test現行と同じか新しければ更新なし() {
        assertEquals(SelfUpdate.Decision.UpToDate, SelfUpdate.decide(release(latestJSON), "0.4.0"))
        assertEquals(SelfUpdate.Decision.UpToDate, SelfUpdate.decide(release(latestJSON), "0.4.1"))
    }

    /** Publish 後・`gh release upload` 前の谷間: タグだけ新しければ zip を待って見送り。 */
    @Test
    fun testタグ先行でzip未uploadなら見送り() {
        val json = """{"tag_name": "v0.5.0", "assets": [{"name": "source-only.txt", "browser_download_url": "https://x/notes.txt"}]}"""
        val decision = SelfUpdate.decide(release(json), "0.4.1")
        assertEquals(SelfUpdate.Decision.WaitingAsset(version = "0.5.0"), decision)
    }

    /** http（非 TLS）の URL しか無いアセットは信用しない → 見送り（改ざん・転送防御）。 */
    @Test
    fun testhttps以外は見送り() {
        val json = """{"tag_name": "v0.5.0", "assets": [{"name": "KonpeTools-0.5.0-Release.zip", "browser_download_url": "http://example.com/KonpeTools-0.5.0-Release.zip"}]}"""
        assertEquals(
            SelfUpdate.Decision.WaitingAsset(version = "0.5.0"),
            SelfUpdate.decide(release(json), "0.4.1"),
        )
    }

    @Test
    fun testdevビルドとプレリリースは更新対象外() {
        // dev ビルド（Info.plist 読めず "development"）が本番 zip で上書きされる事故を防ぐ
        assertEquals(SelfUpdate.Decision.UpToDate, SelfUpdate.decide(release(latestJSON), "development"))
        // プレリリースタグは数値パース不能 → newer 判定 false → 更新なし
        val json = """{"tag_name": "v1.0.0-beta.1", "assets": [{"name": "KonpeTools-1.0.0-beta.1-Release.zip", "browser_download_url": "https://x/a.zip"}]}"""
        assertEquals(SelfUpdate.Decision.UpToDate, SelfUpdate.decide(release(json), "0.4.1"))
    }

    @Test
    fun testバージョン比較の数値セマンティクス() {
        assertTrue(SelfUpdate.isVersion("v0.10.0", newerThan = "0.9.9")) // 文字列比較では逆転する
        assertTrue(SelfUpdate.isVersion("0.4.1", newerThan = "0.4")) // 0 補完で等価より上
        assertFalse(SelfUpdate.isVersion("0.4", newerThan = "0.4.0")) // 同版は false
        assertFalse(SelfUpdate.isVersion("0.4.0", newerThan = "development")) // parse 不能は false
        assertNull(SelfUpdate.parseVersion(""))
        assertNull(SelfUpdate.parseVersion("v"))
    }

    @Test
    fun testアセット名は配布zipの命名と一致() {
        // scripts/build.sh: dist/KonpeTools-$VER-Release.zip
        assertEquals("KonpeTools-0.4.0-Release.zip", SelfUpdate.assetName("0.4.0"))
    }
}
