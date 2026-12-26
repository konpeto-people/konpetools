package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationBase
import app.konpeto.konpetools.core.api.presentationResolveBase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * base URL 解決（[presentationResolveBase]）の検査。
 * banner 実測の回帰（`//p/` 化・誤ラベル・secure context 警告の欠落）をユニットで固定する。
 * 優先順位 funnel > env/設定 > LAN IP > localhost と、警告文の存在方向だけを見る
 * （banner 全体の byte 一致は scripts/lt-check が実走で守る）。
 */
class PresentationBaseResolveTests {

    private fun resolve(
        env: String?,
        ip: String? = "192.168.1.5",
        funnel: String? = null,
        origin: String = "環境変数 の PUBLIC_BASE_URL",
    ): PresentationBase = presentationResolveBase(8799, env, { ip }, funnel, origin)

    @Test
    fun funnelUrlWinsOverEverything() {
        val base = resolve(env = "http://10.0.0.9:8799", funnel = "https://rt.example.ts.net")
        assertEquals("https://rt.example.ts.net", base.url)
        assertEquals("--funnel が開いた URL", base.label)
        assertTrue(base.warnings.isEmpty())
    }

    @Test
    fun emptyEnvFallsBackToLanIp() {
        // 空値は未指定扱い（空だと URL が `/p/<token>` になった実測の回帰）
        val base = resolve(env = "")
        assertEquals("http://192.168.1.5:8799", base.url)
        assertEquals("自動（LAN IP）。同じ WiFi の参加者向け", base.label)
        assertTrue(base.warnings.isEmpty())
    }

    @Test
    fun noLanIpFallsBackToLocalhostWithWarning() {
        val base = resolve(env = null, ip = null)
        assertEquals("http://localhost:8799", base.url)
        assertTrue(base.warnings.any { it.contains("LAN IP が取れません") })
    }

    @Test
    fun originLabelIsTheSettingsTabForRuntime() {
        // 常駐ランタイム（設定タブ origin）: env ではなく設定タブ由来のラベルが出る（Swift origin 引数と同型）
        val base = resolve(env = "http://10.0.0.9:9000", origin = "設定タブの base URL")
        assertEquals("http://10.0.0.9:9000", base.url)
        assertEquals("設定タブの base URL", base.label)
    }

    @Test
    fun trailingSlashAndSpacesAreNormalized() {
        val base = resolve(env = "  https://rt.example.com///  ")
        assertEquals("https://rt.example.com", base.url) // 末尾 `/` 混入は QR が `//p/` になる実測の回帰
    }

    @Test
    fun httpExternalBaseWarnsSecureContext() {
        val base = resolve(env = "http://example.com:8799")
        assertTrue(base.warnings.any { it.contains("secure context") && it.contains("http://localhost:8799/h/") })
    }

    @Test
    fun localhostAndLoopbackHttpAreExempt() {
        // localhost / 127.0.0.1 の http は secure context 免除（コピー・共有が動く）
        assertTrue(resolve(env = "http://localhost:8799").warnings.isEmpty())
        assertTrue(resolve(env = "http://127.0.0.1:8799").warnings.isEmpty())
    }

    @Test
    fun tsNetWarnsEitherWay() {
        val secure = resolve(env = "https://rt.example.ts.net")
        assertTrue(secure.warnings.any { it.contains("--funnel") })
        val plain = resolve(env = "http://rt.example.ts.net")
        assertTrue(plain.warnings.any { it.contains("https://rt.example.ts.net") })
    }
}
