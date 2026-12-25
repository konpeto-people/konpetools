package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationJSON
import app.konpeto.konpetools.core.api.PresentationJSONEncode
import app.konpeto.konpetools.core.api.parsePresentationJSON
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `PresentationJSONEncode` のバイト契約 golden（レビュー#8・`PresentationJSONEncodeTests.swift` の
 * 1:1 移管）。期待値は実 bun（1.4.4）の `JSON.stringify` 実測出力を固定したもので、手書きではない。
 * ここが壊れると autosave / SSE data 行 / export の TS 相互運用契約が音もなく壊れる。
 */
class PresentationJSONEncodeTests {
    // --- string(): JSON.stringify とのエスケープ一致 -----------------------------------

    @Test
    fun test文字列エスケープはJSONstringifyと一致() {
        // 期待値は bun 実測（前後の `"` も含めて string() の戻り値）。
        // 制御文字は小文字 hex の \u00xx、\b \t \n \f \r は短縮形、
        // " \ 以外はそのまま（/ も日本語も絵文字もエスケープしない）
        assertEquals("\"plain ascii\"", PresentationJSONEncode.string("plain ascii"))
        assertEquals("\"日本語 🎉 emoji\"", PresentationJSONEncode.string("日本語 🎉 emoji"))
        assertEquals("\"quote \\\" backslash \\\\ slash /\"", PresentationJSONEncode.string("quote \" backslash \\ slash /"))
        assertEquals(
            "\"tab\\tnew\\nline\\r cr feedform\\f backspace\\b\"",
            PresentationJSONEncode.string("tab\tnew\nline\r cr feedform\u000C backspace\u0008"),
        )
        assertEquals(
            "\"nul\\u0000 ctrl\\u0001\\u001f unitsep\\u001f\"",
            PresentationJSONEncode.string("nul\u0000 ctrl\u0001\u001F unitsep\u001F"),
        )
    }

    @Test
    fun testU2028とU2029はエスケープせずそのまま出す() {
        // ES2019 (JSON superset) 以降、JSON.stringify は U+2028/2029 を raw で出す。
        // SSE の data 行はこの raw 出力に依存している（エスケープされたら契約変更）
        val compact = PresentationJSONEncode.string("a\u2028b\u2029c")
        assertEquals("\"a\u2028b\u2029c\"", compact)
        assertFalse(compact.contains("\\u"))
    }

    // --- pretty(): JSON.stringify(x, null, 2) 一致 --------------------------------------

    /** bun `JSON.stringify(obj)` の実測 compact 入力。 */
    private val prettyCompact =
        """{"a":1,"b":"x{y}z,\"a\":b,c","c":{},"d":[],"e":[1,[2,{"k v":": , {\"}"}]],"nested":{"deep":{"arr":["}","{","\"\\\""]}},"empty str":""}"""

    /** 同 obj の `JSON.stringify(obj, null, 2)` 実測出力（bun golden。Kotlin raw string の先頭改行は Swift  multiline と同じよう落とす）。 */
    private val prettyGolden = """
{
  "a": 1,
  "b": "x{y}z,\"a\":b,c",
  "c": {},
  "d": [],
  "e": [
    1,
    [
      2,
      {
        "k v": ": , {\"}"
      }
    ]
  ],
  "nested": {
    "deep": {
      "arr": [
        "}",
        "{",
        "\"\\\""
      ]
    }
  },
  "empty str": ""
}""".removePrefix("\n")

    @Test
    fun testprettyは文字列内の括弧コンマを誤爆させない() {
        // 文字列の中の `{ } , : "` でインデントや改行が変わってはいけない。
        // 空の {} [] は 1 行維持。コロン後 1 空格（JSON.stringify と同じ）
        assertEquals(prettyGolden, PresentationJSONEncode.pretty(prettyCompact))
    }

    @Test
    fun testprettyはトップレベル配列と空コンテナも一致() {
        val compact = """[{"a":[1,{}]},[],"x"]"""
        val golden = """
[
  {
    "a": [
      1,
      {}
    ]
  },
  [],
  "x"
]""".removePrefix("\n")
        assertEquals(golden, PresentationJSONEncode.pretty(compact))
    }

    // --- encode(PresentationJSON): 透過 JSON の決定性 ------------------------------------

    @Test
    fun test透過JSONはキーソート順で決定性を出す() {
        // オブジェクトのキー順は入力順を保持しない代わりに**アルファベット順**で固定
        // （signal 中継の決定性。byte 一致契約はないが、同じ入力→同じ出力でなければならない）
        val data = """{"b":1,"a":[{"y":null,"x":"'"}],"z":[1.5,-2.25,true,false,[1,2],null]}"""
        val v = parsePresentationJSON(data) ?: return kotlin.test.fail("入力が読めない")
        assertEquals(
            """{"a":[{"x":"'","y":null}],"b":1,"z":[1.5,-2.25,true,false,[1,2],null]}""",
            PresentationJSONEncode.encode(v),
        )
        // 同じ入力の再エンコードは同一（ソート安定性）
        assertEquals(PresentationJSONEncode.encode(v), PresentationJSONEncode.encode(v))
    }

    @Test
    fun test透過JSONの数値は整数値なら整数形() {
        assertEquals("300", PresentationJSONEncode.encode(PresentationJSON.Num(300.0)))
        assertEquals("-7", PresentationJSONEncode.encode(PresentationJSON.Num(-7.0)))
        assertEquals("1.5", PresentationJSONEncode.encode(PresentationJSON.Num(1.5)))
        assertEquals("0", PresentationJSONEncode.encode(PresentationJSON.Num(0.0)))
        // 範囲外は double 形のまま（intValue が nil を返す境界と非対称にならない。レビュー#6 系）
        assertEquals("1e+300", PresentationJSONEncode.encode(PresentationJSON.Num(1e300)))
    }
}
