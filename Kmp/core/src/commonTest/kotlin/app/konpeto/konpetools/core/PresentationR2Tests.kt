package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationApi
import app.konpeto.konpetools.core.api.PresentationEvent
import app.konpeto.konpetools.core.api.PresentationFrame
import app.konpeto.konpetools.core.api.PresentationHTTP
import app.konpeto.konpetools.core.api.PresentationHTTPRequest
import app.konpeto.konpetools.core.api.PresentationHTTPReply
import app.konpeto.konpetools.core.api.PresentationItemKind
import app.konpeto.konpetools.core.api.PresentationJSONEncode
import app.konpeto.konpetools.core.api.PresentationLimits
import app.konpeto.konpetools.core.api.PresentationReplyBody
import app.konpeto.konpetools.core.api.PresentationRole
import app.konpeto.konpetools.core.api.PresentationShareState
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationStaticProvider
import app.konpeto.konpetools.core.api.exportStamp
import app.konpeto.konpetools.core.api.parsePresentationJSON
import app.konpeto.konpetools.core.api.presentationQRSvg
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class R2FakeStatics : PresentationStaticProvider {
    override fun indexPage(): PresentationHTTPReply = PresentationHTTPReply(
        200, listOf("content-type" to "text/html; charset=utf-8"),
        PresentationReplyBody.Bytes("INDEX".encodeToByteArray()),
    )

    override fun asset(parts: List<String>): PresentationHTTPReply = PresentationHTTPReply(
        200, listOf("content-type" to "text/plain"),
        PresentationReplyBody.Bytes(("ASSET:" + parts.joinToString("/")).encodeToByteArray()),
    )
}

/**
 * R2: POST 書き込み系の検査（Swift `Sources/PresentationAPI.swift` の実測応答を golden に固定）。
 * 文言・ステータス・ヘッダ順は check-api の byte 契約そのもの（429/422/409 の本文は Swift ソース由来）。
 */
class PresentationR2Tests {
    private val state = ltGoldenState()
    private val api = PresentationApi(state, port = 8791, statics = R2FakeStatics())

    private val hostHeaders = mapOf("x-rt-token" to LtGoldenTokens.H)
    private val displayHeaders = mapOf("x-rt-token" to LtGoldenTokens.D)
    private val participantHeaders = mapOf("x-rt-token" to LtGoldenTokens.P)
    private val micHeaders = mapOf("x-rt-token" to LtGoldenTokens.M)

    private fun req(
        method: String,
        path: String,
        query: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        body: String = "",
        peerIP: String = "127.0.0.1",
    ) = PresentationHTTPRequest(
        method = method,
        path = path,
        query = query,
        headers = headers,
        body = body.encodeToByteArray(),
        peerIP = peerIP,
    )

    private fun post(path: String, body: String, headers: Map<String, String> = hostHeaders, peerIP: String = "127.0.0.1") =
        api.route(req("POST", path, headers = headers, body = body, peerIP = peerIP))

    private fun bodyOf(reply: PresentationHTTPReply): String =
        (reply.body as PresentationReplyBody.Bytes).bytes.decodeToString()

    /** POST 経路の完全 byte 列（ヘッダ順契約の確認用・Swift write() と同じ組み立て）。 */
    private fun fullBytes(reply: PresentationHTTPReply): String =
        PresentationHTTP.responseBytes(reply, "POST").decodeToString()

    // MARK: - 参加者: comments / questions

    @Test
    fun postCommentReturns201WithIdAndAppendsItem() {
        val reply = post("/api/p/${LtGoldenTokens.P}/comments", "{\"text\":\"こんにちは\",\"nickname\":\"あだ名\"}", participantHeaders)
        assertEquals(201, reply.status)
        val body = bodyOf(reply)
        assertTrue(body.startsWith("{\"ok\":true,\"id\":\"c_"), "id の形: $body")
        assertTrue(body.endsWith("\"}"))
        val item = state.session.items.last()
        assertEquals(PresentationItemKind.COMMENT, item.kind)
        assertEquals("こんにちは", item.text)
        assertEquals("あだ名", item.nickname)
        // ring に載って seq が進む（golden seq=2 → 3）
        assertEquals(3L, state.session.seq)
    }

    @Test
    fun postQuestionReturns201() {
        val reply = post("/api/p/${LtGoldenTokens.P}/questions", "{\"text\":\"質問です\"}", participantHeaders)
        assertEquals(201, reply.status)
        assertEquals(PresentationItemKind.QUESTION, state.session.items.last().kind)
    }

    @Test
    fun postCommentBadJsonIs422ExactBytes() {
        val reply = post("/api/p/${LtGoldenTokens.P}/comments", "not-json", participantHeaders)
        assertEquals(422, reply.status)
        assertEquals("{\"error\":\"JSON で送って\"}", bodyOf(reply))
        // ヘッダ順 byte 契約: reply.headers → x-robots-tag → connection → content-length
        val bytes = fullBytes(reply)
        val expected = "HTTP/1.1 422 Unprocessable Entity\r\ncontent-type: application/json\r\n" +
            "x-robots-tag: noindex, nofollow\r\nconnection: close\r\n" +
            "content-length: ${"{\"error\":\"JSON で送って\"}".encodeToByteArray().size}\r\n\r\n" +
            "{\"error\":\"JSON で送って\"}"
        assertEquals(expected, bytes)
    }

    @Test
    fun postCommentValidationMessagesMatchSwift() {
        // field 名は Swift と同じ "comment"（PresentationValidate.comment の line() 第 2 引数）
        assertEquals("{\"error\":\"comment は空にできない\"}", bodyOf(post("/api/p/${LtGoldenTokens.P}/comments", "{\"text\":\"\"}", participantHeaders)))
        val tooLong = "あ".repeat(PresentationLimits.COMMENT + 1)
        val ng = bodyOf(post("/api/p/${LtGoldenTokens.P}/comments", "{\"text\":\"$tooLong\"}", participantHeaders))
        assertEquals("{\"error\":\"comment は ${PresentationLimits.COMMENT} 字まで（現在 ${PresentationLimits.COMMENT + 1} 字）\"}", ng)
        assertEquals("{\"error\":\"nickname は文字列で\"}", bodyOf(post("/api/p/${LtGoldenTokens.P}/comments", "{\"text\":\"ok\",\"nickname\":3}", participantHeaders)))
    }

    @Test
    fun postCommentWrongRoleIs404Identical() {
        // 参加者コメント経路にマイク/上映トークンを流用できない（path トークン一致の参加者だけ）。
        // path に参加者トークンがあれば x-rt-token が別ロールでも path 側で通る（TS/Swift と同じ解決順）ため、
        // 「流用不可」は path トークン側で見る（/api/p/<D>/… は 404 同型）
        val reply = post("/api/p/${LtGoldenTokens.D}/comments", "{\"text\":\"x\"}", emptyMap())
        assertEquals(404, reply.status)
        assertEquals("このページはありません\n", bodyOf(reply))
    }

    // MARK: - レート制限（直近 60 秒・TS/Swift と同じ形）

    @Test
    fun rateLimit429ExactBytesAndResetsAfterWindow() {
        val st = ltGoldenState()
        var clock = 1_000L
        st.now = { clock }
        val limited = PresentationApi(st, 8791, R2FakeStatics(), ratePerMin = 2)
        val path = "/api/p/${LtGoldenTokens.P}/comments"
        assertEquals(201, limited.route(req("POST", path, headers = participantHeaders, body = "{\"text\":\"1\"}")).status)
        assertEquals(201, limited.route(req("POST", path, headers = participantHeaders, body = "{\"text\":\"2\"}")).status)
        val ng = limited.route(req("POST", path, headers = participantHeaders, body = "{\"text\":\"3\"}"))
        assertEquals(429, ng.status)
        assertEquals("{\"error\":\"少し置いてからどうぞ\"}", bodyOf(ng))
        // 60 秒経つと空く（境界: nowMs - t < 60_000）
        clock = 61_000L
        assertEquals(201, limited.route(req("POST", path, headers = participantHeaders, body = "{\"text\":\"4\"}")).status)
    }

    @Test
    fun rateLimitUsesXffBucketWhenPeerIsLoopback() {
        val st = ltGoldenState()
        st.now = { 5_000L }
        val limited = PresentationApi(st, 8791, R2FakeStatics(), ratePerMin = 2)
        val path = "/api/p/${LtGoldenTokens.P}/comments"
        val a = mapOf("x-forwarded-for" to "9.9.9.9")
        assertEquals(201, limited.route(req("POST", path, headers = participantHeaders + a, body = "{\"text\":\"1\"}")).status)
        assertEquals(201, limited.route(req("POST", path, headers = participantHeaders + a, body = "{\"text\":\"2\"}")).status)
        assertEquals(429, limited.route(req("POST", path, headers = participantHeaders + a, body = "{\"text\":\"3\"}")).status)
        // 別 IP は別バケット
        val b = mapOf("x-forwarded-for" to "8.8.8.8")
        assertEquals(201, limited.route(req("POST", path, headers = participantHeaders + b, body = "{\"text\":\"3\"}")).status)
    }

    @Test
    fun subtitleHasSeparateBucketFromComments() {
        val st = ltGoldenState()
        st.now = { 5_000L }
        val limited = PresentationApi(st, 8791, R2FakeStatics(), ratePerMin = 1, subtitleRatePerMin = 240)
        val cPath = "/api/p/${LtGoldenTokens.P}/comments"
        assertEquals(201, limited.route(req("POST", cPath, headers = participantHeaders, body = "{\"text\":\"1\"}")).status)
        assertEquals(429, limited.route(req("POST", cPath, headers = participantHeaders, body = "{\"text\":\"2\"}")).status)
        val sub = limited.route(req("POST", "/api/m/subtitle", headers = micHeaders, body = "{\"text\":\"字幕\"}"))
        assertEquals(200, sub.status)
    }

    // MARK: - マイク: 字幕（P22）

    @Test
    fun subtitleRelaysFrameButNeverEntersRing() {
        val frames = mutableListOf<PresentationFrame>()
        val off = state.onFrame { frames.add(it) }
        val reply = post("/api/m/subtitle", "{\"text\":\"やあ\",\"final\":true}", micHeaders)
        off()
        assertEquals(200, reply.status)
        assertEquals("{\"ok\":true,\"relayed\":true}", bodyOf(reply))
        assertEquals(1, frames.size)
        val frame = frames[0]
        assertEquals(PresentationEvent.SUBTITLE, frame.event)
        assertEquals(0L, frame.seq) // relay は seq を積まない（last-event-id を汚さない）
        // ring は不変（snapshot/export にも出ない）。ring が空のまま = framesSince は null
        assertEquals(2L, state.session.seq)
        assertNull(state.framesSince(2L))
    }

    @Test
    fun subtitleMutedReturnsRelayedFalse() {
        state.setSubtitles(false)
        val frames = mutableListOf<PresentationFrame>()
        val off = state.onFrame { frames.add(it) }
        val reply = post("/api/m/subtitle", "{\"text\":\"どっかの字幕\"}", micHeaders)
        off()
        assertEquals("{\"ok\":true,\"relayed\":false}", bodyOf(reply))
        assertTrue(frames.isEmpty())
    }

    @Test
    fun subtitleWithoutMicTokenIs404Identical() {
        val reply = post("/api/m/subtitle", "{\"text\":\"x\"}", participantHeaders)
        assertEquals(404, reply.status)
        assertEquals("このページはありません\n", bodyOf(reply))
    }

    // MARK: - 司会: topics CRUD

    @Test
    fun postTopicReturns201AndEmitsTopicsFrame() {
        val reply = post("/api/h/topics", "{\"title\":\"第2議題\",\"detail\":\"詳細\"}")
        assertEquals(201, reply.status)
        val obj = parsePresentationJSON(bodyOf(reply))
        assertNotNull(obj)
        val topic = state.session.topics.last()
        assertEquals("第2議題", topic.title)
        assertEquals("詳細", topic.detail)
        assertTrue(topic.id.startsWith("t_"))
        // 追加は topics 全量を配信（Swift emitTopics）
        assertEquals(PresentationEvent.TOPICS, state.framesSince(2L)!!.last().event)
    }

    @Test
    fun postTopicNullDetailBecomesEmptyString() {
        post("/api/h/topics", "{\"title\":\"x\",\"detail\":null}")
        assertEquals("", state.session.topics.last().detail)
    }

    @Test
    fun postTopicMissingTitleIs422ExactBytes() {
        assertEquals("{\"error\":\"title は空にできない\"}", bodyOf(post("/api/h/topics", "{\"detail\":\"d\"}")))
    }

    @Test
    fun patchTopicUpdatesKnownAnd404sUnknown() {
        val ok = post("/api/h/topics", "{\"title\":\"元\"}")
        val obj = parsePresentationJSON(bodyOf(ok))
        val id = assertNotNull((obj as app.konpeto.konpetools.core.api.PresentationJSON.Obj).fields["id"]?.stringValue)
        val patched = api.route(req("PATCH", "/api/h/topics/$id", headers = hostHeaders, body = "{\"title\":\"変えた\"}"))
        assertEquals("{\"ok\":true}", bodyOf(patched))
        assertEquals("変えた", state.session.topics.last().title)
        val missing = api.route(req("PATCH", "/api/h/topics/t_nonexistent", headers = hostHeaders, body = "{\"title\":\"x\"}"))
        assertEquals(404, missing.status)
        assertEquals("{\"error\":\"議題が見つからない\"}", bodyOf(missing))
    }

    @Test
    fun deleteTopicKnownOkUnknown404() {
        val ok = api.route(req("DELETE", "/api/h/topics/t_a1b2c3d4e5f6", headers = hostHeaders))
        assertEquals("{\"ok\":true}", bodyOf(ok))
        assertTrue(state.session.topics.isEmpty())
        val missing = api.route(req("DELETE", "/api/h/topics/t_gone", headers = hostHeaders))
        assertEquals(404, missing.status)
        assertEquals("{\"error\":\"議題が見つからない\"}", bodyOf(missing))
    }

    // MARK: - 司会: onair / to-topic

    @Test
    fun onairKindNullReturnsToWaiting() {
        val reply = post("/api/h/onair", "{\"kind\":null}")
        assertEquals("{\"ok\":true}", bodyOf(reply))
        assertNull(state.session.onair)
    }

    @Test
    fun onairInvalidKindIs422ExactBytes() {
        assertEquals("{\"error\":\"kind は topic / question / toc / null\"}", bodyOf(post("/api/h/onair", "{\"kind\":\"slide\"}")))
    }

    @Test
    fun onairTocNeedsNoIdAndSetsRef() {
        val reply = post("/api/h/onair", "{\"kind\":\"toc\"}")
        assertEquals("{\"ok\":true}", bodyOf(reply))
        assertEquals("toc", state.session.onair?.id)
    }

    @Test
    fun onairUnknownTargetIs404AndMissingIdIs422() {
        val missing = post("/api/h/onair", "{\"kind\":\"topic\",\"id\":\"t_none\"}")
        assertEquals(404, missing.status)
        assertEquals("{\"error\":\"上映対象が見つからない\"}", bodyOf(missing))
        assertEquals("{\"error\":\"id が要る\"}", bodyOf(post("/api/h/onair", "{\"kind\":\"topic\"}")))
    }

    @Test
    fun questionToTopicCreatesTopicAnd404sUnknown() {
        val reply = api.route(req("POST", "/api/h/questions/q_a1b2c3d4e5f6/to-topic", headers = hostHeaders))
        assertEquals(201, reply.status)
        val topic = state.session.topics.last()
        assertEquals("質問がありますか", topic.title)
        // golden の質問は nickname="" なので出典を付けない（Swift の `nickname ? '出典: '+nickname : ''`）
        assertEquals("", topic.detail)
        val missing = api.route(req("POST", "/api/h/questions/q_nope/to-topic", headers = hostHeaders))
        assertEquals(404, missing.status)
        assertEquals("{\"error\":\"質問が見つからない\"}", bodyOf(missing))
    }

    // MARK: - 司会: control / theme / idle-note

    @Test
    fun controlPausedSubtitlesClapReturnControlJson() {
        assertEquals(PresentationJSONEncode.encode(state.setPaused(true)), bodyOf(post("/api/h/control", "{\"paused\":true}")))
        assertEquals(PresentationJSONEncode.encode(state.setSubtitles(false)), bodyOf(post("/api/h/control", "{\"subtitles\":false}")))
        assertEquals(PresentationJSONEncode.encode(state.setClap(true)), bodyOf(post("/api/h/control", "{\"clap\":true}")))
        assertTrue(state.session.control.clap)
    }

    @Test
    fun controlHideAndClearReturnOkTrue() {
        val hide = post("/api/h/control", "{\"hide\":\"c_a1b2c3d4e5f6\"}")
        assertEquals("{\"ok\":true}", bodyOf(hide))
        assertEquals(true, state.session.items.first { it.id == "c_a1b2c3d4e5f6" }.hidden)
        val frames = mutableListOf<PresentationFrame>()
        val off = state.onFrame { frames.add(it) }
        assertEquals("{\"ok\":true}", bodyOf(post("/api/h/control", "{\"clear\":true}")))
        off()
        assertEquals(PresentationEvent.CLEAR, frames.last().event)
    }

    @Test
    fun controlWithoutKnownKeyIs422ExactBytes() {
        assertEquals("{\"error\":\"paused / clap / hide / clear のいずれか\"}", bodyOf(post("/api/h/control", "{\"nope\":1}")))
    }

    @Test
    fun themeExactBytesAndValidation() {
        assertEquals("{\"theme\":\"dark\"}", bodyOf(post("/api/h/theme", "{\"theme\":\"dark\"}")))
        assertEquals("{\"theme\":\"light\"}", bodyOf(post("/api/h/theme", "{\"theme\":\"light\"}")))
        assertEquals("{\"error\":\"theme は dark / light\"}", bodyOf(post("/api/h/theme", "{\"theme\":\"auto\"}")))
    }

    @Test
    fun idleNoteExactBytes() {
        assertEquals("{\"idleNote\":\"もうすぐ始まります\"}", bodyOf(post("/api/h/idle-note", "{\"note\":\"もうすぐ始まります\"}")))
        assertEquals("もうすぐ始まります", state.session.idleNote)
    }

    // MARK: - export

    @Test
    fun exportIsPrettyAttachmentWithVersion1() {
        val reply = api.route(req("GET", "/api/h/export", headers = hostHeaders))
        assertEquals(200, reply.status)
        assertTrue(reply.headers.contains("content-type" to "application/json; charset=utf-8"))
        val disposition = reply.headers.first { it.first == "content-disposition" }.second
        assertTrue(
            Regex("attachment; filename=\"lt-system-\\d{4}-\\d{2}-\\d{2}T\\d{2}-\\d{2}-\\d{2}Z\\.json\"").matches(disposition),
            "disposition: $disposition",
        )
        val body = bodyOf(reply)
        // `JSON.stringify(…, null, 2)` と同じ 2 空格インデント
        assertTrue(body.contains("\n  \"version\": 1"), "pretty されていない: ${body.take(60)}")
        val top = parsePresentationJSON(body) as app.konpeto.konpetools.core.api.PresentationJSON.Obj
        assertEquals(1L, top.fields["version"]?.intValue)
    }

    @Test
    fun exportStampMatchesSwiftDateFormatter() {
        assertEquals("2026-12-26T09-10-11Z", exportStamp(1_798_276_211_000))
        assertEquals("2024-02-29T23-59-59Z", exportStamp(1_709_251_199_000)) // うるう日
        assertEquals("2000-01-01T00-00-00Z", exportStamp(946_684_800_000))
        assertEquals("1969-12-31T23-59-59Z", exportStamp(-1_000)) // 負 epoch も床除算で正しい
    }

    // MARK: - 画面共有（リレー）

    @Test
    fun shareStartValidKindSetsConnecting() {
        val reply = post("/api/h/share/start", "{\"kind\":\"screen\",\"label\":\"Keynote\"}")
        assertEquals(200, reply.status)
        assertEquals("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(state.session.share)}}", bodyOf(reply))
        assertEquals(PresentationShareState.CONNECTING, state.session.share.state)
        assertEquals("Keynote", state.session.share.label)
    }

    @Test
    fun shareStartInvalidKindIs422ExactBytes() {
        assertEquals("{\"error\":\"kind は screen / camera\"}", bodyOf(post("/api/h/share/start", "{\"kind\":\"desktop\"}")))
    }

    @Test
    fun shareStartBusy409UnlessResume() {
        post("/api/h/share/start", "{\"kind\":\"screen\"}")
        val busy = post("/api/h/share/start", "{\"kind\":\"camera\"}")
        assertEquals(409, busy.status)
        assertEquals("{\"error\":\"共有中です。やめてからもう一度\",\"share\":${PresentationJSONEncode.encode(state.session.share)}}", bodyOf(busy))
        val resumed = post("/api/h/share/start", "{\"kind\":\"camera\",\"resume\":true}")
        assertEquals(200, resumed.status)
    }

    @Test
    fun shareStopIsIdempotent() {
        val first = post("/api/h/share/stop", "{}")
        val second = post("/api/h/share/stop", "{}")
        // stopShare は updatedAt を now で更新するため OFF 定数とは byte 一致しない。
        // 契約は「off になる」「2 回目も 200 で同じ形」
        val body = bodyOf(first)
        assertEquals(200, first.status)
        assertTrue(body.startsWith("{\"ok\":true,\"share\":{\"state\":\"off\""), body)
        // updatedAt は各呼び出しで now が進むため、2 回同一 msec に落ちないことがある（実測 flaky）。
        // 冪等の契約は「形と状態が同じ」であって時計の値ではない → 该当前のみ揃えて比較する
        val mask = Regex("\"updatedAt\":\\d+")
        assertEquals(mask.replace(body, "\"updatedAt\":0"), mask.replace(bodyOf(second), "\"updatedAt\":0"))
    }

    @Test
    fun shareReportOnlyLiveOrErrorAndDiscardAfterOff() {
        assertEquals("{\"error\":\"state は live / error\"}", bodyOf(post("/api/d/share/report", "{\"state\":\"buffering\"}", displayHeaders)))
        // off のままでの報告は 409（黒枠の嘘を残さない）
        val afterOff = post("/api/d/share/report", "{\"state\":\"live\"}", displayHeaders)
        assertEquals(409, afterOff.status)
        assertEquals("{\"error\":\"共有は始まっていない\"}", bodyOf(afterOff))
        // 共有開始後なら live に進む
        post("/api/h/share/start", "{\"kind\":\"screen\"}")
        val live = post("/api/d/share/report", "{\"state\":\"live\"}", displayHeaders)
        assertEquals(200, live.status)
        assertEquals(PresentationShareState.LIVE, state.session.share.state)
    }

    @Test
    fun shareSignalValidRelaysFrameWithPeerDirection() {
        val frames = mutableListOf<PresentationFrame>()
        val off = state.onFrame { frames.add(it) }
        val ok = post("/api/h/share/signal", "{\"to\":\"display\",\"type\":\"offer\",\"sdp\":\"v=0\"}")
        off()
        assertEquals("{\"ok\":true}", bodyOf(ok))
        assertEquals(1, frames.size)
        // 透過 payload は from/type/存在するキーだけ。出力順はエンコーダの規約（キー整列・決定性）。
        // （Swift の辞書も順不同なので byte 一致の契約ではない。検査は jq フィールド突合）
        assertEquals("{\"from\":\"host\",\"sdp\":\"v=0\",\"type\":\"offer\"}", PresentationJSONEncode.encode((frames[0].data as app.konpeto.konpetools.core.api.PresentationFrameData.Json).value))
        assertEquals(0L, frames[0].seq)
    }

    @Test
    fun shareSignalRejectsWrongTypeOrWrongTo() {
        assertEquals("{\"error\":\"signal が不正\"}", bodyOf(post("/api/h/share/signal", "{\"to\":\"display\",\"type\":\"hold\"}")))
        assertEquals("{\"error\":\"signal が不正\"}", bodyOf(post("/api/h/share/signal", "{\"to\":\"host\",\"type\":\"offer\"}")))
        // 上映側は to=host が正
        assertEquals("{\"ok\":true}", bodyOf(post("/api/d/share/signal", "{\"to\":\"host\",\"type\":\"answer\"}", displayHeaders)))
    }

    // MARK: - QR（SVG）

    @Test
    fun qrSvgServedForDisplayAndHost() {
        for (path in listOf("/api/d/qr.svg", "/api/h/qr.svg")) {
            val token = if (path.startsWith("/api/d")) LtGoldenTokens.D else LtGoldenTokens.H
            val reply = api.route(req("GET", path, headers = mapOf("x-rt-token" to token)))
            assertEquals(200, reply.status, path)
            assertTrue(reply.headers.contains("content-type" to "image/svg+xml"), path)
            assertTrue(reply.headers.contains("cache-control" to "no-store"), path)
            val svg = bodyOf(reply)
            // 見た目は npm qrcode の margin:2 と揃え（viewBox = 模块数+4）
            assertTrue(svg.startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 "), path)
            assertTrue(svg.endsWith("</svg>"), path)
            assertTrue("<rect width=" in svg && "<path fill=\"#000000\" d=\"" in svg, path)
        }
    }

    @Test
    fun qrSvgAllowsQueryTokenLikeEventSource() {
        // `<img>` はヘッダを付けられない → ?t= を認める（check-api の実経路）
        val reply = api.route(req("GET", "/api/d/qr.svg", query = mapOf("t" to LtGoldenTokens.D)))
        assertEquals(200, reply.status)
    }

    @Test
    fun qrMatrixIsDeterministicAndEmbedsParticipantUrl() {
        val url = "http://127.0.0.1:8791/p/${LtGoldenTokens.P}"
        val svg1 = assertNotNull(presentationQRSvg(url))
        val svg2 = assertNotNull(presentationQRSvg(url))
        assertEquals(svg1, svg2) // 同じ入力 → 同じ行列（CIQRCodeGenerator は決定的）
    }

    // MARK: - 404 同型（書き込みルートも例外なし）

    @Test
    fun writeRoutesWithWrongTokenAre404Identical() {
        for (path in listOf("/api/h/topics", "/api/h/onair", "/api/h/export", "/api/h/share/stop")) {
            val method = if (path == "/api/h/export") "GET" else "POST"
            val reply = api.route(req(method, path, headers = mapOf("x-rt-token" to "XXXXXXXXXXXXXXXXXXXX99"), body = "{}"))
            assertEquals(404, reply.status, path)
            assertEquals("このページはありません\n", bodyOf(reply), path)
        }
    }
}
