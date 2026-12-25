package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.HistoryStore
import app.konpeto.konpetools.core.api.makeTempDirectory
import app.konpeto.konpetools.core.api.removeRecursively
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 設定からの上限その場反映（縮小時に尾を落として save するか）。
 * `AppSettingsTests.swift` 同梱の `HistoryStoreMaxCountTests` の 1:1 移管。
 */
class HistoryStoreMaxCountTests {
    private var directory: String = ""

    @BeforeTest
    fun setUp() {
        directory = makeTempDirectory("MaxCountTests") ?: error("一時ディレクトリが作れない")
    }

    @AfterTest
    fun tearDown() {
        removeRecursively(directory)
    }

    @Test
    fun testUpdateMaxCountShrinksAndPersists() {
        val store = HistoryStore(directory = directory, maxCount = 10)
        for (text in listOf("a", "b", "c", "d", "e")) store.add(text)
        assertEquals(5, store.count)

        store.updateMaxCount(3)
        assertEquals(listOf("e", "d", "c"), store.items.map { it.text }, "縮小時は古い尾が落ちる")

        val reloaded = HistoryStore(directory = directory, maxCount = 10)
        reloaded.load()
        assertEquals(3, reloaded.count, "縮小結果が save されている")
    }

    @Test
    fun testUpdateMaxCountGrowingKeepsItems() {
        val store = HistoryStore(directory = directory, maxCount = 3)
        for (text in listOf("a", "b", "c", "d", "e")) store.add(text)
        assertEquals(3, store.count)

        store.updateMaxCount(10)
        assertTrue(store.add("f"))
        assertEquals(4, store.count, "拡大後は上限まで積める")
    }
}
