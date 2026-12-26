package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationApi
import app.konpeto.konpetools.core.api.PresentationEvent
import app.konpeto.konpetools.core.api.PresentationFrame
import app.konpeto.konpetools.core.api.PresentationFrameData
import app.konpeto.konpetools.core.api.PresentationHTTP
import app.konpeto.konpetools.core.api.PresentationHTTPRequest
import app.konpeto.konpetools.core.api.PresentationHTTPReply
import app.konpeto.konpetools.core.api.PresentationRole
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationStaticProvider
import app.konpeto.konpetools.core.api.PresentationTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Web 資産の差し替え（shell の BundleWebStaticProvider は kexe に無いので検査では偽物を使う）。 */
private class FakeStatics : PresentationStaticProvider {
    override fun indexPage(): PresentationHTTPReply = PresentationHTTPReply(
        200, listOf("content-type" to "text/html; charset=utf-8"),
        app.konpeto.konpetools.core.api.PresentationReplyBody.Bytes("INDEX".encodeToByteArray()),
    )

    override fun asset(parts: List<String>): PresentationHTTPReply = PresentationHTTPReply(
        200, listOf("content-type" to "text/plain"),
        app.konpeto.konpetools.core.api.PresentationReplyBody.Bytes(("ASSET:" + parts.joinToString("/")).encodeToByteArray()),
    )
}

/**
 * ルーティング + 認可 + SSE 初期フレームの検査（P2-A R1）。
 * 応答の**完全 byte 列を Swift golden に固定**する（check-api の byte 比較契約の模倣）。
 */
class PresentationAPITests {
    private val state = ltGoldenState()
    private val api = PresentationApi(state, port = 8791, statics = FakeStatics())

    private fun req(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        body: String = "",
    ) = PresentationHTTPRequest(
        method = method,
        path = path,
        query = query,
        headers = headers,
        body = body.encodeToByteArray(),
        peerIP = "127.0.0.1",
    )

    /** 応答の完全 byte 列（HEAD 以外は本文込み・Swift write() と同じ組み立て。SSE は head+初期フレーム）。 */
    private fun full(r: PresentationHTTPRequest, via: PresentationApi = api): String {
        val reply = via.route(r)
        val body = reply.body
        return if (body is app.konpeto.konpetools.core.api.PresentationReplyBody.Sse) {
            (PresentationHTTP.sseHeadBytes(reply) + body.initialBytes).decodeToString()
        } else {
            PresentationHTTP.responseBytes(reply, r.method).decodeToString()
        }
    }

    private val hostHeaders = mapOf("x-rt-token" to LtGoldenTokens.H)
    private val displayHeaders = mapOf("x-rt-token" to LtGoldenTokens.D)

    // MARK: - 基本

    @Test
    fun healthzContainsKonpetools() {
        val reply = api.route(req("GET", "/healthz"))
        assertEquals(200, reply.status)
        val body = (reply.body as app.konpeto.konpetools.core.api.PresentationReplyBody.Bytes).bytes.decodeToString()
        // check-api の契約は "konpetools" を含むこと。Kotlin 実装は正直に (kotlin) と名乗る
        assertTrue(body.contains("konpetools"))
        assertEquals("ok konpetools (kotlin)\n", body)
    }

    @Test
    fun robotsByteGolden() {
        assertEquals(PresentationLTGoldens.HTTP_ROBOTS_FULL, full(req("GET", "/robots.txt")))
    }

    // MARK: - 404 同型（セッション存在漏洩防御・kb-presentation §1）

    @Test
    fun everyRejectionIsTheSame404Bytes() {
        val expected = PresentationLTGoldens.HTTP_NOTFOUND_FULL
        val cases = listOf(
            req("GET", "/"),                                     // トップに導線を作らない
            req("GET", "/nope"),
            req("GET", "/api"),
            req("GET", "/h/XXXXXXXXXXXXXXXXXXXXXX"),             // 形は正しいが未知のトークン
            req("GET", "/api/d/state", headers = displayHeaders + mapOf("x-rt-token" to "WRONGWRONGWRONGWRONG01")),
            req("POST", "/api/h/state", headers = hostHeaders, body = "{}"),   // 読み取りルートに POST は無い
            req("GET", "/api/h/topics", headers = hostHeaders),                // topics に GET は無い
            req("POST", "/api/p/${LtGoldenTokens.D}/comments", body = "{}"),   // 上映トークンを参加者枠に流用できない
            req("POST", "/api/m/subtitle", body = "{}"),                       // トークン無し
            req("DELETE", "/api/d/state", headers = displayHeaders),           // DELETE を受ける上映ルートは無い
            req("GET", "/api/h/state", headers = displayHeaders),               // ロール違いも 404
        )
        for (r in cases) assertEquals(expected, full(r), "${r.method} ${r.path}")
    }

    @Test
    fun roleSeparationAcrossRoles() {
        // 司会トークンで上映 API は通さない（404 同型）。逆も同じ
        assertEquals(PresentationLTGoldens.HTTP_NOTFOUND_FULL, full(req("GET", "/api/d/state", headers = hostHeaders)))
        assertEquals(PresentationLTGoldens.HTTP_NOTFOUND_FULL, full(req("GET", "/api/h/state", headers = displayHeaders)))
        // 参加者トークンで司会ページ / 参加者 API に path トークン一致のみ通る
        assertEquals(PresentationLTGoldens.HTTP_NOTFOUND_FULL, full(req("GET", "/h")))
        assertTrue(full(req("GET", "/api/p/${LtGoldenTokens.P}/onair")).contains("\"seq\":2"))
        // 上映トークンをマイク枠に流用できない
        assertEquals(PresentationLTGoldens.HTTP_NOTFOUND_FULL, full(req("GET", "/m/${LtGoldenTokens.D}")))
    }

    // MARK: - state / urls golden（完全 byte）

    @Test
    fun stateAndUrlsByteGoldens() {
        assertEquals(PresentationLTGoldens.HTTP_DISPLAY_STATE_FULL, full(req("GET", "/api/d/state", headers = displayHeaders)))
        assertEquals(PresentationLTGoldens.HTTP_HOST_STATE_FULL, full(req("GET", "/api/h/state", headers = hostHeaders)))
        assertEquals(PresentationLTGoldens.HTTP_PAD_ONAIR_FULL, full(req("GET", "/api/p/${LtGoldenTokens.P}/onair")))
        assertEquals(PresentationLTGoldens.HTTP_HOST_URLS_FULL, full(req("GET", "/api/h/urls", headers = hostHeaders)))
    }

    @Test
    fun urlsUseSessionBaseUrlNotRequestOrigin() {
        // --resume でも「その回の base」が正。host ヘッダが違う origin でも base は動かない
        val r = req("GET", "/api/h/urls", headers = hostHeaders + mapOf("host" to "evil.example:9"))
        assertTrue(full(r).contains("\"base\":\"http://127.0.0.1:8791\""))
    }

    // MARK: - Cookie 昇格と優先順位

    @Test
    fun cookiePromotesPagesAndTakesPriority() {
        // /d/<t> は開いた瞬間 Cookie へ昇格して 302（画面共有・スクショ事故防止）
        assertEquals(
            "HTTP/1.1 302 Found\r\nlocation: /d\r\nset-cookie: rt_d=${LtGoldenTokens.D}; Path=/; HttpOnly; SameSite=Lax\r\n" +
                "x-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 0\r\n\r\n",
            full(req("GET", "/d/${LtGoldenTokens.D}")),
        )
        assertEquals(
            "HTTP/1.1 302 Found\r\nlocation: /h\r\nset-cookie: rt_h=${LtGoldenTokens.H}; Path=/; HttpOnly; SameSite=Lax\r\n" +
                "x-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 0\r\n\r\n",
            full(req("GET", "/h/${LtGoldenTokens.H}")),
        )
        // 昇格後は /d /h が Cookie だけで開ける
        val index = "HTTP/1.1 200 OK\r\ncontent-type: text/html; charset=utf-8\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 5\r\n\r\nINDEX"
        assertEquals(index, full(req("GET", "/d", headers = mapOf("cookie" to "rt_d=${LtGoldenTokens.D}"))))
        assertEquals(index, full(req("GET", "/h", headers = mapOf("cookie" to "rt_h=${LtGoldenTokens.H}; other=1"))))
        // Cookie が優先: rt_h が正しければ別トークンの rt_d があっても司会 API は通る
        assertEquals(PresentationLTGoldens.HTTP_HOST_STATE_FULL, full(req("GET", "/api/h/state", headers = hostHeaders + mapOf("cookie" to "rt_h=${LtGoldenTokens.H}"))))
        // 参加者/マイクは Cookie 昇格しない（URL トークンのまま）
        assertEquals(index, full(req("GET", "/p/${LtGoldenTokens.P}")))
        assertEquals(index, full(req("GET", "/m/${LtGoldenTokens.M}")))
    }

    @Test
    fun cookieWithWrongRoleTokenRejected() {
        // 形は正しいが「別ロールのトークン」を rt_d に入れても昇格しない（roleOf で弾く）
        assertEquals(
            PresentationLTGoldens.HTTP_NOTFOUND_FULL,
            full(req("GET", "/api/d/state", headers = mapOf("cookie" to "rt_d=${LtGoldenTokens.H}"))),
        )
    }

    // MARK: - クエリトークン（配信エンドポイントだけ）

    @Test
    fun queryTokenOnlyOnEventStreams() {
        // EventSource はヘッダを付けられないので events だけ ?t= を認める
        assertEquals(
            PresentationLTGoldens.SSE_HEAD + PresentationLTGoldens.SSE_SNAPSHOT_DISPLAY_FRAME,
            full(req("GET", "/api/d/events", query = mapOf("t" to LtGoldenTokens.D))),
        )
        assertEquals(
            PresentationLTGoldens.SSE_HEAD + PresentationLTGoldens.SSE_SNAPSHOT_HOST_FRAME,
            full(req("GET", "/api/h/events", query = mapOf("t" to LtGoldenTokens.H))),
        )
        // state などそれ以外は ?t= を認めない（404 同型）
        assertEquals(PresentationLTGoldens.HTTP_NOTFOUND_FULL, full(req("GET", "/api/d/state", query = mapOf("t" to LtGoldenTokens.D))))
    }

    // MARK: - SSE 再生（last-event-id / ?since=）

    @Test
    fun sseReplaySinceFiltersFrames() {
        // ring が空の seq 0 セッションから control → theme の 2 フレームを作る（決定的）
        val fresh = PresentationState(ltGoldenSession().copy(seq = 0))
        val freshApi = PresentationApi(fresh, port = 8791, statics = FakeStatics())
        fresh.setPaused(true) // seq 1: control
        fresh.setTheme(PresentationTheme.LIGHT) // seq 2: theme
        val frames = assertNotNull(fresh.framesSince(0))
        assertEquals(2, frames.size)

        val head = PresentationLTGoldens.SSE_HEAD
        // since=0 → 両フレーム（司会は全部受ける）
        val all = head + PresentationHTTP.frameBytes(frames[0]).decodeToString() + PresentationHTTP.frameBytes(frames[1]).decodeToString()
        assertEquals(all, full(req("GET", "/api/h/events", query = mapOf("t" to LtGoldenTokens.H, "since" to "0")), via = freshApi))
        // since=1 → 2 枚目だけ
        assertEquals(
            head + PresentationHTTP.frameBytes(frames[1]).decodeToString(),
            full(req("GET", "/api/h/events", query = mapOf("t" to LtGoldenTokens.H, "since" to "1")), via = freshApi),
        )
        // last-event-id ヘッダでも同じ（EventSource の自動再接続の形）
        assertEquals(
            head + PresentationHTTP.frameBytes(frames[1]).decodeToString(),
            full(req("GET", "/api/h/events", headers = hostHeaders + mapOf("last-event-id" to "1")), via = freshApi),
        )
        // since が ring 外（未来 seq）→ snapshot へ退避（今の状態を 1 発）
        val snapshot = snapshotBytesFor(fresh, PresentationRole.HOST)
        assertEquals(head + snapshot, full(req("GET", "/api/h/events", query = mapOf("t" to LtGoldenTokens.H, "since" to "99")), via = freshApi))
        // 非数 since → snapshot（toLongOrNull の落ち方契約）
        assertEquals(head + snapshot, full(req("GET", "/api/h/events", query = mapOf("t" to LtGoldenTokens.H, "since" to "abc")), via = freshApi))
    }

    @Test
    fun sseReplayFiltersByDeliversRange() {
        // 上映購読者の再生では「司会だけ」の topics フレームが混ざらない（delivers の 1 関門）
        val fresh = PresentationState(ltGoldenSession().copy(seq = 0))
        val freshApi = PresentationApi(fresh, port = 8791, statics = FakeStatics())
        fresh.addTopic("第1議題", "背景整理") // seq 1: topics（上映へは流れない）
        fresh.addItem(app.konpeto.konpetools.core.api.PresentationItemKind.COMMENT, "こんにちは世界", "太郎") // seq 2
        val frames = assertNotNull(fresh.framesSince(0))
        val expected = PresentationLTGoldens.SSE_HEAD + PresentationHTTP.frameBytes(frames[1]).decodeToString()
        assertEquals(expected, full(req("GET", "/api/d/events", query = mapOf("t" to LtGoldenTokens.D, "since" to "0")), via = freshApi))
    }

    // MARK: - QR・静的・broadcast 関門

    @Test
    fun qrSvgLiveBothRoles() {
        // R2 で QR は実装済み（CIQRCodeGenerator・Swift と同じ生成器）。
        // **SVG の byte 一致は契約しない**（中身の正しさは Vision 復号検査 check-qr-decode / check-api が正）
        for (r in listOf(
            req("GET", "/api/d/qr.svg", query = mapOf("t" to LtGoldenTokens.D)),
            req("GET", "/api/h/qr.svg", headers = hostHeaders),
        )) {
            val reply = api.route(r)
            assertEquals(200, reply.status, r.path)
            val body = full(r)
            assertTrue(body.contains("content-type: image/svg+xml"), r.path)
            assertTrue(body.endsWith("</svg>"), r.path)
        }
    }

    @Test
    fun assetsPassThroughProvider() {
        assertTrue(full(req("GET", "/assets/app.js")).endsWith("ASSET:assets/app.js"))
    }

    @Test
    fun broadcastGateUsesDelivers() {
        val subtitle = PresentationFrame(
            seq = 3,
            event = PresentationEvent.SUBTITLE,
            data = PresentationFrameData.Subtitle(
                app.konpeto.konpetools.core.api.PresentationSubtitleFrame(text = "ひ", isFinal = false),
            ),
        )
        assertNotNull(api.broadcastBytesFor(PresentationRole.DISPLAY, subtitle))
        assertNull(api.broadcastBytesFor(PresentationRole.HOST, subtitle))
    }

    @Test
    fun headMethodHitsSameRoutesWithoutBody() {
        val reply = api.route(req("HEAD", "/api/d/state", headers = displayHeaders))
        assertEquals(200, reply.status)
        val bytes = PresentationHTTP.responseBytes(reply, "HEAD")
        assertTrue(!bytes.decodeToString().contains("\"seq\"")) // ヘッダだけ（content-length は付く）
        assertTrue(bytes.decodeToString().contains("content-length: 287"))
    }

    /** snapshot 応答 byte（since 退避時に何が返るか）をルータと同じ組み立てで再現する。 */
    private fun snapshotBytesFor(s: PresentationState, role: PresentationRole): String {
        val frame = PresentationFrame(
            seq = s.session.seq,
            event = PresentationEvent.SNAPSHOT,
            data = if (role == PresentationRole.HOST) {
                PresentationFrameData.HostState(s.hostState())
            } else {
                PresentationFrameData.DisplayState(s.displayState())
            },
        )
        return PresentationHTTP.frameBytes(frame).decodeToString()
    }
}
