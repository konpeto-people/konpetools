package app.konpeto.konpetools.core.api

// ルーティングと API ハンドラ（Swift `Sources/PresentationAPI.swift` の 1:1 ポート・R2 で POST 書き込み系を追加）。
// **不一致はすべて 404 同型**（403/401 は「セッションが存在する」を漏らす — kb-presentation §1）。
// 全ハンドラはサーバのシリアルスレッド（`HttpServerEngine` のサーバスレッド）だけで実行される。
// R2 実装: comments/questions/subtitle POST・topics CRUD・onair・control・theme・idle-note・
// to-topic・export・share/start|signal|stop|report・QR（SVG）。

/**
 * ページ/静的ファイルの提供者（**shell 側実装** — ファイルシステムを触る層はここに置かない）。
 * Web 資産が無い環境（素の kexe 起動など）は 501 を返す実装を入れる（Swift `missingBuild()` 相当）。
 */
interface PresentationStaticProvider {
    /** `/p/<t>` `/m/<t>` `/d` `/h` などが返す index.html 応答。 */
    fun indexPage(): PresentationHTTPReply

    /** `assets/...` の静的ファイル（[parts] は先頭に "assets" を含むパス分割）。`..` 脱出は実装側で弾く。 */
    fun asset(parts: List<String>): PresentationHTTPReply
}

/**
 * ルータ + 全 API ハンドラ（読み取り・書き込み・SSE・Cookie 昇格・レート制限・404 同型）。
 * [PresentationState] への書き込みはすべてここの経路（= サーバスレッドに直列化される）。
 * [ratePerMin] / [subtitleRatePerMin] は直近 60 秒窓の上限（TS/Swift と同じ env 既定。shell が env から渡す）。
 */
class PresentationApi(
    val state: PresentationState,
    val port: Int,
    private val statics: PresentationStaticProvider,
    private val ratePerMin: Int = RATE_PER_MIN_DEFAULT,
    private val subtitleRatePerMin: Int = SUBTITLE_RATE_PER_MIN_DEFAULT,
) {
    companion object {
        /** healthz body。Swift は "ok konpetools (swift)\n" — Kotlin は意図的に (kotlin) にする
         *（check-api の契約は "konpetools" を含むこと。実装の区別が欲しいので正直に書く）。 */
        const val HEALTHZ_BODY: String = "ok konpetools (kotlin)\n"

        /** robots.txt body（Swift byte 一致）。 */
        const val ROBOTS_BODY: String = "User-agent: *\nDisallow: /\n"

        /** 404 同型の**唯一の出所**（文言・ステータスはセッション存在漏洩防御と検査の byte 契約なので増やさない）。 */
        const val NOT_FOUND_BODY: String = "このページはありません\n"

        /** 投稿レート制限の既定（10 件/分・TS/Swift `RATE_LIMIT_PER_MIN` と同じ）。 */
        const val RATE_PER_MIN_DEFAULT: Int = 10

        /** 字幕は 1/4 秒おき。投稿と同じ 10/分では即詰みなので別バケット（キーに ":sub" を付ける）。 */
        const val SUBTITLE_RATE_PER_MIN_DEFAULT: Int = 240

        /** Cookie に昇格するのは display / host のみ。参加者とマイクは URL トークンのまま。 */
        private val COOKIE_NAME: Map<PresentationRole, String> = mapOf(
            PresentationRole.DISPLAY to "rt_d",
            PresentationRole.HOST to "rt_h",
        )
    }

    /** レート制限バケット（キー = クライアント IP（字幕は `+":sub"`）→ 直近 60 秒の受付時刻）。Swift `rateHits` と同じ。 */
    private val rateHits = HashMap<String, MutableList<Long>>()

    /**
     * リクエストをルーティングする（入口）。[PresentationHTTP.responseBytes] / [PresentationHTTP.sseHeadBytes]
     * が応答を byte 列化する。HEAD は「ヘッダだけ」同じルートを打つ（Swift と同じ）。
     *
     * 分岐が正の `switch seg { case [……] where …… }` でなく条件チェーンなのは**言語事実**（D-29）:
     * Kotlin の subject 付き `when(seg)` は完全一致の等値しか書けず、正の配列 pattern
     * （`case ["h","topics",_]` のようなワイルドカード束縛）や branch 毎の method 条件（`where`）を
     * 1 つの subject に載せられない。よって「seg パターン × method」の複合 guard は条件チェーンに
     * なる。subject 無し `when{}` は if-else-if と意味もコンパイルも等値なので、`if`（hostAPI 等）と
     * `when{}`（[pageOrAsset]）の混在は書き方の違いだけで挙動差は無い。なお正自身もこの toolchain
     * （Swift 6.4.4）で配列リテラル pattern の `_` 束縛が構文エラーになり、可変セグメントは
     * 先行 `if` guard で解決している（S/PresentationAPI.swift:115-118・doc/kb-swift64.md）。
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

    /** /api/p/:token/(comments|questions|onair)。 */
    private fun participantAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (seg.size != 3) return notFound()
        val token = seg[1]
        return require(req, listOf(PresentationRole.PARTICIPANT), false, token) {
            when {
                method == "POST" && seg[2] == "comments" -> postItem(PresentationItemKind.COMMENT, req)
                method == "POST" && seg[2] == "questions" -> postItem(PresentationItemKind.QUESTION, req)
                method == "GET" && seg[2] == "onair" -> json(PresentationJSONEncode.encode(state.padState()))
                else -> notFound()
            }
        }
    }

    private fun micAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        if (method != "POST" || seg != listOf("m", "subtitle")) return notFound()
        return require(req, listOf(PresentationRole.MIC), false, null) { postSubtitle(req) }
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
            // `<img>` はヘッダを付けられないので `?t=` を認める
            return require(req, listOf(PresentationRole.DISPLAY), true, null) { qrReply(req) }
        }
        if (seg == listOf("d", "share", "signal") && method == "POST") {
            return require(req, listOf(PresentationRole.DISPLAY), false, null) { shareSignal(req, PresentationRole.DISPLAY) }
        }
        if (seg == listOf("d", "share", "report") && method == "POST") {
            return require(req, listOf(PresentationRole.DISPLAY), false, null) { shareReport(req) }
        }
        return notFound()
    }

    private fun hostAPI(req: PresentationHTTPRequest, method: String, seg: List<String>): PresentationHTTPReply {
        // 可変セグメント（トピック / 質問 ID を含むルート）は先行 guard で解決する（Swift と同じ形）
        if (seg.size == 3 && seg[1] == "topics" && method == "PATCH") {
            return require(req, listOf(PresentationRole.HOST), false, null) { patchTopic(req, seg[2]) }
        }
        if (seg.size == 3 && seg[1] == "topics" && method == "DELETE") {
            return require(req, listOf(PresentationRole.HOST), false, null) { or404(state.deleteTopic(seg[2])) }
        }
        if (seg.size == 4 && seg[1] == "questions" && seg[3] == "to-topic" && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { questionToTopic(seg[2]) }
        }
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
            return require(req, listOf(PresentationRole.HOST), true, null) { qrReply(req) }
        }
        if (seg == listOf("h", "topics") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postTopic(req) }
        }
        if (seg == listOf("h", "onair") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postOnair(req) }
        }
        if (seg == listOf("h", "control") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postControl(req) }
        }
        if (seg == listOf("h", "theme") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postTheme(req) }
        }
        if (seg == listOf("h", "idle-note") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { postIdleNote(req) }
        }
        if (seg == listOf("h", "export") && method == "GET") {
            return require(req, listOf(PresentationRole.HOST), false, null) { exportReply() }
        }
        if (seg == listOf("h", "share", "start") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { shareStart(req) }
        }
        if (seg == listOf("h", "share", "signal") && method == "POST") {
            return require(req, listOf(PresentationRole.HOST), false, null) { shareSignal(req, PresentationRole.HOST) }
        }
        if (seg == listOf("h", "share", "stop") && method == "POST") {
            // やめては冪等（司会タブが落ちた後の整理でも 200）。off を止められるのは司会だけ
            return require(req, listOf(PresentationRole.HOST), false, null) {
                json("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(state.stopShare())}}")
            }
        }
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

    // MARK: - レート制限（投稿・字幕のみ。TS/Swift と同じ「直近 60 秒」）

    /** 戻り true で 429。字幕はキーに `":sub"` を足した別バケット。**サーバスレッド専用**（Swift rateLimited の 1:1）。 */
    private fun rateLimited(ip: String, cap: Int): Boolean {
        val nowMs = state.now()
        val recent = (rateHits[ip] ?: mutableListOf()).filter { nowMs - it < 60_000 }.toMutableList()
        if (recent.size >= cap) {
            rateHits[ip] = recent
            return true
        }
        recent.add(nowMs)
        rateHits[ip] = recent
        if (rateHits.size > 2000) {
            val stale = rateHits.filterValues { times -> times.all { nowMs - it >= 60_000 } }.keys.toList()
            for (key in stale) rateHits.remove(key)
        }
        return false
    }

    // MARK: - 参加者

    private fun postItem(kind: PresentationItemKind, req: PresentationHTTPRequest): PresentationHTTPReply {
        if (rateLimited(PresentationHTTP.clientIP(req), ratePerMin)) {
            return json("{\"error\":\"少し置いてからどうぞ\"}", status = 429)
        }
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val textResult = if (kind == PresentationItemKind.COMMENT) {
            PresentationValidate.comment(body["text"])
        } else {
            PresentationValidate.question(body["text"])
        }
        val text = when (textResult) {
            is PresentationValidated.Ok -> textResult.value
            is PresentationValidated.Ng -> return ng(textResult.error)
        }
        // 検証は 1 回だけ呼ぶ（結果を保持して分岐。以前は同じ呼出を 2 回書いていた — Swift レビュー#8）
        val nicknameResult = PresentationValidate.nickname(body["nickname"])
        val nickname = when (nicknameResult) {
            is PresentationValidated.Ok -> nicknameResult.value
            is PresentationValidated.Ng -> return ng(nicknameResult.error)
        }
        val item = state.addItem(kind, text, nickname)
        return json("{\"ok\":true,\"id\":${PresentationJSONEncode.string(item.id)}}", status = 201)
    }

    // MARK: - マイク（字幕・P22）

    /** サーバは字幕を**状態として持たない**。relay で上映へ流すだけ（ring/snapshot/export に出ない）。 */
    private fun postSubtitle(req: PresentationHTTPRequest): PresentationHTTPReply {
        if (rateLimited(PresentationHTTP.clientIP(req) + ":sub", subtitleRatePerMin)) {
            return json("{\"error\":\"少し置いてからどうぞ\"}", status = 429)
        }
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val text = when (val r = PresentationValidate.subtitle(body["text"])) {
            is PresentationValidated.Ok -> r.value
            is PresentationValidated.Ng -> return ng(r.error)
        }
        // 司会が字幕をとめているあいだは中継しない。マイクには 200（認識は走り続ける。届かないだけ）
        if (!state.session.control.subtitles) return json("{\"ok\":true,\"relayed\":false}")
        val isFinal = body["final"] == PresentationJSON.Bool(true)
        val payload = PresentationJSON.Obj(
            linkedMapOf(
                "text" to PresentationJSON.Str(text),
                "final" to PresentationJSON.Bool(isFinal),
            ),
        )
        state.relay(PresentationEvent.SUBTITLE, payload)
        return json("{\"ok\":true,\"relayed\":true}")
    }

    // MARK: - 司会: 議題 / onair

    private fun postTopic(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val title = when (val r = PresentationValidate.topicTitle(body["title"])) {
            is PresentationValidated.Ok -> r.value
            is PresentationValidated.Ng -> return ng(r.error)
        }
        // TS の `body.detail ?? ""`: 省略も null も空文字
        val detailSource = body["detail"].let {
            if (it == null || it == PresentationJSON.Null) PresentationJSON.Str("") else it
        }
        val detail = when (val r = PresentationValidate.topicDetail(detailSource)) {
            is PresentationValidated.Ok -> r.value
            is PresentationValidated.Ng -> return ng(r.error)
        }
        return json(PresentationJSONEncode.encode(state.addTopic(title, detail)), status = 201)
    }

    private fun patchTopic(req: PresentationHTTPRequest, id: String): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val patch = PresentationTopicPatch()
        // TS と同じ「キーが存在したら validate」。null の title は必須項目なので 422 になる
        body["title"]?.let { value ->
            when (val r = PresentationValidate.topicTitle(value)) {
                is PresentationValidated.Ok -> patch.title = r.value
                is PresentationValidated.Ng -> return ng(r.error)
            }
        }
        body["detail"]?.let { value ->
            when (val r = PresentationValidate.topicDetail(value)) {
                is PresentationValidated.Ok -> patch.detail = r.value
                is PresentationValidated.Ng -> return ng(r.error)
            }
        }
        return or404(state.patchTopic(id, patch))
    }

    private fun postOnair(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        if (body["kind"] == PresentationJSON.Null) {
            state.setOnair(null) // 待機に戻す
            return json("{\"ok\":true}")
        }
        val kindStr = (body["kind"] as? PresentationJSON.Str)?.value
        val onairKind = kindStr?.let { PresentationOnairKind.fromRaw(it) }
            ?: return ng("kind は topic / question / toc / null")
        // 目次は 1 件を指さない。`id` は形だけ（onairView が toc 一覧に解決する）
        if (onairKind == PresentationOnairKind.TOC) {
            return or404(state.setOnair(PresentationOnairRef(PresentationOnairKind.TOC, "toc")))
        }
        val id = (body["id"] as? PresentationJSON.Str)?.value ?: return ng("id が要る")
        return or404(state.setOnair(PresentationOnairRef(onairKind, id)))
    }

    private fun questionToTopic(id: String): PresentationHTTPReply =
        when (val r = state.questionToTopic(id)) {
            is PresentationValidated.Ok -> json(PresentationJSONEncode.encode(r.value), status = 201)
            is PresentationValidated.Ng -> json("{\"error\":${PresentationJSONEncode.string(r.error)}}", status = 404)
        }

    private fun postControl(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        (body["paused"] as? PresentationJSON.Bool)?.let {
            return json(PresentationJSONEncode.encode(state.setPaused(it.value)))
        }
        (body["subtitles"] as? PresentationJSON.Bool)?.let {
            return json(PresentationJSONEncode.encode(state.setSubtitles(it.value)))
        }
        (body["clap"] as? PresentationJSON.Bool)?.let {
            // 押しっぱなしの更新 ping（1 秒ごと）は同じ値で飛んでくる。setClap は変化したときだけ配信
            state.touchClap()
            return json(PresentationJSONEncode.encode(state.setClap(it.value)))
        }
        (body["hide"] as? PresentationJSON.Str)?.let {
            state.hideItem(it.value)
            return json("{\"ok\":true}")
        }
        if (body["clear"] == PresentationJSON.Bool(true)) {
            state.clearScreen()
            return json("{\"ok\":true}")
        }
        return ng("paused / clap / hide / clear のいずれか")
    }

    private fun postTheme(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val theme = body["theme"]?.themeValue ?: return ng("theme は dark / light")
        return json("{\"theme\":${PresentationJSONEncode.encode(state.setTheme(theme))}}")
    }

    private fun postIdleNote(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val note = when (val r = PresentationValidate.idleNote(body["note"])) {
            is PresentationValidated.Ok -> r.value
            is PresentationValidated.Ng -> return ng(r.error)
        }
        return json("{\"idleNote\":${PresentationJSONEncode.string(state.setIdleNote(note))}}")
    }

    /** 唯一の保存。これで議事録を落とす（`JSON.stringify(…, null, 2)` と同じ 2 空格インデント + 添付ファイル名）。 */
    private fun exportReply(): PresentationHTTPReply {
        val stamp = exportStamp(state.now())
        val pretty = PresentationJSONEncode.pretty(state.autosaveJSON())
        return PresentationHTTPReply(
            200,
            listOf(
                "content-type" to "application/json; charset=utf-8",
                "content-disposition" to "attachment; filename=\"lt-system-$stamp.json\"",
            ),
            PresentationReplyBody.Bytes(pretty.encodeToByteArray()),
        )
    }

    // MARK: - 画面共有（司会 ⇄ 上映のリレー。映像は WebRTC 直結で、ここを流れるのは SDP/candidate だけ）

    /** 相手を叩く経路なので body の `to` は信用しない。司会→上映 / 上映→司会の 2 本に固定。 */
    private fun peerOf(role: PresentationRole): String =
        if (role == PresentationRole.HOST) "display" else "host"

    private fun shareStart(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val kindStr = (body["kind"] as? PresentationJSON.Str)?.value
        if (kindStr != "screen" && kindStr != "camera") return ng("kind は screen / camera")
        val current = state.session.share.state
        val busy = current == PresentationShareState.CONNECTING || current == PresentationShareState.LIVE
        // 二重押し（誤タップ）は今の共有を守って断る。司会タブをリロードした後の再接続だけ resume を認める
        if (busy && body["resume"] != PresentationJSON.Bool(true)) {
            return json(
                "{\"error\":\"共有中です。やめてからもう一度\",\"share\":${PresentationJSONEncode.encode(state.session.share)}}",
                status = 409,
            )
        }
        val share = state.setShare(
            PresentationSharePatch(
                state = PresentationShareState.CONNECTING,
                kind = PresentationShareKind.fromRaw(kindStr),
                label = PresentationValidate.label(body["label"]),
            ),
        )
        return json("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(share)}}")
    }

    private fun shareSignal(req: PresentationHTTPRequest, from: PresentationRole): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.SHARE_MAX_BODY) ?: return ng("signal が不正")
        val type = (body["type"] as? PresentationJSON.Str)?.value ?: ""
        if (type !in presentationShareSignalTypes || body["to"] != PresentationJSON.Str(peerOf(from))) {
            return ng("signal が不正")
        }
        state.touchShare() // 生きていれば証拠になる。状態は変えない（高頻度を ring に載せない）
        // 中身は見ない。sdp/candidate は**存在するキーだけ**透過する（TS の undefined は JSON.stringify で落ちる）
        val payload = LinkedHashMap<String, PresentationJSON>()
        payload["from"] = PresentationJSON.Str(from.rawValue)
        payload["type"] = PresentationJSON.Str(type)
        body["sdp"]?.let { payload["sdp"] = it }
        body["candidate"]?.let { payload["candidate"] = it }
        state.relay(PresentationEvent.SIGNAL, PresentationJSON.Obj(payload))
        return json("{\"ok\":true}")
    }

    /** 上映からの報告。**初フレームが出たときだけ live**（黒枠で嘘を作らない）。error も上映が出す。 */
    private fun shareReport(req: PresentationHTTPRequest): PresentationHTTPReply {
        val body = readJSON(req, PresentationHTTP.MAX_BODY) ?: return badJson()
        val raw = (body["state"] as? PresentationJSON.Str)?.value
        if (raw != "live" && raw != "error") return ng("state は live / error")
        // 司会が既にやめた後の報告は捨てる（live 扱いにすると黒枠が残り続ける）
        if (state.session.share.state == PresentationShareState.OFF) {
            return json("{\"error\":\"共有は始まっていない\"}", status = 409)
        }
        val share = state.setShare(PresentationSharePatch(state = PresentationShareState.fromRaw(raw)))
        return json("{\"ok\":true,\"share\":${PresentationJSONEncode.encode(share)}}")
    }

    // MARK: - URL / QR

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

    /** QR はサーバが SVG で生成する（フロントに QR ライブラリを入れない — band 制限）。 */
    private fun qrReply(req: PresentationHTTPRequest): PresentationHTTPReply {
        val svg = presentationQRSvg(urlsOf(req).participant)
            ?: return json("{\"error\":\"QR を生成できない\"}", status = 501)
        return PresentationHTTPReply(
            200,
            listOf("content-type" to "image/svg+xml", "cache-control" to "no-store"),
            PresentationReplyBody.Bytes(svg.encodeToByteArray()),
        )
    }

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

    // MARK: - 応答の定型（同じ文言とステータスを 1 箇所に寄せる。P11-9 と同じ形の事故防止）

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

    private fun badJson() = ng("JSON で送って")

    private fun ng(message: String) =
        json("{\"error\":${PresentationJSONEncode.string(message)}}", status = 422)

    /** 成功時 `{"ok":true}`、失敗時 404 `{error}`（or404 の then 無し）。 */
    private fun or404(result: PresentationValidated<Boolean>) = when (result) {
        is PresentationValidated.Ok -> json("{\"ok\":true}")
        is PresentationValidated.Ng -> json("{\"error\":${PresentationJSONEncode.string(result.error)}}", status = 404)
    }

    /** JSON ボディを読み、object でなければ null（TS readJson）。上限超過も null。 */
    private fun readJSON(req: PresentationHTTPRequest, max: Int): Map<String, PresentationJSON>? {
        if ((req.header("content-length")?.toLongOrNull() ?: 0L) > max) return null
        val text = try {
            req.body.decodeToString(throwOnInvalidSequence = true)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return (parsePresentationJSON(text) as? PresentationJSON.Obj)?.fields
    }

    /// `/d/<t>` → Cookie 昇格 + /d へ 302。http で運用するので Secure は付けない（Swift と同じ判断）。
    private fun promote(cookie: String, token: String, location: String) = PresentationHTTPReply(
        302,
        listOf(
            "location" to location,
            "set-cookie" to "$cookie=$token; Path=/; HttpOnly; SameSite=Lax",
        ),
        PresentationReplyBody.Bytes(ByteArray(0)),
    )
}

/**
 * export ファイル名のスタンプ（ISO 日付の `:` を抜きミリ秒を落したもの・UTC。
 * Swift DateFormatter `yyyy-MM-dd'T'HH-mm-ss'Z'` / TS と同じ形）。内部テストから検証する。
 *
 * **自前暦計算は基盤強制**（D-27・kb-kotlin-native §11）: 本ファイルは commonMain に居て
 * Foundation（DateFormatter/NSTimeZone）は macosArm64 source set 専用、kotlinx-datetime は
 * 外部依存禁止（D-1）で入れない。正が **UTC 形式でスタンプする**おかげでタイムゾーン依存が
 * 消え、pure 整数演算（Hinnant の civil_from_days）で byte 契約が閉じる — commonTest で
 * 決定的に検証できるこの形を据え置く。
 */
internal fun exportStamp(epochMillis: Long): String {
    val secs = floorDiv(epochMillis, 1000L)
    val days = floorDiv(secs, 86_400L)
    val sod = secs - days * 86_400 // 0..86399（days は floor 除算なので非負）
    // Howard Hinnant の civil_from_days（days→y/m/d・UTC）
    val z = days + 719_468
    val era = floorDiv(z, 146_097)
    val doe = z - era * 146_097 // 0..146096
    val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    val y = yoe + era * 400
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val m = if (mp < 10) mp + 3 else mp - 9
    val year = if (m <= 2) y + 1 else y
    val d = doy - (153 * mp + 2) / 5 + 1
    val hh = sod / 3600
    val mm = (sod % 3600) / 60
    fun pad(v: Long, w: Int) = v.toString().padStart(w, '0')
    return "${pad(year, 4)}-${pad(m, 2)}-${pad(d, 2)}T${pad(hh, 2)}-${pad(mm, 2)}-${pad(sod % 60, 2)}Z"
}

/** 非負除算の床除算（common stdlib の Long 版 floorDiv を使わず自前で持つ: 1970 前 epoch でも安全）。 */
private fun floorDiv(a: Long, b: Long): Long {
    var q = a / b
    if ((a % b != 0L) && ((a < 0) != (b < 0))) q -= 1
    return q
}
