package app.konpeto.konpetools.core.api

// プレゼンツール（LT-System 移植）のドメイン型（Swift `PresentationModels` の契約写し）。
// LT-System `packages/shared/src/index.ts` との JSON 相互運用が契約:
// **キー名・型・キー順・エスケープまで TS 版と一致**させる（autosave.json / SSE data）。
// 詳細なセマンティクスは Swift 側 `Core/Sources/KonpeToolsCore/PresentationModels.swift` が正。

/** 背景（P20）。画面は「未定」を扱わない。JSON raw = `"dark"`/`"light"` */
enum class PresentationTheme(val rawValue: String) {
    DARK("dark"), LIGHT("light"),
    ;

    companion object {
        fun fromRaw(raw: String?): PresentationTheme? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** 背景の既定。API 境界で `"white"` や `"auto"` は通さない。 */
val presentationDefaultTheme: PresentationTheme = PresentationTheme.DARK

/** 待機中の注記（P21）。上映の待機画面で QR の下に出る文面。 */
const val PRESENTATION_DEFAULT_IDLE_NOTE = "QR を読み込むと書き込めます"

/** 上映中の種類 → 画面に出す語。司会ヘッダ / 上映 badge / 参加者 footer が同じ 1 本を読む。 */
val presentationOnairLabel: Map<PresentationOnairKind, String> = mapOf(
    PresentationOnairKind.TOPIC to "議題",
    PresentationOnairKind.QUESTION to "質問",
    PresentationOnairKind.TOC to "目次",
)

/** 認可の 4 ロール。防御はトークンの長さではなく**ロール分離**で決まる。JSON raw は小文字名。 */
enum class PresentationRole(val rawValue: String) {
    PARTICIPANT("participant"), DISPLAY("display"), HOST("host"), MIC("mic"),
    ;

    companion object {
        fun fromRaw(raw: String?): PresentationRole? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** 投稿・質問の 1 件の種類。 */
enum class PresentationItemKind(val rawValue: String) {
    COMMENT("comment"), QUESTION("question"),
    ;

    companion object {
        fun fromRaw(raw: String?): PresentationItemKind? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** 上映中の対象の種類。 */
enum class PresentationOnairKind(val rawValue: String) {
    TOPIC("topic"), QUESTION("question"), TOC("toc"),
    ;

    companion object {
        fun fromRaw(raw: String?): PresentationOnairKind? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** 画面共有の状態（低頻度 4 状態だけ）。 */
enum class PresentationShareState(val rawValue: String) {
    OFF("off"), CONNECTING("connecting"), LIVE("live"), ERROR("error"),
    ;

    companion object {
        fun fromRaw(raw: String?): PresentationShareState? = entries.firstOrNull { it.rawValue == raw }
    }
}

/** 画面共有の種類。 */
enum class PresentationShareKind(val rawValue: String) {
    SCREEN("screen"), CAMERA("camera"),
    ;

    companion object {
        fun fromRaw(raw: String?): PresentationShareKind? = entries.firstOrNull { it.rawValue == raw }
    }
}

/**
 * 投稿・質問の 1 件。`hidden` は `true` のときだけ JSON キーを出す（TS は未設定キーを書かない）。
 * **記録は消さない** — 上映から消した事実として司会一覧と export に残る。
 */
data class PresentationItem(
    val id: String,
    val seq: Long,
    val kind: PresentationItemKind,
    val text: String,
    val nickname: String,
    val createdAt: Long,
    val hidden: Boolean? = null,
)

/** 議題。 */
data class PresentationTopic(
    val id: String,
    val title: String,
    val detail: String,
    val createdAt: Long,
)

/** 上映中の参照（kind + id の最小組）。 */
data class PresentationOnairRef(
    val kind: PresentationOnairKind,
    val id: String,
)

/** 上映中の**画面用射影**（タイトル・詳細・目次まで持った配信形）。 */
data class PresentationOnairView(
    val kind: PresentationOnairKind? = null,
    val id: String? = null,
    val title: String? = null,
    val detail: String? = null,
    val toc: List<String>? = null,
) {
    companion object {
        /** 上映待ちの空枠。 */
        val WAITING = PresentationOnairView()
    }
}

/** 司会コントロール（停止・拍手・字幕）。 */
data class PresentationControl(
    val paused: Boolean,
    val clap: Boolean,
    val subtitles: Boolean,
)

/** 字幕 1 フレーム（P22）。 */
data class PresentationSubtitleFrame(
    val text: String,
    val isFinal: Boolean,
)

/**
 * 画面共有の状態。**司会→上映だけを結ぶライブ専用**なので ring buffer に載せない。
 * `kind` は常にキーを出す（TS は off のとき `kind: null`）。
 */
data class PresentationShare(
    val state: PresentationShareState,
    val kind: PresentationShareKind? = null,
    /** 共有中のウィンドウ名（ブラウザに許可したままの文字列）。UI 表示にだけ使う。 */
    val label: String = "",
    val updatedAt: Long = 0,
) {
    companion object {
        /** 共有オフの既定。 */
        val OFF = PresentationShare(state = PresentationShareState.OFF, kind = null, label = "", updatedAt = 0)
    }
}

/** WebRTC シグナリングで透過する type（これ以外はサーバが弾く）。 */
val presentationShareSignalTypes: Set<String> = setOf("offer", "answer", "ice", "ready")

/** 4 ロール分のトークン組（URL に載る 22 字 base64url）。 */
data class PresentationTokens(
    val p: String,
    val d: String,
    val h: String,
    val m: String,
)

/** サーバ正の状態（autosave の `session` に相当）。JSON は TS と相互読み書き可能が契約。 */
data class PresentationSession(
    val tokens: PresentationTokens,
    val baseUrl: String,
    val startedAt: Long,
    val seq: Long,
    val topics: List<PresentationTopic>,
    val items: List<PresentationItem>,
    val onair: PresentationOnairRef?,
    val control: PresentationControl,
    val share: PresentationShare,
    val theme: PresentationTheme,
    val idleNote: String,
)

/** 上映画面への配信状態。 */
data class PresentationDisplayState(
    val seq: Long,
    val onair: PresentationOnairView,
    val control: PresentationControl,
    val share: PresentationShare,
    val theme: PresentationTheme,
    val idleNote: String,
)

/** 司会画面への配信状態（上映射影 + topics/items 全量）。 */
data class PresentationHostState(
    val seq: Long,
    val onair: PresentationOnairView,
    val control: PresentationControl,
    val share: PresentationShare,
    val theme: PresentationTheme,
    val idleNote: String,
    val topics: List<PresentationTopic>,
    val items: List<PresentationItem>,
)

/** 参加者（パッド）画面への配信状態。 */
data class PresentationPadState(
    val seq: Long,
    val onair: PresentationOnairView,
)

/** 起動時に司会へ渡す 4 ロール URL 群。 */
data class PresentationURLs(
    val base: String,
    val local: String,
    val participant: String,
    val display: String,
    val host: String,
    /** マイク画面（P22 字幕）。https か localhost でしか開けないのでコピー元として置く。 */
    val mic: String,
)

/** 保存・自動保存の既定（散在リテラルにしない）。相対パスはホームから解決する。 */
object PresentationDefaults {
    /** リッスンポートの既定（TS / `lts` と同じ 8787）。 */
    const val PORT: Int = 8787

    /** ポート設定の許容域（特権ポートを除く）。 */
    val PORT_RANGE: IntRange = 1024..65535

    /** autosave の既定先（ホーム相対）。 */
    const val AUTOSAVE_RELATIVE_PATH: String = "Library/Application Support/KonpeTools/lt/autosave.json"

    /** 自動保存の間隔（TS main.ts の 60 秒と同じ。SSE heartbeat とは別物）。 */
    const val AUTOSAVE_EVERY_MS: Long = PresentationState.EXPORT_EVERY_MS
}

/** 保存スナップショット（autosave.json の中身）。`version` は 1 固定。 */
data class PresentationSnapshot(
    val version: Int = 1,
    val exportedAt: Long,
    val session: PresentationSession,
)

/**
 * SSE のイベント名。**TS の EVT と同じキー順**を持つ（配信範囲の表検査が順に依存する）。
 * 新しいイベントを足したら司会・上映の分岐と [ALL_IN_ORDER] を必ず更新する。
 */
object PresentationEvent {
    /** 再接続時の全量。 */
    const val SNAPSHOT: String = "snapshot"
    const val ITEM: String = "item"
    const val TOPICS: String = "topics"
    const val ONAIR: String = "onair"
    const val CONTROL: String = "control"
    const val HIDE: String = "hide"
    const val CLEAR: String = "clear"
    /** 共有状態の変化。off / connecting / live / error の 4 状態だけ（低頻度）。 */
    const val SHARE: String = "share"
    /** 背景。司会と上映が同じフレームで従う（参加者には流れない）。 */
    const val THEME: String = "theme"
    /** 待機中の注記（P21）。 */
    const val IDLE_NOTE: String = "idle_note"
    /** WebRTC シグナリング中継。**ring buffer を通らない**（高頻度・volatile）。 */
    const val SIGNAL: String = "share-signal"
    /** 字幕（P22）。**relay 経路**。上映だけに流れる。 */
    const val SUBTITLE: String = "subtitle"
    /** heartbeat。必ず **event として**送る（`: hb` コメント行にすると watchdog が誤発火する）。 */
    const val HEARTBEAT: String = "hb"

    /** TS の `Object.values(EVT)` と同じ順。 */
    val ALL_IN_ORDER: List<String> = listOf(
        SNAPSHOT, ITEM, TOPICS, ONAIR, CONTROL, HIDE, CLEAR, SHARE, THEME, IDLE_NOTE, SIGNAL, SUBTITLE, HEARTBEAT,
    )
}

/**
 * JSON の生値（サーバが中を見ずに中継するもの：WebRTC signal など）。
 * TS 出力をそのまま読み、そのまま書き返せるのが autosave/配信の相互運用契約。
 * （Swift の `PresentationJSON` indirect enum に対応。ケース名対応:
 * string→[Str] number→[Num] bool→[Bool] array→[Arr] object→[Obj] null→[Null]）
 */
sealed interface PresentationJSON {
    /** JSON 文字列。 */
    data class Str(val value: String) : PresentationJSON

    /** JSON 数値。整数値なら整数のまま出す（TS JSON.stringify と同じ形）。 */
    data class Num(val value: Double) : PresentationJSON

    /** JSON 真偽。 */
    data class Bool(val value: Boolean) : PresentationJSON

    /** JSON 配列。 */
    data class Arr(val items: List<PresentationJSON>) : PresentationJSON

    /** JSON オブジェクト（キー順を保つため LinkedHashMap を使うこと）。 */
    data class Obj(val fields: Map<String, PresentationJSON>) : PresentationJSON

    /** JSON null。 */
    data object Null : PresentationJSON

    /** TS 的な数値フィールド検査用。整数値でなければ null（`since=1.5` を弾くのに使う）。 */
    val intValue: Int?
        get() = (this as? Num)?.intValueOrNull()

    /** 文字列でなければ null。 */
    val stringValue: String?
        get() = (this as? Str)?.value

    /** `isTheme` 相当。`"auto"` 等は通さない。 */
    val themeValue: PresentationTheme?
        get() = PresentationTheme.fromRaw(stringValue)

    /** signal payload の type フィールド（offer/answer/ice/ready 以外はサーバが弾く）。 */
    val signalType: String?
        get() = (this as? Obj)?.fields?.get("type")?.stringValue
}

/** encode/intValue で同じ境界を見る絶対値上限（Int に安全に載る範囲。レビュー#6）。 */
const val PRESENTATION_JSON_INT_SAFE_BOUND: Double = 9.2e18

/** [PresentationJSON.Num] の安全な整数化。境界外・非整数は null。 */
fun PresentationJSON.Num.intValueOrNull(): Int? {
    TODO("P1-A")
}

/**
 * JSON 文字列 → [PresentationJSON]。壊れた JSON は null（呼び出し側の「壊れていたら新規開始」
 * フォールバックに乗せる）。**パース自前は外部依存ゼロの方針・A の実装責任**（kb-kotlin-native）。
 */
fun parsePresentationJSON(text: String): PresentationJSON? {
    TODO("P1-A")
}

/** 配信フレームの data。型があるものは型で、透過するもの（signal など）は [Json] で持つ。 */
sealed interface PresentationFrameData {
    /** 投稿・質問 1 件。 */
    data class Item(val value: PresentationItem) : PresentationFrameData

    /** 議題全量。 */
    data class Topics(val value: List<PresentationTopic>) : PresentationFrameData

    /** 上映射影。 */
    data class Onair(val value: PresentationOnairView) : PresentationFrameData

    /** 司会コントロール。 */
    data class Control(val value: PresentationControl) : PresentationFrameData

    /** 投稿を 1 件隠す。 */
    data class Hide(val id: String) : PresentationFrameData

    /** スクリーン消去。 */
    data object Clear : PresentationFrameData

    /** 共有状態。 */
    data class Share(val value: PresentationShare) : PresentationFrameData

    /** 背景。 */
    data class Theme(val value: PresentationTheme) : PresentationFrameData

    /** 待機注記。 */
    data class IdleNote(val value: String) : PresentationFrameData

    /** 字幕 1 フレーム。 */
    data class Subtitle(val value: PresentationSubtitleFrame) : PresentationFrameData

    /** 上映向け射影（snapshot フレーム用）。 */
    data class DisplayState(val value: PresentationDisplayState) : PresentationFrameData

    /** 司会向け射影（snapshot フレーム用）。 */
    data class HostState(val value: PresentationHostState) : PresentationFrameData

    /** 透過 JSON。 */
    data class Json(val value: PresentationJSON) : PresentationFrameData
}

/**
 * SSE に載る 1 フレーム。`seq: 0` は relay 専用（`id:` を出さず last-event-id を汚さない）。
 * [sseData] は TS `JSON.stringify` と同じキー順・エスケープの JSON 文字列
 * （[PresentationJSONEncode] 手書きを使う。標準ライブラリ JSON はキー順と `/` エスケープが JS と違う）。
 */
data class PresentationFrame(
    val seq: Long,
    val event: String,
    val data: PresentationFrameData,
) {
    /** SSE の `data:` 行に載せる JSON 文字列。 */
    fun sseData(): String {
        TODO("P1-A")
    }
}
