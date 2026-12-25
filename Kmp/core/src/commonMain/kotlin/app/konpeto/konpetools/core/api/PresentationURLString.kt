package app.konpeto.konpetools.core.api

// base URL の正規化（散在リテラル集約・AGENTS.md「既定値は Core に集める」）。
// 末尾 `/` が混入すると `${base}/p/…` が `//p/…` になり **QR が読めない**（実測の回帰）。
// その防御（trim + 末尾スラッシュ除去）を 1 本に集める。
// **null 化（空→null）や保存方針は呼び出し側のまま**（層が違うので寄せない）。

/** base URL 系の文字列正規化（Swift `PresentationURLString` の契約写し）。 */
object PresentationURLString {
    /** 前後の空白を trim し、末尾の `/`（連続含む）を落とす。 */
    fun normalizedBase(raw: String): String {
        // Swift の CharacterSet.whitespaces = U+0020 と U+0009 のみ（改行は含ない）。
        // Kotlin の trim() は ISWSPACE 全集で範囲が違うため、集合を明示して 1:1 に寄せる。
        val trimmed = raw.trim { it == ' ' || it == '\t' }
        return trimmed.trimEnd('/')
    }
}
