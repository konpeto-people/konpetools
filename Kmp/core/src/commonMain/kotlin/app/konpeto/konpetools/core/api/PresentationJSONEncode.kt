package app.konpeto.konpetools.core.api

import kotlin.math.abs
import kotlin.math.floor

// **手書き JSON エンコーダ**（Swift `PresentationJSONEncode` の契約写し）。
// TS の `JSON.stringify` と**キー順・エスケープまで一致**させるため、標準の JSON シリアライザは
// 使わない（キー順と `/` エスケープが JS と違うのは実測済みの落とし穴・kb-presentation §7）。
// 各 encode は 1 行 JSON（pretty は export のときだけ [pretty] で整形する）。
// golden 検査: `doc/kb-presentation.md` §7 の TS 出力と byte 一致させること（check-api 側の契約）。

/** 手書き JSON エンコードの口（すべて TS 互換出力）。 */
object PresentationJSONEncode {
    /** JSON 文字列エスケープ（TS JSON.stringify と同じ字母・`\uXXXX` 形式）。 */
    fun string(s: String): String {
        val out = StringBuilder(s.length + 2)
        out.append('"')
        for (c in s) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\u0008' -> out.append("\\b")
                '\u0009' -> out.append("\\t")
                '\u000A' -> out.append("\\n")
                '\u000C' -> out.append("\\f")
                '\u000D' -> out.append("\\r")
                else -> {
                    if (c.code < 0x20) {
                        out.append("\\u").append(c.code.toString(16).padStart(4, '0'))
                    } else {
                        // `/`・非 ASCII（日本語・絵文字）・サロゲートペアはそのまま（JS と同じ）。
                        // surrogate の上下はここで対のまま素通しされ、UTF-8 実体は保たれる
                        out.append(c)
                    }
                }
            }
        }
        out.append('"')
        return out.toString()
    }

    /** 投稿・質問 1 件。`hidden` は true のときだけキーを出す。 */
    fun encode(v: PresentationItem): String {
        val hidden = if (v.hidden == true) ",\"hidden\":true" else "" // TS は true を代入されたときだけキーが増える
        return "{\"id\":${string(v.id)},\"seq\":${v.seq},\"kind\":${string(v.kind.rawValue)}," +
            "\"text\":${string(v.text)},\"nickname\":${string(v.nickname)},\"createdAt\":${v.createdAt}$hidden}"
    }

    /** 議題 1 件。 */
    fun encode(v: PresentationTopic): String =
        "{\"id\":${string(v.id)},\"title\":${string(v.title)},\"detail\":${string(v.detail)},\"createdAt\":${v.createdAt}}"

    /** 議題配列。 */
    fun topics(v: List<PresentationTopic>): String =
        "[" + v.joinToString(",") { encode(it) } + "]"

    /** 投稿配列。 */
    fun items(v: List<PresentationItem>): String =
        "[" + v.joinToString(",") { encode(it) } + "]"

    /** 上映射影（null キーは TS の省略規則に従う）。 */
    fun encode(v: PresentationOnairView): String {
        val toc = if (v.toc != null) ",\"toc\":[" + v.toc.joinToString(",") { string(it) } + "]" else ""
        return "{\"kind\":${v.kind?.let { string(it.rawValue) } ?: "null"}," +
            "\"id\":${v.id?.let { string(it) } ?: "null"}," +
            "\"title\":${v.title?.let { string(it) } ?: "null"}," +
            "\"detail\":${v.detail?.let { string(it) } ?: "null"}$toc}"
    }

    /** 上映参照。 */
    fun encode(v: PresentationOnairRef): String =
        "{\"kind\":${string(v.kind.rawValue)},\"id\":${string(v.id)}}"

    /** 司会コントロール。 */
    fun encode(v: PresentationControl): String =
        "{\"paused\":${v.paused}," + "\"clap\":${v.clap}," + "\"subtitles\":${v.subtitles}}"

    /** 共有状態（`kind` は常にキーを出す）。 */
    fun encode(v: PresentationShare): String =
        "{\"state\":${string(v.state.rawValue)},\"kind\":${v.kind?.let { string(it.rawValue) } ?: "null"}," +
            "\"label\":${string(v.label)},\"updatedAt\":${v.updatedAt}}"

    /** 字幕 1 フレーム。 */
    fun encode(v: PresentationSubtitleFrame): String =
        "{\"text\":${string(v.text)},\"final\":${v.isFinal}}"

    /** 背景（raw 文字列を引用符付きで）。 */
    fun encode(v: PresentationTheme): String = string(v.rawValue)

    /** トークン組。 */
    fun encode(v: PresentationTokens): String =
        "{\"p\":${string(v.p)},\"d\":${string(v.d)},\"h\":${string(v.h)},\"m\":${string(v.m)}}"

    /** セッション全体（autosave の `session`）。 */
    fun encode(v: PresentationSession): String =
        "{\"tokens\":${encode(v.tokens)},\"baseUrl\":${string(v.baseUrl)},\"startedAt\":${v.startedAt}," +
            "\"seq\":${v.seq},\"topics\":${topics(v.topics)},\"items\":${items(v.items)}," +
            "\"onair\":${v.onair?.let { encode(it) } ?: "null"},\"control\":${encode(v.control)}," +
            "\"share\":${encode(v.share)},\"theme\":${encode(v.theme)},\"idleNote\":${string(v.idleNote)}}"

    /** autosave.json の中身。 */
    fun encode(v: PresentationSnapshot): String =
        "{\"version\":${v.version},\"exportedAt\":${v.exportedAt},\"session\":${encode(v.session)}}"

    /** 上映配信状態。 */
    fun encode(v: PresentationDisplayState): String =
        "{\"seq\":${v.seq},\"onair\":${encode(v.onair)},\"control\":${encode(v.control)}," +
            "\"share\":${encode(v.share)},\"theme\":${encode(v.theme)},\"idleNote\":${string(v.idleNote)}}"

    /** 司会配信状態（displayState のキーの後に topics, items が並ぶ — TS の spread 順）。 */
    fun encode(v: PresentationHostState): String =
        "{\"seq\":${v.seq},\"onair\":${encode(v.onair)},\"control\":${encode(v.control)}," +
            "\"share\":${encode(v.share)},\"theme\":${encode(v.theme)},\"idleNote\":${string(v.idleNote)}," +
            "\"topics\":${topics(v.topics)},\"items\":${items(v.items)}}"

    /** 参加者配信状態。 */
    fun encode(v: PresentationPadState): String =
        "{\"seq\":${v.seq},\"onair\":${encode(v.onair)}}"

    /** 4 ロール URL 群。 */
    fun encode(v: PresentationURLs): String =
        "{\"base\":${string(v.base)},\"local\":${string(v.local)},\"participant\":${string(v.participant)}," +
            "\"display\":${string(v.display)},\"host\":${string(v.host)},\"mic\":${string(v.mic)}}"

    /** 生 JSON の書き戻し（signal 透過など。整数値は整数のまま出す）。 */
    fun encode(v: PresentationJSON): String = when (v) {
        is PresentationJSON.Str -> string(v.value)
        is PresentationJSON.Num -> {
            // 境界は `PRESENTATION_JSON_INT_SAFE_BOUND` を共有（encode/intValue と同じ値を見る契約。
            // リテラルをここに置くと「書き出しだけ守られている」非対称が再発する — レビュー#6）
            val d = v.value
            if (d.isFinite() && d == floor(d) && abs(d) < PRESENTATION_JSON_INT_SAFE_BOUND) {
                d.toLong().toString()
            } else {
                swiftDoubleString(d)
            }
        }
        is PresentationJSON.Bool -> if (v.value) "true" else "false"
        is PresentationJSON.Arr -> "[" + v.items.joinToString(",") { encode(it) } + "]"
        // オブジェクトのキー順は入力順を保持しない代わりに**アルファベット順**で出す（決定性は保つ。
        // signal の byte 一致を検査している検査はないので契約に響かない — Swift と同じ判断）
        is PresentationJSON.Obj -> v.fields.keys.sorted()
            .joinToString(",", "{", "}") { "${string(it)}:${encode(v.fields[it]!!)}" }
        PresentationJSON.Null -> "null"
    }

    /**
     * Swift `String(Double)` 相当の 10 進表記（Kotlin の `Double.toString` は "1.0E300" と
     * 出てしまい TS/Swift 契約（"1e+300"）と違うため自前で整える。kb-kotlin-native）。
     * 非有限は Swift と同じ "inf"/"-inf"/"nan"（JSON としては不正 — 境界防御でここへは来ない）。
     */
    private fun swiftDoubleString(d: Double): String {
        if (d.isNaN()) return "nan"
        if (d == Double.POSITIVE_INFINITY) return "inf"
        if (d == Double.NEGATIVE_INFINITY) return "-inf"
        val s = d.toString()
        val eIndex = s.indexOf('E')
        if (eIndex < 0) return s
        // 仮数「1.0」→「1」に寄せ、指数は + 符号付き 2 桁以上（Swift: 1e+300 / 1e-07）
        val mantissaRaw = s.substring(0, eIndex)
        val expRaw = s.substring(eIndex + 1)
        val dot = mantissaRaw.indexOf('.')
        var mantissa = mantissaRaw
        if (dot >= 0) {
            mantissa = mantissaRaw.trimEnd('0').trimEnd('.')
            if (mantissa.isEmpty() || mantissa == "-") mantissa = mantissa + "0"
        }
        val exp = expRaw.toInt()
        val sign = if (exp >= 0) "+" else "-"
        val digits = kotlin.math.abs(exp).toString().padStart(2, '0')
        return "${mantissa}e$sign$digits"
    }

    /** エクスポート時の整形（インデント 2 既定）。文字列リテラル内の `:` や `{` を壊さないこと。 */
    fun pretty(compact: String, indent: String = "  "): String {
        val out = StringBuilder()
        var depth = 0
        var inString = false
        var escaped = false
        var justOpened = false
        for (ch in compact) {
            if (inString) {
                out.append(ch)
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> {
                    out.append(ch); inString = true; justOpened = false
                }
                '{', '[' -> {
                    out.append(ch); depth += 1; justOpened = true
                    out.append("\n").append(indent.repeat(depth))
                }
                '}', ']' -> {
                    depth -= 1
                    if (justOpened) {
                        // 空の {} [] は 1 行のまま（直前に appended した「改行 + インデント」を取り消す）
                        removeLastNewline(out, indent, depth + 1)
                    } else {
                        out.append("\n").append(indent.repeat(depth))
                    }
                    out.append(ch); justOpened = false
                }
                ',' -> {
                    out.append(",\n").append(indent.repeat(depth)); justOpened = false
                }
                ':' -> {
                    out.append(": ") // JSON.stringify の区切りはコロン + 1 空格
                    justOpened = false
                }
                else -> {
                    out.append(ch); justOpened = false
                }
            }
        }
        return out.toString()
    }

    /** 直前に appended した「改行 + インデント」を取り消す（空オブジェクト/配列の 1 行維持）。 */
    private fun removeLastNewline(out: StringBuilder, indent: String, depth: Int) {
        val tail = "\n" + indent.repeat(depth)
        if (out.endsWith(tail)) out.setLength(out.length - tail.length)
    }
}
