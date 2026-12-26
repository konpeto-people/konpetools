package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PRESENTATION_CMD_TIMEOUT_MS
import app.konpeto.konpetools.core.api.PresentationCmdResult
import app.konpeto.konpetools.core.api.PresentationURLString
import app.konpeto.konpetools.core.api.presentationBatteryWarning
import app.konpeto.konpetools.core.api.presentationCliFailed
import app.konpeto.konpetools.core.api.presentationCloseFunnel
import app.konpeto.konpetools.core.api.presentationFirstURL
import app.konpeto.konpetools.core.api.presentationOpenFunnel
import app.konpeto.konpetools.core.api.presentationRun
import app.konpeto.konpetools.core.api.presentationWhich
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * R3 起動系（funnel / 電源警告 / 補助コマンド）の検査。
 * 判定部は偽 tailscale/pmset を注入して決定的に（check-start.ts と同じ台場をユニットに落とした形）。
 * 実 fork/exec（presentationRun actual）は macOS 実機で echo / 不在コマンド / sleep ハングを直接叩く。
 */
class PresentationR3Tests {

    /** 呼び出し記録と合算結果の注入台（check-start.ts の CALLS ログ相当） */
    private class FakeRun(private vararg val results: PresentationCmdResult) {
        val calls = mutableListOf<Pair<String, Long>>()
        private var next = 0
        fun invoke(cmd: List<String>, timeoutMs: Long): PresentationCmdResult {
            calls.add(cmd.joinToString(" ") to timeoutMs)
            return results.getOrElse(next++) { PresentationCmdResult(0, "") }
        }
    }

    // MARK: - funnel 開

    @Test
    fun openFunnelUsesBgSyntaxAndStripsTrailingSlash() {
        val run = FakeRun(PresentationCmdResult(0, "https://rt.example.ts.net/\n"))
        val opened = presentationOpenFunnel(run::invoke, 8799)
        assertEquals("tailscale funnel --bg 8799" to PRESENTATION_CMD_TIMEOUT_MS, run.calls.single())
        assertEquals("https://rt.example.ts.net", opened.url)
        assertEquals("", opened.reason)
    }

    @Test
    fun openFunnelSuccessDoesNotScanWords() {
        // 成功出力に "error" の語が上がる実測があるため成功パスは文言検索しない（Swift 実測の回帰）
        val run = FakeRun(PresentationCmdResult(0, "no errors here. https://ok.ts.net more noise"))
        val opened = presentationOpenFunnel(run::invoke, 80)
        assertEquals("https://ok.ts.net", opened.url)
        assertEquals("", opened.reason)
    }

    @Test
    fun openFunnelExit0WithoutUrlIsFailure() {
        // tailscale は失敗でも exit 0 を返す（実測）→ exit code だけを見ない契約
        val run = FakeRun(PresentationCmdResult(0, "funnel profile requires a paid account"))
        val opened = presentationOpenFunnel(run::invoke, 80)
        assertNull(opened.url)
        assertEquals("funnel profile requires a paid account", opened.reason)

        val empty = FakeRun(PresentationCmdResult(0, ""))
        assertEquals("出力に URL が無い（exit 0 の失敗）", presentationOpenFunnel(empty::invoke, 80).reason)
    }

    @Test
    fun openFunnelFailureReasonIsFirstLine() {
        val run = FakeRun(PresentationCmdResult(1, "Failed to connect to login.tailscale.com\n  tcp detail"))
        val opened = presentationOpenFunnel(run::invoke, 80)
        assertNull(opened.url)
        assertEquals("Failed to connect to login.tailscale.com", opened.reason)

        val bare = FakeRun(PresentationCmdResult(2, ""))
        assertEquals("tailscale exit 2", presentationOpenFunnel(bare::invoke, 80).reason)
    }

    @Test
    fun openFunnelTimeoutPropagatesAsFailure() {
        val run = FakeRun(PresentationCmdResult(-2, "ハング\n(タイムアウト)"))
        val opened = presentationOpenFunnel(run::invoke, 80)
        assertNull(opened.url)
        assertEquals("ハング", opened.reason)
    }

    // MARK: - funnel 閉

    @Test
    fun closeFunnelHappyPath() {
        val run = FakeRun(PresentationCmdResult(0, "funnel reset"))
        val closed = presentationCloseFunnel(run::invoke, 3_000)
        assertTrue(closed.closed)
        assertEquals("funnel を閉じた", closed.report)
        assertEquals("tailscale funnel reset" to 3_000L, run.calls.single())
    }

    @Test
    fun closeFunnelExit0ButCliFailedIsNotClosed() {
        // exit 0 の「閉じた」嘘を検査する回帰（公共安全側: 証跡も消えない）
        val run = FakeRun(PresentationCmdResult(0, "Failed to reset funnel: permission denied"))
        val closed = presentationCloseFunnel(run::invoke)
        assertTrue(!closed.closed)
        assertTrue(closed.report.contains("tailscale funnel reset"))
    }

    @Test
    fun closeFunnelFallsBackToLegacyResetFlag() {
        // tailscale 1.52 未満は `funnel reset` を知らない（"not defined" 系）→ 旧 --reset へ退避
        val run = FakeRun(
            PresentationCmdResult(1, "flag provided but not defined: -reset"),
            PresentationCmdResult(0, "funnel reset"),
        )
        val closed = presentationCloseFunnel(run::invoke)
        assertTrue(closed.closed)
        assertEquals(listOf("tailscale funnel reset", "tailscale funnel --reset"), run.calls.map { it.first })
    }

    @Test
    fun closeFunnelFallbackOnlyOnUnknownCommandWords() {
        val run = FakeRun(
            PresentationCmdResult(1, "unknown command \"reset\" for \"tailscale funnel\""),
            PresentationCmdResult(1, "still nope"),
        )
        val closed = presentationCloseFunnel(run::invoke)
        assertTrue(!closed.closed)
        assertEquals(2, run.calls.size) // 退避は 1 回だけ。それ以外の失敗で二重実行しない
    }

    @Test
    fun closeFunnelPlainFailureDoesNotRetry() {
        val run = FakeRun(PresentationCmdResult(1, "not running"))
        val closed = presentationCloseFunnel(run::invoke)
        assertTrue(!closed.closed)
        assertEquals(1, run.calls.size)
    }

    // MARK: - 電源警告（pmset）

    @Test
    fun batteryWarningOnlyOnBatteryPower() {
        val bat = FakeRun(
            PresentationCmdResult(
                0,
                "Now drawing from 'Battery Power'\n -InternalBattery-0 (id=1)\t92%; discharging; 3:12 remaining present: true",
            ),
        )
        assertEquals(
            "⚠ 電源ケーブルが接続されていません（バッテリー駆動）。caffeinate -s は効かず、蓋を閉じるとスリープします",
            presentationBatteryWarning(bat::invoke),
        )

        val ac = FakeRun(
            PresentationCmdResult(
                0,
                "Now drawing from 'AC Power'\n -InternalBattery-0 (id=1)\t100%; charged; 0:00 remaining present: true",
            ),
        )
        assertNull(presentationBatteryWarning(ac::invoke))
    }

    @Test
    fun batteryWarningSilentWithoutPmset() {
        val run = FakeRun(PresentationCmdResult(-1, "ENOENT: pmset"))
        assertNull(presentationBatteryWarning(run::invoke)) // macOS 以外・コマンド不在では鳴らさない
    }

    // MARK: - 実 fork/exec（macOS 実機の actual を直接叩く）

    @Test
    fun realRunCapturesEcho() {
        val res = presentationRun(listOf("echo", "R3", "hello"), 5_000)
        assertEquals(0, res.code)
        assertEquals("R3 hello", res.out) // stdout 合成 + 前後 trim
    }

    @Test
    fun realRunMergesStderrIntoOut() {
        // Swift は stdout/stderr を 1 本の pipe にまとめていた。`sh -c` で stderr 出力を掴む
        val res = presentationRun(listOf("sh", "-c", "echo out; echo err 1>&2"), 5_000)
        assertEquals(0, res.code)
        assertTrue(res.out.contains("out"))
        assertTrue(res.out.contains("err"))
    }

    @Test
    fun realRunReportsExitCodeAndMissingBinary() {
        assertEquals(3, presentationRun(listOf("sh", "-c", "exit 3"), 5_000).code)
        val missing = presentationRun(listOf("konpe-r3-no-such-command"), 5_000)
        assertEquals(-1, missing.code)
        assertEquals("ENOENT: konpe-r3-no-such-command", missing.out)
    }

    @Test
    fun realRunTimeoutKillsHangingChild() {
        val res = presentationRun(listOf("sleep", "30"), 400)
        assertEquals(-2, res.code)
        assertTrue(res.out.contains("タイムアウト")) // ハング児は SIGTERM→（猶予→SIGKILL）で回収される
    }

    @Test
    fun normalizedBaseStillStripsTrailingSlash() {
        // openFunnel の成功経路が依赖している末尾スラッシュ除去（QR `//p/` 事故の地基）
        assertEquals("https://rt.example.ts.net", PresentationURLString.normalizedBase("https://rt.example.ts.net/"))
    }

    // MARK: - which / 出力解析（pure）

    @Test
    fun whichScansPathInOrderAndIgnoresEmptySegments() {
        val hit = presentationWhich("tailscale", "/a::/b:/c") { it == "/c/tailscale" }
        assertEquals("/c/tailscale", hit)
        assertNull(presentationWhich("tailscale", "/a:/b") { false })
    }

    @Test
    fun whichAugmentsOnlyMinimalOrEmptyPath() {
        // GUI 起動の最小 PATH と空 PATH のときだけ homebrew 等を後ろに足す（Swift の実測対策）
        val dirs = mutableListOf<String>()
        presentationWhich("tailscale", "/usr/bin:/bin:/usr/sbin:/sbin") {
            dirs.add(it); it == "/opt/homebrew/bin/tailscale"
        }
        assertEquals("/usr/bin/tailscale", dirs.first())
        assertTrue(dirs.contains("/usr/local/bin/tailscale"))
        assertTrue(dirs.contains("/opt/homebrew/bin/tailscale"))

        val plain = mutableListOf<String>()
        presentationWhich("tailscale", "/tmp/fakebin") { plain.add(it); false }
        assertEquals(listOf("/tmp/fakebin/tailscale"), plain) // 検査の PATH 差し替えに余計な dir を混ぜない
    }

    @Test
    fun firstUrlPicksFirstHttpsTokenOnly() {
        assertEquals(
            "https://b.ts.net/",
            presentationFirstURL("http://a.example https://b.ts.net/ https://c.ts.net"),
        )
        assertNull(presentationFirstURL("no url here"))
    }

    @Test
    fun cliFailedWordsAreCaseInsensitive() {
        val cliFailed = ::presentationCliFailed
        assertTrue(cliFailed("Failed to do it"))
        assertTrue(cliFailed("ERROR: bad"))
        assertTrue(cliFailed("tailscaled not running"))
        assertTrue(cliFailed("Logged out"))
        assertTrue(!cliFailed("funnel reset"))
        assertTrue(!cliFailed("https://rt.example.ts.net enabled"))
    }
}
