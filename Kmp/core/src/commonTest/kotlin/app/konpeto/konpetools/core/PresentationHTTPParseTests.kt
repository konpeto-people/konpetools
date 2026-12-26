package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationControl
import app.konpeto.konpetools.core.api.PresentationEvent
import app.konpeto.konpetools.core.api.PresentationFrame
import app.konpeto.konpetools.core.api.PresentationFrameData
import app.konpeto.konpetools.core.api.PresentationApi
import app.konpeto.konpetools.core.api.PresentationHTTP
import app.konpeto.konpetools.core.api.PresentationHTTPRequest
import app.konpeto.konpetools.core.api.PresentationHTTPParse
import app.konpeto.konpetools.core.api.PresentationHTTPReply
import app.konpeto.konpetools.core.api.PresentationItem
import app.konpeto.konpetools.core.api.PresentationItemKind
import app.konpeto.konpetools.core.api.PresentationJSON
import app.konpeto.konpetools.core.api.PresentationReplyBody
import app.konpeto.konpetools.core.api.PresentationRole
import app.konpeto.konpetools.core.api.PresentationShareState
import app.konpeto.konpetools.core.api.PresentationSubtitleFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * HTTP プロトコル層の解析・シリアライズ検査（P2-A R1）。
 * 「認可前 1 パケットでリモートからクラッシュさせない」境界（Content-Length 不正）と
 * 応答 byte 契約（ヘッダ順・SSE フレーミング）を固定する。
 */
class PresentationHTTPParseTests {
    private fun parse(text: String, peer: String = "127.0.0.1"): PresentationHTTPParse =
        PresentationHTTP.parseRequest(text.encodeToByteArray(), text.encodeToByteArray().size, peer)

    // MARK: - リクエスト解析

    @Test
    fun simpleGetWithQueryAndHeaders() {
        val raw = "GET /api/d/events?t=ABC&x= HTTP/1.1\r\nhost: localhost:8787\r\nCookie: rt_d=xyz; a=1\r\n\r\n"
        val parsed = parse(raw)
        assertIs<PresentationHTTPParse.Request>(parsed)
        val req = parsed.request
        assertEquals("GET", req.method)
        assertEquals("/api/d/events", req.path)
        assertEquals("ABC", req.queryValue("t"))
        assertEquals("", req.queryValue("x"))
        assertEquals("localhost:8787", req.header("host"))
        assertEquals("localhost:8787", req.header("HOST")) // 大小無視
        assertEquals("xyz", PresentationHTTP.cookieValue(req, "rt_d"))
        assertEquals("1", PresentationHTTP.cookieValue(req, "a"))
        assertNull(PresentationHTTP.cookieValue(req, "rt_h"))
        assertEquals(0, req.body.size)
    }

    @Test
    fun headerValueSpacesAndTabsTrimmed() {
        // Swift の trim は CharacterSet.whitespaces（スペース・タブのみ）と同じ挙動か
        val raw = "GET / HTTP/1.1\r\nx-rt-token: \t  TOK  \t\r\nempty:\r\n\r\n"
        val parsed = parse(raw)
        assertIs<PresentationHTTPParse.Request>(parsed)
        assertEquals("TOK", parsed.request.header("x-rt-token"))
        assertEquals("", parsed.request.header("empty"))
    }

    @Test
    fun methodUppercasedPathPercentDecoded() {
        val parsed = parse("get /p/%E3%82%A4t HTTP/1.1\r\n\r\n")
        assertIs<PresentationHTTPParse.Request>(parsed)
        assertEquals("GET", parsed.request.method)
        assertEquals("/p/イt", parsed.request.path)
    }

    @Test
    fun percentDecodedUtf8Path() {
        // %E2%82%A4 = 「イ」の UTF-8。正常デコードの確認
        val parsed = parse("GET /%E3%82%A4 HTTP/1.1\r\n\r\n")
        assertIs<PresentationHTTPParse.Request>(parsed)
        assertEquals("/イ", parsed.request.path)
    }

    @Test
    fun brokenPercentSequenceFallsBackToRawPath() {
        // 不正 % 列（removingPercentEncoding が null）は生パスへフォールバック（Swift と同じ）
        val parsed = parse("GET /d/%zz HTTP/1.1\r\n\r\n")
        assertIs<PresentationHTTPParse.Request>(parsed)
        assertEquals("/d/%zz", parsed.request.path)
    }

    @Test
    fun needMoreUntilHeadAndBodyComplete() {
        assertTrue(parse("GET / HTT") is PresentationHTTPParse.NeedMore)
        assertTrue(parse("GET / HTTP/1.1\r\ncontent-length: 5\r\n\r\nab") is PresentationHTTPParse.NeedMore)
        val done = parse("GET / HTTP/1.1\r\ncontent-length: 5\r\n\r\nabcde")
        assertIs<PresentationHTTPParse.Request>(done)
        assertEquals("abcde", done.request.body.decodeToString())
    }

    @Test
    fun malformedContentLengthRejectedBeforeSlice() {
        // 負・非数・Int.max・上限超は**本文スライス前に** Malformed（remote crash 防御・レビュー#1）
        for (bad in listOf("-1", "notanumber", "9223372036854775807", "${PresentationHTTP.SHARE_MAX_BODY + 1}")) {
            val raw = "POST /api/p/x/comments HTTP/1.1\r\ncontent-length: $bad\r\n\r\n" + "x".repeat(8)
            assertTrue(parse(raw) is PresentationHTTPParse.Malformed, "content-length: $bad は Malformed のはず")
        }
    }

    @Test
    fun malformedRequestLineRejected() {
        assertTrue(parse("GARBAGE\r\n\r\n") is PresentationHTTPParse.Malformed)
        assertTrue(parse("\r\n\r\n") is PresentationHTTPParse.Malformed)
    }

    @Test
    fun bodyAtShareMaxBoundaryAccepted() {
        val body = "x".repeat(PresentationHTTP.SHARE_MAX_BODY)
        val raw = "POST /api/m/subtitle HTTP/1.1\r\ncontent-length: ${PresentationHTTP.SHARE_MAX_BODY}\r\n\r\n$body"
        val parsed = parse(raw)
        assertIs<PresentationHTTPParse.Request>(parsed)
        assertEquals(PresentationHTTP.SHARE_MAX_BODY, parsed.request.body.size)
    }

    // MARK: - 応答シリアライズ（byte 契約）

    @Test
    fun responseHeaderOrderMatchesSwiftGolden() {
        // reply.headers → x-robots-tag → connection: close → content-length（Swift write() の実測順）
        val reply = PresentationHTTPReply(
            200,
            listOf("content-type" to "application/json"),
            PresentationReplyBody.Bytes("{}".encodeToByteArray()),
        )
        val bytes = PresentationHTTP.responseBytes(reply, "GET").decodeToString()
        assertEquals("HTTP/1.1 200 OK\r\ncontent-type: application/json\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 2\r\n\r\n{}", bytes)
    }

    @Test
    fun headMethodOmitsBody() {
        val reply = PresentationHTTPReply(
            404,
            listOf("content-type" to "text/plain; charset=UTF-8"),
            PresentationReplyBody.Bytes(PresentationApi.NOT_FOUND_BODY.encodeToByteArray()),
        )
        val asHead = PresentationHTTP.responseBytes(reply, "HEAD").decodeToString()
        assertEquals(
            "HTTP/1.1 404 Not Found\r\ncontent-type: text/plain; charset=UTF-8\r\nx-robots-tag: noindex, nofollow\r\nconnection: close\r\ncontent-length: 34\r\n\r\n",
            asHead,
        )
    }

    @Test
    fun sseHeadHasNoContentLength() {
        val reply = PresentationHTTPReply(
            200,
            listOf(
                "content-type" to "text/event-stream; charset=utf-8",
                "cache-control" to "no-cache, no-transform",
                "x-accel-buffering" to "no",
            ),
            PresentationReplyBody.Sse(PresentationRole.DISPLAY, ByteArray(0)),
        )
        assertEquals(PresentationLTGoldens.SSE_HEAD, PresentationHTTP.sseHeadBytes(reply).decodeToString())
    }

    @Test
    fun reject400Bytes() {
        // 400 は書き出し経路が違うので x-robots-tag が**付かない**（Swift reject() byte 再現）
        assertEquals(
            "HTTP/1.1 400 Bad Request\r\ncontent-length: 0\r\nconnection: close\r\n\r\n",
            PresentationHTTP.REJECT_400.decodeToString(),
        )
    }

    @Test
    fun statusReasonsCoverUsedCodes() {
        assertEquals("OK", PresentationHTTP.statusReason(200))
        assertEquals("Created", PresentationHTTP.statusReason(201))
        assertEquals("Found", PresentationHTTP.statusReason(302))
        assertEquals("Not Found", PresentationHTTP.statusReason(404))
        assertEquals("Conflict", PresentationHTTP.statusReason(409))
        assertEquals("Unprocessable Entity", PresentationHTTP.statusReason(422))
        assertEquals("Too Many Requests", PresentationHTTP.statusReason(429))
        assertEquals("Not Implemented", PresentationHTTP.statusReason(501))
        assertEquals("", PresentationHTTP.statusReason(599))
    }

    // MARK: - SSE フレーミング

    @Test
    fun frameBytesIncludesIdExceptSeqZeroRelay() {
        val item = ltGoldenComment()
        val framed = PresentationHTTP.frameBytes(
            PresentationFrame(seq = 1, event = PresentationEvent.ITEM, data = PresentationFrameData.Item(item)),
        ).decodeToString()
        assertEquals(PresentationLTGoldens.SSE_FRAME_ITEM_COMMENT, framed)

        // seq 0（relay）は id: を出さない（last-event-id を汚さない）
        val relay = PresentationFrame(
            seq = 0,
            event = PresentationEvent.SUBTITLE,
            data = PresentationFrameData.Subtitle(PresentationSubtitleFrame(text = "ひ", isFinal = false)),
        )
        val relayBytes = PresentationHTTP.frameBytes(relay).decodeToString()
        assertFalse(relayBytes.startsWith("id:"))
        assertTrue(relayBytes.startsWith("event: subtitle\ndata: "))
    }

    @Test
    fun heartbeatFrameUsesEventLine() {
        // `: hb` コメントではなく **event: hb**（EventSource の watchdog 対策・kb-presentation §2）
        assertEquals("event: hb\ndata: {}\n\n", PresentationHTTP.HEARTBEAT.decodeToString())
    }

    // MARK: - 配信範囲（delivers）

    private fun frame(event: String, data: PresentationFrameData, seq: Long = 5) =
        PresentationFrame(seq = seq, event = event, data = data)

    private val subtitleFrame = frame(
        PresentationEvent.SUBTITLE,
        PresentationFrameData.Subtitle(PresentationSubtitleFrame(text = "ひ", isFinal = false)),
    )
    private val shareFrame = frame(
        PresentationEvent.SHARE,
        PresentationFrameData.Share(ltGoldenSession().share),
    )
    private val topicsFrame = frame(PresentationEvent.TOPICS, PresentationFrameData.Topics(ltGoldenSession().topics))
    private val itemCommentFrame = frame(PresentationEvent.ITEM, PresentationFrameData.Item(ltGoldenComment()))
    private val itemQuestionFrame = frame(PresentationEvent.ITEM, PresentationFrameData.Item(ltGoldenQuestion()))
    private val controlFrame = frame(
        PresentationEvent.CONTROL,
        PresentationFrameData.Control(PresentationControl(paused = true, clap = false, subtitles = true)),
    )

    @Test
    fun subtitleOnlyToDisplay() {
        for (role in PresentationRole.entries) {
            assertEquals(role == PresentationRole.DISPLAY, PresentationHTTP.delivers(role, subtitleFrame), role.rawValue)
        }
    }

    @Test
    fun shareNotToParticipant() {
        for (role in PresentationRole.entries) {
            assertEquals(role != PresentationRole.PARTICIPANT, PresentationHTTP.delivers(role, shareFrame), role.rawValue)
        }
    }

    @Test
    fun topicsNotToDisplay() {
        assertFalse(PresentationHTTP.delivers(PresentationRole.DISPLAY, topicsFrame))
        assertTrue(PresentationHTTP.delivers(PresentationRole.HOST, topicsFrame))
    }

    @Test
    fun displayOnlyReceivesCommentsAmongItems() {
        assertTrue(PresentationHTTP.delivers(PresentationRole.DISPLAY, itemCommentFrame))
        assertFalse(PresentationHTTP.delivers(PresentationRole.DISPLAY, itemQuestionFrame))
        assertTrue(PresentationHTTP.delivers(PresentationRole.HOST, itemQuestionFrame))
    }

    @Test
    fun signalFlowsToTheOtherSideOnly() {
        // from=participant → host/mic/display は受ける・participant 自身は受けない
        fun signal(from: String) = frame(
            PresentationEvent.SIGNAL,
            PresentationFrameData.Json(
                PresentationJSON.Obj(mapOf("from" to PresentationJSON.Str(from))),
            ),
        )
        val fromP = signal("participant")
        assertFalse(PresentationHTTP.delivers(PresentationRole.PARTICIPANT, fromP))
        assertTrue(PresentationHTTP.delivers(PresentationRole.HOST, fromP))
        assertTrue(PresentationHTTP.delivers(PresentationRole.DISPLAY, fromP))
        // from が無い/壊れ signal は誰も受け取らない（安全側）
        assertFalse(PresentationHTTP.delivers(PresentationRole.HOST, frame(PresentationEvent.SIGNAL, PresentationFrameData.Clear)))
    }

    // MARK: - 定数時間比較・IP 判定

    @Test
    fun constantTimeEqualsBasics() {
        assertTrue(PresentationHTTP.constantTimeEquals("abc", "abc"))
        assertFalse(PresentationHTTP.constantTimeEquals("abc", "abd"))
        assertFalse(PresentationHTTP.constantTimeEquals("abc", "abcd"))
        assertFalse(PresentationHTTP.constantTimeEquals("", "a"))
        assertTrue(PresentationHTTP.constantTimeEquals("", ""))
    }

    @Test
    fun loopbackAndTailscaleRanges() {
        assertTrue(PresentationHTTP.isLoopback("127.0.0.1"))
        assertTrue(PresentationHTTP.isLoopback("127.5.5.5"))
        assertTrue(PresentationHTTP.isLoopback("::1"))
        assertFalse(PresentationHTTP.isLoopback("100.64.0.1"))
        assertTrue(PresentationHTTP.isTailscaleCGNAT("100.64.0.1"))
        assertTrue(PresentationHTTP.isTailscaleCGNAT("100.127.255.255"))
        assertFalse(PresentationHTTP.isTailscaleCGNAT("100.63.0.1"))
        assertFalse(PresentationHTTP.isTailscaleCGNAT("100.128.0.1"))
        assertFalse(PresentationHTTP.isTailscaleCGNAT("10.64.0.1"))
    }

    @Test
    fun clientIpTrustsXffOnlyFromTrustedPeers() {
        fun req(peer: String, xff: String?) = PresentationHTTPRequest(
            method = "GET",
            path = "/",
            query = emptyMap(),
            headers = if (xff != null) mapOf("x-forwarded-for" to xff) else emptyMap(),
            body = ByteArray(0),
            peerIP = peer,
        )
        // loopback からの XFF は先頭採用
        assertEquals("203.0.113.7", PresentationHTTP.clientIP(req("127.0.0.1", "203.0.113.7, 100.64.0.1")))
        // Tailscale CGNAT 経由（Funnel）も信頼
        assertEquals("203.0.113.7", PresentationHTTP.clientIP(req("100.64.0.1", "203.0.113.7")))
        // LAN 直下からの XFF は信頼しない（なりすまし防止）
        assertEquals("192.168.1.5", PresentationHTTP.clientIP(req("192.168.1.5", "8.8.8.8")))
        // peer unknown（IP 解決失敗）は XFF を拾う（Swift と同じ保守側）
        assertEquals("8.8.8.8", PresentationHTTP.clientIP(req("unknown", "8.8.8.8")))
        assertEquals("192.168.1.5", PresentationHTTP.clientIP(req("192.168.1.5", null)))
    }

    @Test
    fun itemKindHiddenEncodingGoldenSanity() {
        // golden ファイルの由来確認（hidden=true の question だけ "hidden" が出る）
        val q = PresentationItem(
            id = "q_x", seq = 9, kind = PresentationItemKind.QUESTION,
            text = "t", nickname = "n", createdAt = 1, hidden = true,
        )
        assertTrue(app.konpeto.konpetools.core.api.PresentationJSONEncode.encode(q).contains("\"hidden\":true"))
        assertFalse(
            app.konpeto.konpetools.core.api.PresentationJSONEncode.encode(q.copy(hidden = null)).contains("hidden"),
        )
        assertEquals("off", PresentationShareState.OFF.rawValue)
    }
}
