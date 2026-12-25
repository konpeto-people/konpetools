package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.HistoryItem
import app.konpeto.konpetools.core.api.decodeHistoryJSON
import app.konpeto.konpetools.core.api.encodeHistoryJSON
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 保存形式（D-4）の前提: JSON encode → decode の往復で値が変わらないこと
 * （`HistoryItemTests.swift` の 1:1 移管。Swift の `JSONEncoder/JSONDecoder` 往復は
 * 当リポジトリの `history.json` codec 往復として写す）。
 */
class HistoryItemTests {

    /** JSON往復で等価。 */
    @Test
    fun testJSON往復で等価() {
        val item = HistoryItem(text = "こんにちは", dateMillis = 1_800_000_000_000L)
        val data = encodeHistoryJSON(listOf(item)).encodeToByteArray()
        val decoded = decodeHistoryJSON(data)
        assertEquals(listOf(item), decoded)
    }
}
