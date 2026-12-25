package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationJSON
import app.konpeto.konpetools.core.api.PRESENTATION_JSON_INT_SAFE_BOUND
import app.konpeto.konpetools.core.api.parsePresentationJSON
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * `PresentationJSON` の数値変換契約（レビュー#6・`PresentationJSONTests.swift` の 1:1 移管）。
 * 外部ファイル（autosave.json）とリクエストボディの両方から入る生数値を、
 * 整数化変換でトラップせずに断ること。encode 側と intValue 側で同じ境界を見ることを固定する。
 *
 * 注（K/N 移植）: Swift の `Int` は 64bit なので `intValue` は `Long?`（司会判断で契約読み替え・
 * 2026-12-25 P1-REPORT 申請②）。Swift と同じ幅で同じ境界を見る。
 */
class PresentationJSONTests {

    @Test
    fun test範囲外数値はintValueがnilでトラップしない() {
        // 1e300 は有限 Double なので isFinite を通るが整数に載らない（旧実装はここで trap）
        assertNull(PresentationJSON.Num(1e300).intValue)
        assertNull(PresentationJSON.Num(-1e300).intValue)
        assertNull(PresentationJSON.Num(PRESENTATION_JSON_INT_SAFE_BOUND).intValue, "境界ちょうどは外側")
        assertNull(PresentationJSON.Num(-PRESENTATION_JSON_INT_SAFE_BOUND).intValue)
        // 非有限は従来どおり nil
        assertNull(PresentationJSON.Num(Double.POSITIVE_INFINITY).intValue)
        assertNull(PresentationJSON.Num(Double.NEGATIVE_INFINITY).intValue)
        assertNull(PresentationJSON.Num(Double.NaN).intValue)
    }

    @Test
    fun test通常の整数は従来どおり通る() {
        assertEquals(300L, PresentationJSON.Num(300.0).intValue)
        assertEquals(-7L, PresentationJSON.Num(-7.0).intValue)
        // Swift と同じ 64bit 幅: 境界内は整数として通る（32bit では載らない値も）
        assertEquals(9_000_000_000_000_000_000L, PresentationJSON.Num(9.0e18).intValue, "境界内は整数として通る")
        assertNull(PresentationJSON.Num(1.5).intValue, "整数値でないのは従来どおり nil")
        assertNull(PresentationJSON.Str("300").intValue)
    }

    @Test
    fun testparse経由の壊れたseqもnil落ちする() {
        // 実経路: autosave/リクエストと同じ JSON パーサ入口で `seq: 1e300` を読む。
        // intValue が nil を返せば呼び出し側（fromSnapshot）の「壊れていたら新規開始」に乗る
        val v = parsePresentationJSON("""{"session":{"seq":1e300}}""") ?: return kotlin.test.fail("session が object として読めない")
        val s = (v as? PresentationJSON.Obj)?.fields?.get("session") as? PresentationJSON.Obj
            ?: return kotlin.test.fail("session が object として読めない")
        assertNull(s.fields["seq"]?.intValue, "1e300 は nil でなければ Int(d) トラップ経路に戻る")
    }
}
