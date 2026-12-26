package app.konpeto.konpetools.core.api

// ルーティングと API ハンドラ（Swift `Sources/PresentationAPI.swift` の 1:1 ポート・R1 は読み取り系 + SSE）。
// **不一致はすべて 404 同型**（403/401 は「セッションが存在する」を漏らす — kb-presentation §1）。
// 全ハンドラはサーバのシリアルスレッド（`HttpServerEngine` のサーバスレッド）だけで実行される。
// POST 書き込み系（comments/questions/topics/onair/control/theme/idle-note/subtitle/share/export）は
// **P2-A R2 の実装**（現ラウンドは 404 同型で応答し、認可の形だけ先に同じ顔にしておく）。

/**
 * ページ/静的ファイルの提供者（**shell 側実装** — ファイルsystemを触る層はここに置かない）。
 * Web 資産が無い環境（素の kexe 起動など）は 501 を返す実装を入れる（Swift `missingBuild()` 相当）。
 */
interface PresentationStaticProvider {
    /** `/p/<t>` `/m/<t>` `/d` `/h` などが返す index.html 応答。 */
    fun indexPage(): PresentationHTTPReply

    /** `assets/...` の静的ファイル（[parts] は先頭に "assets" を含むパス分割）。`..` 脱出は実装側で弾く。 */
    fun asset(parts: List<String>): PresentationHTTPReply
}

/**
 * ルータ + 読み取り API（state JSON・onair 射影・urls・SSE・Cookie 昇格・404 同型）。
 * [state] への書き込みはしない（R1）。R2 で POST ハンドラを増やす場所でもある
 * （PresentationState を触る全経路がサーバスレッドに直列化される前提で動く）。
 */
class PresentationApi(
    val state: PresentationState,
    val port: Int,
    private val statics: PresentationStaticProvider,
) {
    companion object {
        /** healthz body。Swift は "ok konpetools (swift)\n" — Kotlin は意図的に (kotlin) にする
         *（check-api の契約は "konpetools" を含むこと。実装の区別が欲しいので正直に書く）。 */
        const val HEALTHZ_BODY: String = "ok konpetools (kotlin)\n"

        /** robots.txt body（Swift byte 一致）。 */
        const val ROBOTS_BODY: String = "User-agent: *\nDisallow: /\n"

        /** 404 同型の**唯一の出所**（文言・ステータスはセッション存在漏洩防御と検査の byte 契約なので増やさない）。 */
        const val NOT_FOUND_BODY: String = "このページはありません\n"

        /** Cookie に昇格するのは display / host のみ。参加者とマイクは URL トークンのまま。 */
        private val COOKIE_NAME: Map<PresentationRole, String> = mapOf(
            PresentationRole.DISPLAY to "rt_d",
            PresentationRole.HOST to "rt_h",
        )
    }

    /**
     * リクエストをルーティングする（入口）。[PresentationHTTP.responseBytes] / [PresentationHTTP.sseHeadBytes]
     * が応答を byte 列化する。HEAD は「ヘッダだけ」同じルートを打つ（Swift と同じ）。
     */
    fun route(req: PresentationHTTPRequest): PresentationHTTPReply {
        val method = if (req.method == "HEAD") "GET" else req.method
        val parts = req.path.split("/").filter { it.isNotEmpty() }
        val head = parts.firstOrNull()
        if (head == "healthz" && parts.size == 1 && method == "GET") return text(HEALTHZ_BODY)
        if (head == "robots.txt" && parts.size == 1 && method == "GET") return text(ROBOTS_BODY)
        if (head == "api" && parts.size >= 2) return apiRoute(req, method, parts)
        if (head == "assets" && method == "GET") return statics.asset(parts)
        return pageOrAsset(req, method, parts)
    }

    /** SSE broadcast 用の 1 関門（配信範囲内のときだけフレーム byte を返す・外は null）。 */
    fun broadcastBytesFor(role: PresentationRole, frame: PresentationFrame): ByteArray? =
        if (PresentationHTTP.delivers(role, frame)) PresentationHTTP.frameBytes(frame) else null

    /** 起動 banner / メニュー表示向けの 4 ロール URL（base はセッションの正。req が無い文脈でも作れる）。 */
    fun urlsForServe(): PresentationURLs = urlsOfBase(state.session.baseUrl)

    // MARK: - 3 画面（ページ）

    /** /p/<t> /m/<t> /d/<t> /h/<t> /d /h。それ以外は 404 同型（トップに導線を作らない）。 */
    private fun pageOrAsset(req: PresentationHTTPRequest, method: String, parts: List<String>): PresentationHTTPReply {
        if (method != "GET") return notFound()
        val head = parts.firstOrNull() ?: return notFound()
        return when {
            head == "p" && parts.size == 2 ->
                require(req, listOf(PresentationRole.PARTICIPANT), false, parts[1]) { statics.indexPage() }
            head == "m" && parts.size == 2 ->
                require(req, listOf(PresentationRole.MIC), false, parts[1]) { statics.indexPage() }
            head == "d" && parts.size == 2 ->
                // 開いた瞬間に Cookie へ昇格して URL からトークンを消す（画面共有・スクショ事故防止）
                require(req, listOf(PresentationRole.DISPLAY), false, parts[1]) { promote("rt_d", parts[1], "/d") }
            head == "h" && parts.size == 2 ->
                require(req, listOf(PresentationRole.HOST), false, parts[1]) { promote("rt_h", parts[1], "/h") }
            head == "d" && parts.size == 1 ->
                require(req, listOf(PresentationRole.DISPLAY), false, null) { statics.indexPage() }
            head == "h" && parts.size == 1 ->
                require(req, listOf(PresentationRole.HOST), false, null) { statics.indexPage() }
            else -> notFound()
        }
    }

    // MARK: - API

    private fun apiRoute(req: PresentationHTTPRequest, method: String, parts: List<String>): PresentationHTTPReply {
        val seg = parts.drop(1) // parts[0] == "api"
        return when (seg.firstOrNull()) {
            "p" -> participantAPI(req, method, seg)
            "m" -> micAPI(req, method, seg)
            "d" -> displayAPI(req, method, seg)
            "h" -> hostAPI(req, method, seg)
            else -> notFound()
        }
    }

    /** /api/p/:token/(comments|questions|onair)。R1 は onair（GET）だけ。 */
    private fun participantAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (seg.size != 3) return notFound()
        val token = seg[1]
        return require(req, listOf(PresentationRole.PARTICIPANT), false, token) { _ ->
            when {
                method == "GET" && seg[2] == "onair" -> json(PresentationJSONEncode.encode(state.padState()))
                // TODO(P2-A R2): POST comments / questions（rate limit + PresentationValidate + addItem）
                else -> notFound()
            }
        }
    }

    private fun micAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (method != "POST" || seg != listOf("m", "subtitle")) return notFound()
        // TODO(P2-A R2): POST /api/m/subtitle（relay 専用・状態に載せない。別バケット rate limit）
        return notFound()
    }

    private fun displayAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (seg == listOf("d", "state") && method == "GET") {
            return require(req, listOf(PresentationRole.DISPLAY), false, null) {
                json(PresentationJSONEncode.encode(state.displayState()))
            }
        }
        if (seg == listOf("d", "events") && method == "GET") {
            // EventSource はヘッダを付けられないので配信エンドポイントだけ `?t=` を認める
            return require(req, listOf(PresentationRole.DISPLAY), true, null) { role -> sseReply(req, role) }
        }
        if (seg == listOf("d", "qr.svg") && method == "GET") {
            return require(req, listOf(PresentationRole.DISPLAY), true, null) { qrNotImplemented() }
        }
        // TODO(P2-A R2): share/signal・share/report（上映側書き込み）
        return notFound()
    }

    private fun hostAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        // 可変セグメント（topics/questions の id 付きルート）。R1 は 404 同型（認可を含めても顔は同じ）
        if (seg.size == 3 && seg[1] == "topics" && (method == "PATCH" || method == "DELETE")) return notFound()
        if (seg.size == 4 && seg[1] == "questions" && seg[3] == "to-topic" && method == "POST") return notFound()
        if (seg == listOf("h", "state") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), false, null) {
                json(PresentationJSONEncode.encode(state.hostState()))
            }
        }
        if (seg == listOf("h", "events") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), true, null) { role -> sseReply(req, role) }
        }
        if (seg == listOf("h", "urls") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), false, null) { json(PresentationJSONEncode.encode(urlsOf(req))) }
        }
        if (seg == listOf("h", "qr.svg") && method == "GET") {
            // 司会用 QR: /api/d/qr.svg を引くと司会が上映トークンを持つことになり認可の分離が崩れる
            return require(req, listOf(PresentationRole.HOST), true, null) { qrNotImplemented() }
        }
        // TODO(P2-A R2): topics POST/PATCH/DELETE・onair・control・theme・idle-note・export・share/*
        return notFound()
    }

    // MARK: - 認可（不一致は全部 404 同型）

    /** TS `roleFromRequest` の 1:1: Cookie → x-rt-token / (?t=) → path のトークン。 */
    private fun roleFrom(
        req: PresentationHTTPRequest,
        roles: List<PresentationRole>,
        allowQuery: Boolean,
        pathToken: String?,
    ): PresentationRole? {
        for (role in roles) {
            if (role == PresentationRole.PARTICIPANT || role == PresentationRole.MIC) continue
            val name = COOKIE_NAME[role] ?: continue
            val value = PresentationHTTP.cookieValue(req, name) ?: continue
            if (roleOf(value) == role) return role // 昇格済み Cookie を優先
        }
        val direct = req.header("x-rt-token") ?: if (allowQuery) req.queryValue("t") else null
        roleOf(direct)?.let { if (it in roles) return it }
        roleOf(pathToken)?.let { if (it in roles) return it }
        return null
    }

    /** トークン → ロール。4 ロール全部と突き合わせ、形（22 字 base64url）で先に落とす。 */
    private fun roleOf(token: String?): PresentationRole? {
        if (!PresentationRandom.isTokenShape(token) || token == null) return null
        val t = state.session.tokens
        if (PresentationHTTP.constantTimeEquals(token, t.p)) return PresentationRole.PARTICIPANT
        if (PresentationHTTP.constantTimeEquals(token, t.d)) return PresentationRole.DISPLAY
        if (PresentationHTTP.constantTimeEquals(token, t.h)) return PresentationRole.HOST
        if (PresentationHTTP.constantTimeEquals(token, t.m)) return PresentationRole.MIC
        return null
    }

    /** 認可のゲート。[on] は認可済みロールを受けるハンドラ。 */
    private inline fun require(
        req: PresentationHTTPRequest,
        roles: List<PresentationRole>,
        allowQuery: Boolean,
        token: String?,
        on: (PresentationRole) -> PresentationHTTPReply,
    ): PresentationHTTPReply {
        val role = roleFrom(req, roles, allowQuery, token) ?: return notFound()
        return on(role)
    }

    // MARK: - 応答の定型（同じ文言とステータスを 1 箇所に寄せる）

    private fun json(body: String, status: Int = 200) = PresentationHTTPReply(
        status, listOf("content-type" to "application/json"),
        PresentationReplyBody.Bytes(body.encodeToByteArray()),
    )

    private fun text(body: String) = PresentationHTTPReply(
        200, listOf("content-type" to "text/plain; charset=UTF-8"),
        PresentationReplyBody.Bytes(body.encodeToByteArray()),
    )

    private fun notFound() = PresentationHTTPReply(
        404, listOf("content-type" to "text/plain; charset=UTF-8"),
        PresentationReplyBody.Bytes(NOT_FOUND_BODY.encodeToByteArray()),
    )

    /** QR（SVG）生成はまだ無い（CoreImage 相当は R3 の移植）。**失敗時と同一の 501 顔**で出す。 */
    private fun qrNotImplemented(): PresentationHTTPReply =
        json("""{"error":"QR を生成できない"}""", status = 501)

    /// `/d/<t>` → Cookie 昇格 + /d へ 302。http で運用するので Secure は付けない（Swift と同じ判断）。
    private fun promote(cookie: String, token: String, location: String) = PresentationHTTPReply(
        302,
        listOf(
            "location" to location,
            "set-cookie" to "$cookie=$token; Path=/; HttpOnly; SameSite=Lax",
        ),
        PresentationReplyBody.Bytes(ByteArray(0)),
    )

    // MARK: - SSE

    /** SSE 応答（圧縮しない・content-length 無し）。初期フレームは since 再生か snapshot。 */
    private fun sseReply(req: PresentationHTTPRequest, role: PresentationRole): PresentationHTTPReply {
        // `last-event-id` ヘッダ（EventSource 自動）または `?since=`（curl 検査用）。小数/非数は snapshot 行き
        val raw = req.header("last-event-id") ?: req.queryValue("since")
        val since = raw?.toLongOrNull()
        val replay = since?.let { state.framesSince(it) }
        val initial: ByteArray = if (replay != null) {
            var out = ByteArray(0)
            for (frame in replay) {
                if (PresentationHTTP.delivers(role, frame)) out += PresentationHTTP.frameBytes(frame)
            }
            out
        } else {
            // 初フレームは常に snapshot。過去コメントを再流ししない（F5 直後の弾幕嵐を防ぐ）
            val snapshot = PresentationFrame(
                seq = state.session.seq,
                event = PresentationEvent.SNAPSHOT,
                data = if (role == PresentationRole.HOST) {
                    PresentationFrameData.HostState(state.hostState())
                } else {
                    PresentationFrameData.DisplayState(state.displayState())
                },
            )
            PresentationHTTP.frameBytes(snapshot)
        }
        return PresentationHTTPReply(
            200,
            listOf(
                "content-type" to "text/event-stream; charset=utf-8",
                "cache-control" to "no-cache, no-transform",
                "x-accel-buffering" to "no",
            ),
            PresentationReplyBody.Sse(role, initial),
        )
    }

    // MARK: - URL

    /** QR に載る base。`--resume` でも「その回の base」が入っている。空のときだけリクエストの origin に落ちる。 */
    private fun baseUrlOf(req: PresentationHTTPRequest): String {
        if (state.session.baseUrl.isNotEmpty()) return state.session.baseUrl
        val host = req.header("host")
        if (!host.isNullOrEmpty()) return "http://$host"
        return "http://localhost:$port"
    }

    private fun urlsOf(req: PresentationHTTPRequest): PresentationURLs = urlsOfBase(baseUrlOf(req))

    private fun urlsOfBase(base: String): PresentationURLs {
        val t = state.session.tokens
        return PresentationURLs(
            base = base,
            local = "http://127.0.0.1:$port",
            participant = "$base/p/${t.p}",
            display = "$base/d/${t.d}",
            host = "$base/h/${t.h}",
            mic = "$base/m/${t.m}",
        )
    }
}
