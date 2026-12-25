package app.konpeto.konpetools.core.api

import kotlin.math.max

/**
 * クリップボード履歴の保存庫。[HistoryItem] の追記・件数頭打ち・JSON 1 ファイル保存（D-4）。
 * Swift `HistoryStore` の契約写し。
 *
 * 列は新しい順（先頭が最新）。シェル側のメインスレッド（ポーリング Timer）からのみ触る前提。
 *
 * `history.json` 互換（Swift 版が書いたファイルが読めること・読み戻せること）:
 * - JSON 配列、要素は `{ "date": ISO8601, "text": ... }`（キーは sorted・prettyPrinted・エスケープは JS/JSON 標準）
 * - 読み込み失敗・JSON 壊れは空で開始（常駐アプリは起動が最優先）
 */
class HistoryStore(
    /** 保存ディレクトリ（POSIX パス文字列）。既定は [AppSettings.defaultSupportDirectory]。 */
    private val directory: String = defaultDirectory(),
    /** 件数上限。超過で古い尾を落とす。 */
    var maxCount: Int = AppSettings.DEFAULT_MAX_HISTORY_COUNT,
) {
    /** 現在の履歴。新しい順。 */
    var items: List<HistoryItem> = emptyList()
        private set

    /** 現在の件数。 */
    val count: Int get() = items.size

    /** 保存ファイルの完全パス。 */
    val fileURL: String get() = "$directory/${AppSettings.HISTORY_FILE_NAME}"

    /** 保存済み履歴を読み込む。**失敗・JSON 壊れは空で開始**。重複は読込時に最新だけ残して整える。 */
    fun load() {
        val data = readFileBytes(fileURL) ?: run { items = emptyList(); return }
        val decoded = decodeHistoryJSON(data) ?: run { items = emptyList(); return }
        // 過去に重複込みで保存していたファイルも、読込時に最初の出現（= 最新）だけ残して整える。
        val seen = HashSet<String>()
        items = decoded.filter { seen.add(it.text) }.take(maxCount)
    }

    /**
     * テキストを履歴に追加する（**グローバル一意・move-to-front**）。追加したら即 save。
     * - 空 / 空白のみ → 追加しない（false）
     * - すでに先頭に同じテキスト → 何もしない（false）
     * - リスト中に同じテキスト → 古い位置を消して先頭に移動（true）
     * - どちらもでない → 先頭に挿入（true）
     */
    fun add(text: String): Boolean {
        val trimmed = text.trim { it in SWIFT_WHITESPACES_AND_NEWLINES }
        if (trimmed.isEmpty()) return false

        val mutable = items.toMutableList()
        val existing = mutable.indexOfFirst { it.text == trimmed }
        if (existing == 0) return false
        if (existing > 0) mutable.removeAt(existing)
        mutable.add(0, HistoryItem(text = trimmed, dateMillis = nowEpochMillis()))
        trimToMax(mutable)
        items = mutable
        save()
        return true
    }

    /** 上限を変更する（設定 UI からのその場反映用）。縮小時は超過分を落として save。 */
    fun updateMaxCount(newMax: Int) {
        maxCount = max(1, newMax)
        val mutable = items.toMutableList()
        if (trimToMax(mutable)) {
            items = mutable
            save()
        }
    }

    /** 件数超過なら尾（最古）を落として上限に収める。実際にリストが変わったか返す。 */
    private fun trimToMax(target: MutableList<HistoryItem>): Boolean {
        if (target.size <= maxCount) return false
        repeat(target.size - maxCount) { target.removeAt(target.size - 1) }
        return true
    }

    /** 全件を JSON に書き出す。書き込み失敗（権限・ディスク）は false を返すだけで落ちない。 */
    fun save(): Boolean {
        if (!makeDirectories(directory)) return false
        return writeFileBytesAtomic(fileURL, encodeHistoryJSON(items).encodeToByteArray())
    }

    companion object {
        /** userHome が取れない環境でのフォールバック含む既定ディレクトリ解決（シェル注入を推奨）。 */
        fun defaultDirectory(): String =
            // HOME 不在（launchd 異常時など）は相対カレントへ倒す。通常経路は HOME 解決
            AppSettings.defaultSupportDirectory(defaultUserHome() ?: ".")

        /**
         * Swift `CharacterSet.whitespacesAndNewlines` の字母（U+0009, U+0020 + 改行群）。
         * Kotlin の `trim()`（ISWSPACE 全集）は NBSP や全角空格まで落としてしまい範囲が違うため
         * `add` の trim はこの集合を明示（1:1 のための差分吸収）。
         */
        private val SWIFT_WHITESPACES_AND_NEWLINES: Set<Char> =
            setOf('\t', '\u000A', '\u000B', '\u000C', '\r', ' ', '\u0085', '\u2028', '\u2029')
    }
}

// MARK: - history.json codec（Swift JSONEncoder `iso8601 + prettyPrinted + sortedKeys` の自前実装）

/**
 * `history.json` を書く（internal。テストの往復検査にも使う）。
 * 要素キーは sorted 順で `date` → `text`、インデント 2 空格、key/value 区切りは
 * Swift prettyPrinted と同じ `" : "`。エスケープは [PresentationJSONEncode.string]（JS 標準。
 * Swift 既定の `\/` エスケープは出さないが、JSONDecoder は `/` をそのまま読めるので相互読込は保つ）。
 */
internal fun encodeHistoryJSON(items: List<HistoryItem>): String {
    if (items.isEmpty()) return "[]"
    return items.joinToString(",\n", "[\n", "\n]") { item ->
        "  {\n" +
            "    \"date\" : \"${formatISO8601(item.dateMillis)}\",\n" +
            "    \"text\" : ${PresentationJSONEncode.string(item.text)}\n" +
            "  }"
    }
}

/** `history.json` を読む。配列で無い・要素に `date`/`text` が揃わない・日付壊れは null（= 呼び出し側で空開始）。 */
internal fun decodeHistoryJSON(data: ByteArray): List<HistoryItem>? {
    val parsed = parsePresentationJSON(data.decodeToString()) ?: return null
    val arr = (parsed as? PresentationJSON.Arr) ?: return null
    return arr.items.map { element ->
        val obj = (element as? PresentationJSON.Obj) ?: return null
        val dateStr = (obj.fields["date"] as? PresentationJSON.Str)?.value ?: return null
        val text = (obj.fields["text"] as? PresentationJSON.Str)?.value ?: return null
        val millis = parseISO8601(dateStr) ?: return null
        HistoryItem(text = text, dateMillis = millis)
    }
}

/** epoch ミリ秒 → ISO8601 UTC（Swift `JSONEncoder` `.iso8601` と同じ `yyyy-MM-dd'T'HH:mm:ssZ`・小数秒は切り捨て）。 */
internal fun formatISO8601(epochMillis: Long): String {
    val seconds = floorDiv(epochMillis, 1000L)
    var days = floorDiv(seconds, 86_400L)
    val secsOfDay = floorMod(seconds, 86_400L)
    // Howard Hinnant の civil_from_days（1970-01-01 基準）
    days += if (days >= 0) 719_468 else 719_467
    val era = floorDiv(days, 146_097L)
    val dayOfEra = (days - era * 146_097).toInt()
    val yearOfEra = (dayOfEra - dayOfEra / 1460 + dayOfEra / 36524 - dayOfEra / 146_096) / 365
    val dayOfYear = dayOfEra - (365 * yearOfEra + yearOfEra / 4 - yearOfEra / 100)
    val marchMonth = (5 * dayOfYear + 2) / 153
    val day = dayOfYear - (153 * marchMonth + 2) / 5 + 1
    val month = marchMonth + if (marchMonth < 10) 3 else -9
    // Hinnant の civil_from_days: 1-2 月は年跨ぎ扱いなので年を +1 する（欠けると 1 年ズレる）
    val year = (yearOfEra + era * 400 + if (month <= 2) 1 else 0).toInt()
    val hour = secsOfDay / 3_600
    val minute = (secsOfDay / 60) % 60
    val second = secsOfDay % 60
    return "${year.toString().padStart(4, '0')}-${month.pad2()}-${day.pad2()}T" +
        "${hour.pad2()}:${minute.pad2()}:${second.pad2()}Z"
}

private val ISO8601_REGEX =
    Regex("^(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d+)?(?:Z|([+-])(\\d{2})(?::?(\\d{2}))?)?$")

/** ISO8601 文字列 → epoch ミリ秒。読めない形は null（Swift `iso8601` 復路の自前実装）。 */
internal fun parseISO8601(s: String): Long? {
    val m = ISO8601_REGEX.matchEntire(s) ?: return null
    val (yearS, monthS, dayS, hourS, minuteS, secondS) = m.destructured
    val sign = m.groupValues[7]
    val offsetHour = m.groupValues[8].toLongOrNull() ?: 0L
    val offsetMinute = if (m.groupValues[9].isEmpty()) 0L else m.groupValues[9].toLong()
    val year = yearS.toLong()
    val month = monthS.toLong()
    val day = dayS.toLong()
    val hour = hourS.toLong()
    val minute = minuteS.toLong()
    val second = secondS.toLong()
    if (month !in 1..12 || day < 1 || hour > 23 || minute > 59 || second > 60) return null
    // days_from_civil（Howard Hinnant）
    val y = if (month <= 2) year - 1 else year
    val era = floorDiv(if (y >= 0) y else y - 399, 400L)
    val yearOfEra = y - era * 400
    val monthAdj = if (month > 2) month - 3 else month + 9
    val dayOfYear = (153 * monthAdj + 2) / 5 + day - 1
    val dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
    val days = era * 146_097 + dayOfEra - 719_468
    var seconds = days * 86_400 + hour * 3_600 + minute * 60 + second
    if (sign == "+") seconds -= offsetHour * 3_600 + offsetMinute * 60
    else if (sign == "-") seconds += offsetHour * 3_600 + offsetMinute * 60
    return seconds * 1000
}

private fun floorDiv(a: Long, b: Long): Long {
    val q = a / b
    // Kotlin の / は 0 方向丸め。異号かつ余りが出るとき -1 で真の floor へ寄せる
    return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q
}

private fun floorMod(a: Long, b: Long): Long = a - floorDiv(a, b) * b

private fun Long.pad2(): String = toString().padStart(2, '0')
private fun Int.pad2(): String = toString().padStart(2, '0')
