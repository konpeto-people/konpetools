package app.konpeto.konpetools.core.api

import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * クリップボードに一度以上載ったテキストの履歴項目（Swift `HistoryItem` の契約写し）。
 *
 * 保存は JSON 1 ファイル（D-4）。`text` と日時だけ持つ。
 * Swift の `Date` に対応する保持は **epoch ミリ秒**（Core を platform 依存から守る）。
 * `history.json` の互換フォーマットは ISO8601 文字列・キーは `date`/`text` の sorted 順 —
 * 変換は [HistoryStore] の JSON 層責任（既存ファイルが読めること byte レベルの契約）。
 */
data class HistoryItem(
    /** 当時ペーストボードに載っていたテキスト。 */
    val text: String,
    /** 履歴に入った時刻（epoch ミリ秒）。 */
    val dateMillis: Long,
)

/** 現在の時刻（epoch ミリ秒）。テストでは固定値を注入する（既定の「今」はこの口だけ）。 */
fun nowEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()
