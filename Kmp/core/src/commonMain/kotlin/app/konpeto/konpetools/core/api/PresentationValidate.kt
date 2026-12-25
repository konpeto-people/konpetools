package app.konpeto.konpetools.core.api

// LT-System `LIMITS` と検証の移植（Swift `PresentationValidate` の契約写し）。
// **エラー文面は byte 一致が契約**（check-api.sh が `30 字まで` 等を検査する。客席に出る文面でもある）。
// `charLen` は JS の `[...s].length` と同じ**コードポイント数**（書記素クラスタ数ではない）。

/** 長さ上限（TS `LIMITS`）。散在リテラルにしない（AGENTS.md の集約方針）。 */
object PresentationLimits {
    /** 横流れで読める上限。意図的な仕様。 */
    const val COMMENT: Int = 30

    /** 弾幕に載らないので長くてよい。 */
    const val QUESTION: Int = 60

    /** ニックネーム。 */
    const val NICKNAME: Int = 12

    /** 議題タイトル。 */
    const val TOPIC_TITLE: Int = 40

    /** 議題詳細。 */
    const val TOPIC_DETAIL: Int = 200

    /** 待機注記。 */
    const val IDLE_NOTE: Int = 60

    /** 字幕 1 行（P22）。超えたらマイク画面が切る前提だがサーバでも弾く。 */
    const val SUBTITLE: Int = 120
}

/** 検証結果。TS の `{ ok: true, value } | { ok: false, error }`。ルート側は [Ng] を 422 `{error}` に写す。 */
sealed interface PresentationValidated<out T> {
    /** 検証通過。 */
    data class Ok<out T>(val value: T) : PresentationValidated<T>

    /** 検証失敗（エラー文面は契約）。 */
    data class Ng(val error: String) : PresentationValidated<Nothing>
}

/** 1 行テキストの検証（TS `line()`）。境界で正しく動く方を選ぶ。 */
object PresentationValidate {
    /** 絵文字やサロゲートペアを 1 字として数える（コードポイント数）。 */
    fun charLen(s: String): Int {
        TODO("P1-A") // K/N: String.codePointCount 系が common に無いため自前（surrogate ペア数え）
    }

    /**
     * JSON の生値を受けた検証。null = フィールド省略（undefined）、[PresentationJSON.Null] = JSON null。
     * 任意項目は省略/null を空文字として通し、必須項目は弾く。
     */
    fun comment(v: PresentationJSON?): PresentationValidated<String> = line(v, "comment", PresentationLimits.COMMENT, true)

    /** 質問の検証。 */
    fun question(v: PresentationJSON?): PresentationValidated<String> = line(v, "question", PresentationLimits.QUESTION, true)

    /** ニックネームの検証（任意）。 */
    fun nickname(v: PresentationJSON?): PresentationValidated<String> = line(v, "nickname", PresentationLimits.NICKNAME, false)

    /** 議題タイトルの検証。 */
    fun topicTitle(v: PresentationJSON?): PresentationValidated<String> = line(v, "title", PresentationLimits.TOPIC_TITLE, true)

    /** 議題詳細の検証（任意）。 */
    fun topicDetail(v: PresentationJSON?): PresentationValidated<String> = line(v, "detail", PresentationLimits.TOPIC_DETAIL, false)

    /** 待機注記の検証。 */
    fun idleNote(v: PresentationJSON?): PresentationValidated<String> = line(v, "idleNote", PresentationLimits.IDLE_NOTE, true)

    /** 字幕の検証。空を許す（`text: ""` は消去指示）。 */
    fun subtitle(v: PresentationJSON?): PresentationValidated<String> = line(v, "text", PresentationLimits.SUBTITLE, false)

    /** 共有ラベルの正規化（TS `shareLabel`）。非文字列は空、改行/NUL は空白 1 個に潰し trim 後コードポイント max 字で切る。 */
    fun label(value: PresentationJSON?, max: Int = 80): String {
        TODO("P1-A")
    }

    /** 共通の 1 行検証。 */
    fun line(value: PresentationJSON?, field: String, max: Int, required: Boolean): PresentationValidated<String> {
        TODO("P1-A")
    }

    /** `/[\r\n\u0000]+/g → " "`。SSE の data 行と上映 DOM を改行から守る。 */
    fun collapseLineBreaks(s: String): String {
        TODO("P1-A")
    }

    /**
     * JS の `String.prototype.trim()` が落とす集合（WhiteSpace + LineTerminator、U+FEFF 含む）。
     * Kotlin stdlib の trim は NBSP/全角/U+FEFF を落とさないため**自前集合**（レビュー#7）。
     */
    fun jsTrim(s: String): String {
        TODO("P1-A")
    }
}
