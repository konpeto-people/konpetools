package app.konpeto.konpetools.core.api

// `--lt-serve` の HTTP/1.1 プロトコル層（Swift `Sources/PresentationServer.swift` のプロトコル部分 1:1 移植）。
// **ソケットを叩かない純ロジック**（解析・応答シリアライズ・SSE フレーミング・配信範囲・認可の役割判定）を
// ここに集める: ①kotlin.test で検証できる口になる ②PresentationState と同じ「状態を触る判定」の正を 1 本に寄せる。
// ソケット層は macosArm64Main の `HttpServerEngine`（OS プリミティブの穴）、結線は shell/presentation が持つ。
// 契約: **connection: close**（1 接続 1 リクエスト。SSE だけ開きっぱなし・Swift と同じ）。
// 応答ヘッダの**出力順も byte 契約**（reply.headers → x-robots-tag → connection: close → content-length —
// Swift `write(_:)` の実測挙動。check-api は応答全域を byte 比較する検査がある）。

/**
 * 解析済みリクエスト（Swift `PresentationServer.HTTPRequest` 対応）。
 * ヘッダ名は小文字化して保持（HTTP/1.1 は大小無視）。[peerIP] はソケット層が決めた接続元 IP 文字列。
 */
class PresentationHTTPRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
    val peerIP: String,
) {
    /** ヘッダ参照（名前は大小無視）。 */
    fun header(name: String): String? = headers[name.lowercase()]

    /** クエリパラメータ参照。 */
    fun queryValue(name: String): String? = query[name]
}

/** リクエスト解析結果。[NeedMore] は読み足し、[Malformed] はプロトコル違反（400 で切る）。 */
sealed interface PresentationHTTPParse {
    /** 解析完了。 */
    class Request(val request: PresentationHTTPRequest) : PresentationHTTPParse

    /** ヘッダ/本文が未完（読み足す）。 */
    data object NeedMore : PresentationHTTPParse

    /** プロトコル違反（不正 Content-Length 等）。本文スライス前に必ず弾く（remote crash 防御・レビュー#1）。 */
    data object Malformed : PresentationHTTPParse
}

/** 応答本体。[Sse] は接続を開いたまま購読登録する（初期フレーム [Sse.initialBytes] を先に送る）。 */
sealed interface PresentationReplyBody {
    /** 完結 byte 本文。 */
    class Bytes(val bytes: ByteArray) : PresentationReplyBody

    /** SSE ストリーム（開きっぱなし）。role は配信範囲判定に使う。 */
    class Sse(val role: PresentationRole, val initialBytes: ByteArray) : PresentationReplyBody
}

/** HTTP 応答（Swift `PresentationServer.HTTPReply` 対応）。headers は出力順をそのまま保持する。 */
class PresentationHTTPReply(
    val status: Int = 200,
    val headers: List<Pair<String, String>> = emptyList(),
    val body: PresentationReplyBody = PresentationReplyBody.Bytes(ByteArray(0)),
)

/**
 * HTTP プロトコルの純関数群（定数・解析・シリアライズ・SSE フレーミング・配信範囲・IP 判定）。
 * ソケットも時計も触らない — 全関数は入出力だけ決まる。
 */
object PresentationHTTP {
    /** 本文上限（TS MAX_BODY）。JSON で送って、になる前に切る。 */
    const val MAX_BODY: Int = 4096

    /** SDP は 5〜8KB 級。共有経路だけ大きい（TS SHARE_MAX_BODY）。Content-Length の許容上限もこれ。 */
    const val SHARE_MAX_BODY: Int = 32_768

    /** ヘッダブロックの上限（これ以内に \r\n\r\n が来なければ不正接続として切る）。 */
    const val MAX_HEAD: Int = 16_384

    /** 読み取り总量の上限（MAX_HEAD + SHARE_MAX_BODY。超過は即切断 — Swift receive() と同じ）。 */
    const val MAX_READ: Int = MAX_HEAD + SHARE_MAX_BODY

    /**
     * プロトコル違反の切断応答（Swift `reject()` の byte 再現）。
     * **x-robots-tag を付けない**のも含む（書き出し経路が違うのでヘッダが増えない — byte 契約）。
     */
    val REJECT_400: ByteArray =
        "HTTP/1.1 400 Bad Request\r\ncontent-length: 0\r\nconnection: close\r\n\r\n".encodeToByteArray()

    /**
     * SSE heartbeat。**必ず event で**送る（`: hb` コメント行にすると EventSource が無視して
     * ブラウザ側 watchdog が誤発火する — kb-presentation §2）。
     */
    val HEARTBEAT: ByteArray =
        "event: ${PresentationEvent.HEARTBEAT}\ndata: {}\n\n".encodeToByteArray()

    /**
     * バッファ [0, length) から 1 リクエストを解析し終えていれば [PresentationHTTPParse.Request]、
     * ヘッダ/本文が未完なら [PresentationHTTPParse.NeedMore]、Content-Length が負・非数・上限超は
     * [PresentationHTTPParse.Malformed]（この値で本文スライスまで進むと不正 Range で落ちる —
     * 認可前 1 パケットの remote crash 防御なので**スライス前**に弾く）。
     */
    fun parseRequest(buf: ByteArray, length: Int, peerIP: String): PresentationHTTPParse {
        val headEnd = indexOfHeadEnd(buf, length) ?: return PresentationHTTPParse.NeedMore
        val headText = try {
            buf.decodeToString(0, headEnd, throwOnInvalidSequence = true)
        } catch (_: IllegalArgumentException) {
            return PresentationHTTPParse.Malformed
        }
        val lines = headText.split("\r\n")
        val parts = lines[0].split(" ", limit = 3)
        if (parts.size < 2) return PresentationHTTPParse.Malformed
        val method = parts[0]
        val target = parts[1]

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon < 0) continue
            // Swift の trim は CharacterSet.whitespaces（スペース・タブのみ）。字母集合を明示する（kb-kotlin-native）
            val name = line.substring(0, colon).trim { it == ' ' || it == '\t' }.lowercase()
            val value = line.substring(colon + 1).trim { it == ' ' || it == '\t' }
            headers[name] = value
        }

        // Content-Length は**本文スライス前に**検証（0 以上・サーバが受け付ける最大本文まで）
        var contentLength = 0
        val rawCL = headers["content-length"]
        if (rawCL != null) {
            val cl = rawCL.toLongOrNull()
            if (cl == null || cl < 0 || cl > SHARE_MAX_BODY.toLong()) return PresentationHTTPParse.Malformed
            contentLength = cl.toInt()
        }
        val bodyStart = headEnd + 4 // "\r\n\r\n" の後
        if (length < bodyStart + contentLength) return PresentationHTTPParse.NeedMore
        val body = buf.copyOfRange(bodyStart, bodyStart + contentLength)

        var path = target
        val query = LinkedHashMap<String, String>()
        val q = target.indexOf('?')
        if (q >= 0) {
            path = target.substring(0, q)
            for (pair in target.substring(q + 1).split("&").filter { it.isNotEmpty() }) {
                val kv = pair.split("=", limit = 2)
                query[kv[0]] = if (kv.size > 1) kv[1] else ""
            }
        }
        val decoded = removingPercentEncoding(path) ?: path
        return PresentationHTTPParse.Request(
            PresentationHTTPRequest(
                method = method.uppercase(),
                path = decoded,
                query = query,
                headers = headers,
                body = body,
                peerIP = peerIP,
            ),
        )
    }

    /** ステータス理由句（Swift `statusLine` の写し。未知は空文字 = 行末スペース 1 個が残る）。 */
    fun statusReason(status: Int): String = when (status) {
        200 -> "OK"
        201 -> "Created"
        302 -> "Found"
        404 -> "Not Found"
        409 -> "Conflict"
        422 -> "Unprocessable Entity"
        429 -> "Too Many Requests"
        501 -> "Not Implemented"
        else -> ""
    }

    /**
     * 完結応答の**完全 byte 列**（HEAD ならヘッダだけ）。ヘッダ順は write() と同じ（ファイル冒頭の byte 契約:
     * reply.headers → x-robots-tag → connection: close → content-length →（gzip 時のみ）content-encoding）。
     * [gzipped] は事前圧縮済み本文（Swift `write()` の gzip 相当・渡したときだけ `content-encoding: gzip` を
     * content-length の**後ろ**に足す）。圧縮可否の判断（accept-encoding・小さくなるか）は呼び出し側。
     */
    fun responseBytes(reply: PresentationHTTPReply, method: String, gzipped: ByteArray? = null): ByteArray {
        val payload = gzipped ?: (reply.body as PresentationReplyBody.Bytes).bytes
        val head = StringBuilder()
        head.append(statusLine(reply.status))
        appendHeaders(head, reply.headers)
        head.append("content-length: ").append(payload.size).append("\r\n")
        if (gzipped != null) head.append("content-encoding: gzip\r\n")
        head.append("\r\n")
        val headBytes = head.toString().encodeToByteArray()
        return if (method == "HEAD") headBytes else headBytes + payload
    }

    /**
     * SSE 応答 head（**content-length を付けない**・非圧縮 — gzip がフレームを溜めるのを防ぐ）。
     * 本体（初期フレーム以降）は [PresentationReplyBody.Sse.initialBytes] と後続 broadcast が書く。
     */
    fun sseHeadBytes(reply: PresentationHTTPReply): ByteArray {
        val head = StringBuilder()
        head.append(statusLine(reply.status))
        appendHeaders(head, reply.headers)
        head.append("\r\n")
        return head.toString().encodeToByteArray()
    }

    /**
     * SSE フレーム 1 個の byte 列。**seq 0（中継）は `id:` を出さない**（last-event-id を汚さない）。
     */
    fun frameBytes(frame: PresentationFrame): ByteArray {
        val id = if (frame.seq != 0L) "id: ${frame.seq}\n" else ""
        return "${id}event: ${frame.event}\ndata: ${frame.sseData()}\n\n".encodeToByteArray()
    }

    /** 配信範囲の唯一の関門（TS `delivers()` / Swift `delivers(_:_:)` の 1:1）。 */
    fun delivers(role: PresentationRole, frame: PresentationFrame): Boolean = when (frame.event) {
        PresentationEvent.SUBTITLE -> role == PresentationRole.DISPLAY // 字幕は上映だけ
        PresentationEvent.SHARE -> role != PresentationRole.PARTICIPANT // 参加者 30 台に 2Mbps を撒かない
        PresentationEvent.SIGNAL -> {
            // 相手側にだけ流す。自分から出た SDP を自分に戻すと band とブラウザが無駄をする
            if (role == PresentationRole.PARTICIPANT) return false
            val o = (frame.data as? PresentationFrameData.Json)?.value as? PresentationJSON.Obj ?: return false
            val from = o.fields["from"]?.stringValue ?: return false
            from != role.rawValue
        }
        else -> {
            if (role != PresentationRole.DISPLAY) return true
            if (frame.event == PresentationEvent.TOPICS) return false
            if (frame.event == PresentationEvent.ITEM) {
                val item = frame.data as? PresentationFrameData.Item ?: return true
                return item.value.kind == PresentationItemKind.COMMENT
            }
            true
        }
    }

    /** 長さ違いは情報にならないので先に弾き、同長は差分を集積して比較（タイミング側 leak を増やさない）。 */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val x = a.encodeToByteArray()
        val y = b.encodeToByteArray()
        if (x.size != y.size) return false
        var diff = 0
        for (i in x.indices) diff = diff or (x[i].toInt() xor y[i].toInt())
        return diff == 0
    }

    /** Cookie ヘッダから [name] の値だけ抜く（`a=1; b=2` 形式）。 */
    fun cookieValue(req: PresentationHTTPRequest, name: String): String? {
        val header = req.header("cookie") ?: return null
        for (pair in header.split(";")) {
            val kv = pair.trim { it == ' ' || it == '\t' }.split("=", limit = 2)
            if (kv.size == 2 && kv[0] == name) return kv[1]
        }
        return null
    }

    /** loopback IP 判定（Swift `isLoopback` の写し）。 */
    fun isLoopback(ip: String): Boolean =
        ip == "127.0.0.1" || ip == "::1" || ip.startsWith("::ffff:127.") || ip.startsWith("127.")

    /** 100.64.0.0/10（Tailscale CGNAT）。 */
    fun isTailscaleCGNAT(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4 || !ip.startsWith("100.")) return false
        val second = parts[1].toLongOrNull() ?: return false
        return second in 64..127
    }

    /**
     * クライアント IP。loopback / Tailscale CGNAT からの X-Forwarded-For を信頼する
     * （Funnel 経由だと socket は手元 tailscaled になり XFF が唯一の手がかり — kb-presentation §2）。
     */
    fun clientIP(req: PresentationHTTPRequest): String {
        val socket = req.peerIP
        val trusted = isLoopback(socket) || isTailscaleCGNAT(socket)
        val xff = req.header("x-forwarded-for")
        if (xff != null && (trusted || socket == "unknown")) {
            val first = xff.split(",").filter { it.isNotEmpty() }.firstOrNull()
                ?.trim { it == ' ' || it == '\t' } ?: ""
            return if (first.isEmpty()) "unknown" else first
        }
        return socket
    }

    // --- 内部 ----------------------------------------------------------------

    private fun statusLine(status: Int): String = "HTTP/1.1 $status ${statusReason(status)}\r\n"

    private fun appendHeaders(head: StringBuilder, headers: List<Pair<String, String>>) {
        for ((k, v) in headers) head.append(k).append(": ").append(v).append("\r\n")
        // 全応答共通の 2 行（Swift write() の追加順: x-robots-tag → connection: close）
        head.append("x-robots-tag: noindex, nofollow\r\n")
        head.append("connection: close\r\n")
    }

    /** "\r\n\r\n" の開始位置（見つからなければ null）。 */
    private fun indexOfHeadEnd(buf: ByteArray, length: Int): Int? {
        if (length < 4) return null
        var i = 0
        val limit = length - 3
        while (i < limit) {
            if (buf[i] == 13.toByte() && buf[i + 1] == 10.toByte() &&
                buf[i + 2] == 13.toByte() && buf[i + 3] == 10.toByte()
            ) {
                return i
            }
            i++
        }
        return null
    }

    /**
     * Swift `removingPercentEncoding` 相当。不正な % 列・不正 UTF-8 は null（呼び出し側が生パスへ
     * フォールバック — 正 `path.removingPercentEncoding ?? path`（S/PresentationServer.swift:282）と
     * 同じ nil 方針）。
     * **自前実装は基盤強制**（D-26・kb-kotlin-native §11）: 本ファイルは commonMain に居て
     * Foundation（`NSString.stringByRemovingPercentEncoding`）は macosArm64 source set からしか
     * 見えない。Kotlin stdlib に percent デコードは無く、kotlinx 系は外部依存禁止（D-1）で入れない。
     * macosArm64Main へ移して Foundation を使うと commonTest の byte 契約検証（G-11 の 3 層分離）が
     * 死ぬので、純 common 実装を据え置く。
     */
    private fun removingPercentEncoding(s: String): String? {
        if (!s.contains('%')) return s
        val out = ArrayList<Byte>(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%') {
                if (i + 2 >= s.length) return null
                val hi = HEX_DIGITS[s[i + 1].code]
                val lo = HEX_DIGITS[s[i + 2].code]
                if (hi < 0 || lo < 0) return null
                out.add(((hi shl 4) or lo).toByte())
                i += 3
            } else {
                out.addAll(c.toString().encodeToByteArray().toList())
                i++
            }
        }
        return try {
            out.toByteArray().decodeToString(throwOnInvalidSequence = true)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private val HEX_DIGITS: IntArray = IntArray(128) { -1 }.also { table ->
        for (i in 0..9) table['0'.code + i] = i
        for (i in 0..5) table['A'.code + i] = 10 + i
        for (i in 0..5) table['a'.code + i] = 10 + i
    }
}
