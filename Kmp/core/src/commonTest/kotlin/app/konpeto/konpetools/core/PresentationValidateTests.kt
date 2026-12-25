package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationJSON
import app.konpeto.konpetools.core.api.PresentationLimits
import app.konpeto.konpetools.core.api.PresentationTheme
import app.konpeto.konpetools.core.api.PresentationValidated
import app.konpeto.konpetools.core.api.PresentationValidate
import app.konpeto.konpetools.core.api.parsePresentationJSON
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * LT-System `packages/shared/src/index.test.ts` の validate / charLen / isTheme のポート
 * （`PresentationValidateTests.swift` の 1:1 移管）。`applySharedFrame` の分岐テストは
 * フロント側（JS）で生存しているため持たない（Swift 版も持たない関数）。
 */
class PresentationValidateTests {
    private fun json(s: String): PresentationJSON = PresentationJSON.Str(s)

    // --- charLen -----------------------------------------------------------

    @Test
    fun test絵文字とサロゲートペアは1字() {
        assertEquals(3, PresentationValidate.charLen("🙂🙂🙂"))
        assertEquals(3, PresentationValidate.charLen("𠮷野家")) // U+20BB7 は UTF-16 length だと 2 字になる
        assertEquals(2, "𠮷".encodeToUtf16Length(), "JS の `String.length` と同じ基準")
    }

    /** Kotlin の String.length は UTF-16 code unit 数（Swift の .utf16.count と同じ基準）。 */
    private fun String.encodeToUtf16Length(): Int = length

    // --- validate ----------------------------------------------------------

    @Test
    fun testコメントは30字まで31字は弾く() {
        if (PresentationValidate.comment(json("あ".repeat(PresentationLimits.COMMENT))) is PresentationValidated.Ng) {
            fail("30 字は通るはず")
        }
        val over = PresentationValidate.comment(json("あ".repeat(PresentationLimits.COMMENT + 1)))
        val error = (over as? PresentationValidated.Ng)?.error ?: return fail("弾くはず")
        assertTrue(error.contains("30 字まで"), error)
    }

    @Test
    fun test絵文字も1字として数える() {
        if (PresentationValidate.comment(json("🙂".repeat(30))) is PresentationValidated.Ng) fail("30 絵文字は通る")
        if (PresentationValidate.comment(json("🙂".repeat(31))) is PresentationValidated.Ok) fail("31 絵文字は弾く")
    }

    @Test
    fun test省略された任意項目は空文字必須項目はエラー() {
        // undefined は null、null は .Null として届く（ルートの `body?.field` 相当）
        when (val v = PresentationValidate.nickname(null)) {
            is PresentationValidated.Ok -> assertEquals("", v.value)
            else -> fail("任意は通る")
        }
        when (val v = PresentationValidate.topicDetail(PresentationJSON.Null)) {
            is PresentationValidated.Ok -> assertEquals("", v.value)
            else -> fail("null の任意は空文字")
        }
        if (PresentationValidate.comment(null) is PresentationValidated.Ok) fail("必須は弾く")
        if (PresentationValidate.nickname(PresentationJSON.Num(42.0)) is PresentationValidated.Ok) fail("数値は弾く")
    }

    @Test
    fun test改行は空白に直し前後の空白を落とす() {
        when (val v = PresentationValidate.comment(json("あ\r\nい\u0000う"))) {
            is PresentationValidated.Ok -> assertEquals("あ い う", v.value) // 連続する改行/NUL は 1 つの空白に潰れる
            else -> fail("通るはず")
        }
        when (val v = PresentationValidate.comment(json("  送る  "))) {
            is PresentationValidated.Ok -> assertEquals("送る", v.value)
            else -> fail("通るはず")
        }
        if (PresentationValidate.comment(json("   \n  ")) is PresentationValidated.Ok) fail("空扱いですべき")
    }

    @Test
    fun testNBSPと全角とFEFFだけは空扱いJSのtrim集合() {
        // ECMAScript の WhiteSpace に含まれるのに Swift/Kotlin の既定 trim が落とさない代表。
        // 「これだけの投稿」が TS では空エラー（＝こちらも空扱い）で一致していなければならない。
        // U+FEFF(ZWNBSP) はレビュー#7 で判明した欠落
        for (only in listOf("\u00A0", "\u3000", "\uFEFF", "\u2007", "\u202F")) {
            if (PresentationValidate.comment(json(only)) is PresentationValidated.Ok) {
                fail("U+${only[0].code.toString(16)} のみは空扱いで弾くべき")
            }
        }
        // 前後の trim も JS と同じ集合で落ちる
        when (val v = PresentationValidate.comment(json("\uFEFF送る\u3000"))) {
            is PresentationValidated.Ok -> assertEquals("送る", v.value)
            else -> fail("通るはず")
        }
    }

    @Test
    fun test質問は60字議題は40と200字() {
        if (PresentationValidate.question(json("質".repeat(60))) is PresentationValidated.Ng) fail()
        if (PresentationValidate.question(json("質".repeat(61))) is PresentationValidated.Ok) fail()
        if (PresentationValidate.topicTitle(json("題".repeat(40))) is PresentationValidated.Ng) fail()
        if (PresentationValidate.topicDetail(json("詳".repeat(200))) is PresentationValidated.Ng) fail()
        if (PresentationValidate.topicDetail(json("詳".repeat(201))) is PresentationValidated.Ok) fail()
    }

    // --- 字幕（P22）----------------------------------------------------------

    @Test
    fun test字幕は120字まで() {
        if (PresentationValidate.subtitle(json("あ".repeat(120))) is PresentationValidated.Ng) fail()
        if (PresentationValidate.subtitle(json("あ".repeat(121))) is PresentationValidated.Ok) fail()
        val v = PresentationValidate.subtitle(json("あ".repeat(120)))
        if (v is PresentationValidated.Ok) {
            assertEquals(PresentationLimits.SUBTITLE, PresentationValidate.charLen(v.value))
        }
    }

    @Test
    fun test字幕の空は通す消去指示() {
        when (val v = PresentationValidate.subtitle(json(""))) {
            is PresentationValidated.Ok -> assertEquals("", v.value)
            else -> fail()
        }
        when (val v = PresentationValidate.subtitle(json("   "))) {
            is PresentationValidated.Ok -> assertEquals("", v.value)
            else -> fail()
        }
    }

    @Test
    fun test字幕の改行は空白に直る() {
        when (val v = PresentationValidate.subtitle(json("字幕\n2 行目"))) {
            is PresentationValidated.Ok -> assertEquals("字幕 2 行目", v.value)
            else -> fail()
        }
    }

    // --- isTheme -------------------------------------------------------------

    /** `isTheme` 相当: 文字列 JSON から dark / light だけを認める（auto / white は通さない）。 */
    @Test
    fun testthemeはdarkとlightだけ認める() {
        assertEquals(PresentationTheme.DARK, PresentationJSON.Str("dark").themeValue)
        assertEquals(PresentationTheme.LIGHT, PresentationJSON.Str("light").themeValue)
        for (bad in listOf(
            PresentationJSON.Str("auto"), PresentationJSON.Str("white"),
            PresentationJSON.Str("SYSTEM"), PresentationJSON.Str(""),
            PresentationJSON.Null, PresentationJSON.Num(0.0),
        )) {
            assertNull(bad.themeValue, bad.toString())
        }
        assertNull(parsePresentationJSON("\"auto\"")?.themeValue)
    }
}
