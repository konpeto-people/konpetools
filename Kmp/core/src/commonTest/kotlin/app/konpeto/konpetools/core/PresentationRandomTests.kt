package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.PresentationRandom
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** LT-System `packages/shared/src/index.test.ts` のトークン / id 生成のポート（1:1 移管）。 */
class PresentationRandomTests {

    @Test
    fun test22文字のbase64urlでisTokenShapeが機能する() {
        val token = PresentationRandom.newToken()
        assertEquals(22, token.length)
        assertTrue(PresentationRandom.isTokenShape(token))
    }

    @Test
    fun test短い長い記号混じりは形だけで弾く() {
        assertFalse(PresentationRandom.isTokenShape("short"))
        assertFalse(PresentationRandom.isTokenShape("A".repeat(23)))
        assertFalse(PresentationRandom.isTokenShape("A".repeat(21) + "+"))
        assertFalse(PresentationRandom.isTokenShape(null))
    }

    @Test
    fun testトークン1000個作っても衝突しない() {
        val set = (0 until 1000).map { PresentationRandom.newToken() }.toSet()
        assertEquals(1000, set.size)
    }

    @Test
    fun testnewIdはprefixが付いて短く揃う() {
        val id = PresentationRandom.newId("c")
        assertTrue(id.startsWith("c_"), id)
        // TS は 6 バイトを 2 桁 base36 で 12 字。形式（字母 [0-9a-z]）も揃える（autosave 相互読込で入ってくる）
        assertEquals("c_".length + 12, id.length)
        val body = id.substring(2)
        assertTrue(body.all { it in '0'..'9' || it in 'a'..'z' }, id)
        val set = (0 until 1000).map { PresentationRandom.newId("c") }.toSet()
        assertEquals(1000, set.size)
    }
}
