package app.konpeto.konpetools.bind.facade

/// 最小 JSON パーサ（外部依存禁止のため自前・GitHub Releases API の応答形状を確実に読めること）。
///
/// 仕様: RFC 8259 のオブジェクト/配列/文字列/数値/真偽/null を支持。文字列エスケープは
/// `\" \\ \/ \b \f \n \r \t \uXXXX` に対応。** parse 失敗は例外ではなく null を返す**
/// （呼び出し側は「失敗=更新しない」のフェイルセーフへ倒す・Swift Updater の
/// 「dev ビルドは更新しない」と同じ倒し方）。
sealed interface Json {
    data class Obj(val fields: Map<String, Json>) : Json
    data class Arr(val items: List<Json>) : Json
    data class Str(val value: String) : Json
    data class Num(val value: Double) : Json {
        val intValue: Int? get() = if (value == kotlin.math.floor(value) && value in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble()) value.toInt() else null
    }
    data class Bool(val value: Boolean) : Json
    data object Null : Json
}

/// オブジェクトの文字列フィールド shortcut（無ければ null）。
fun Json.Obj.string(key: String): String? = (fields[key] as? Json.Str)?.value

/// オブジェクトの配列フィールド shortcut（無ければ空 list）。
fun Json.Obj.array(key: String): List<Json> = (fields[key] as? Json.Arr)?.items ?: emptyList()

private const val MAX_DEPTH = 64 // 悪意ある入れ子に対する保険（GitHub 応答は数段）

/// JSON テキストを parse。失敗時 null（フェイルセーフ）。
fun parseJson(text: String): Json? = JsonScanner(text).also { it.root = true }.parseValue(0)

private class JsonScanner(private val s: String) {
    var root = false // 先頭/末尾の空白除去だけ意味を持たせる（将来用）
    private var i = 0

    fun parseValue(depth: Int): Json? {
        if (depth > MAX_DEPTH) return null
        skipWs()
        val c = peek() ?: return failIfRoot()
        val parsed = when (c) {
            '{' -> parseObj(depth)
            '[' -> parseArr(depth)
            '"' -> parseStr()?.let { Json.Str(it) }
            't' -> expectWord("true", Json.Bool(true))
            'f' -> expectWord("false", Json.Bool(false))
            'n' -> expectWord("null", Json.Null)
            else -> parseNum()
        } ?: return null
        if (root) {
            skipWs()
            if (i != s.length) return null // 末尾にゴミがあれば失敗（単一 JSON 文書前提）
        }
        return parsed
    }

    private fun failIfRoot(): Json? = null

    private fun parseObj(depth: Int): Json? {
        i++ // '{'
        val map = LinkedHashMap<String, Json>()
        skipWs()
        if (consume('}')) return Json.Obj(map)
        while (true) {
            skipWs()
            val key = parseStr() ?: return null
            skipWs()
            if (!consume(':')) return null
            val value = child(depth) ?: return null
            map[key] = value
            skipWs()
            if (consume(',')) continue
            if (consume('}')) return Json.Obj(map)
            return null
        }
    }

    private fun parseArr(depth: Int): Json? {
        i++ // '['
        val list = ArrayList<Json>()
        skipWs()
        if (consume(']')) return Json.Arr(list)
        while (true) {
            list += child(depth) ?: return null
            skipWs()
            if (consume(',')) continue
            if (consume(']')) return Json.Arr(list)
            return null
        }
    }

    private fun child(depth: Int): Json? {
        val saved = root
        root = false
        val v = parseValue(depth + 1)
        root = saved
        return v
    }

    private fun parseStr(): String? {
        if (!consume('"')) return null
        val sb = StringBuilder()
        while (true) {
            if (i >= s.length) return null
            val c = s[i++]
            when {
                c == '"' -> return sb.toString()
                c == '\\' -> {
                    if (i >= s.length) return null
                    when (val e = s[i++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (i + 4 > s.length) return null
                            val hex = s.substring(i, i + 4)
                            val cp = hex.toIntOrNull(16) ?: return null
                            sb.append(cp.toChar())
                            i += 4
                        }
                        else -> return null
                    }
                }
                else -> sb.append(c)
            }
        }
    }

    private fun parseNum(): Json? {
        val start = i
        if (peek() == '-' || peek() == '+') i++
        while (i < s.length && (s[i].isDigit() || s[i] == '.' || s[i] == 'e' || s[i] == 'E' || s[i] == '+' || s[i] == '-')) i++
        val token = s.substring(start, i)
        val d = token.toDoubleOrNull() ?: return null
        return Json.Num(d)
    }

    private fun expectWord(word: String, value: Json): Json? {
        if (!s.startsWith(word, i)) return null
        i += word.length
        return value
    }

    private fun peek(): Char? = if (i < s.length) s[i] else null
    private fun consume(c: Char): Boolean = peek() == c && ++i > 0
    private fun skipWs() { while (i < s.length && s[i].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) i++ }
}
