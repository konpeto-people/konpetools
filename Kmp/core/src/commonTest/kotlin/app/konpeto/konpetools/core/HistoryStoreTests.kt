package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.HistoryItem
import app.konpeto.konpetools.core.api.HistoryStore
import app.konpeto.konpetools.core.api.encodeHistoryJSON
import app.konpeto.konpetools.core.api.makeTempDirectory
import app.konpeto.konpetools.core.api.nowEpochMillis
import app.konpeto.konpetools.core.api.removeRecursively
import app.konpeto.konpetools.core.api.writeFileBytesAtomic
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `HistoryStore` の振る舞い: 追加 / 直前重複スキップ / 上限頭打ち / JSON 往復 / 壊れ JSON
 * （`HistoryStoreTests.swift` の 1:1 移管）。各テスト専用の一時ディレクトリを使い、
 * 実 Application Support は触らない。
 */
class HistoryStoreTests {
    private var directory: String = ""

    @BeforeTest
    fun setUp() {
        directory = makeTempDirectory("HistoryStoreTests") ?: error("一時ディレクトリが作れない")
    }

    @AfterTest
    fun tearDown() {
        removeRecursively(directory)
    }

    /** 件数上限の既定値を持つテスト用ストア。 */
    private fun makeStore(maxCount: Int = 3): HistoryStore =
        HistoryStore(directory = directory, maxCount = maxCount)

    @Test
    fun testAddPrependsNewestFirst() {
        val store = makeStore()
        assertTrue(store.add("one"))
        assertTrue(store.add("two"))
        assertEquals(listOf("two", "one"), store.items.map { it.text })
    }

    @Test
    fun testAddMovesExistingToFront() {
        val store = makeStore()
        assertTrue(store.add("a"))
        assertTrue(store.add("b"))
        assertTrue(store.add("c"))
        assertEquals(listOf("c", "b", "a"), store.items.map { it.text })

        // b を再選択 → [b, c, a]（重複を作らず先頭へ移動。ユーザー要望の LRU 挙動）
        assertTrue(store.add("b"))
        assertEquals(listOf("b", "c", "a"), store.items.map { it.text })

        // 先頭がそのまま再選択 → 変化なし（false）。直後重複のノイズもこれで消える
        assertFalse(store.add("b"))
        assertEquals(listOf("b", "c", "a"), store.items.map { it.text })
        assertEquals(3, store.count, "一意性が保たれ件数が増えない")
    }

    @Test
    fun testAddSkipsBlankText() {
        val store = makeStore()
        assertFalse(store.add(""))
        assertFalse(store.add("   \n\t "), "空白のみのテキストは履歴に入れない")
        assertEquals(0, store.count)
    }

    @Test
    fun testAddTrimsSurroundingWhitespace() {
        val store = makeStore()
        assertTrue(store.add("  hello \n"))
        assertEquals("hello", store.items.firstOrNull()?.text)
    }

    @Test
    fun testCapDropsOldest() {
        val store = makeStore(maxCount = 3)
        for (text in listOf("a", "b", "c", "d")) {
            store.add(text)
        }
        assertEquals(3, store.count)
        assertEquals(listOf("d", "c", "b"), store.items.map { it.text }, "古い尾が落ちる")
    }

    @Test
    fun testSaveLoadRoundTrip() {
        val store = makeStore()
        store.add("first")
        store.add("second")

        val reloaded = makeStore()
        reloaded.load()
        assertEquals(listOf("second", "first"), reloaded.items.map { it.text })
        val savedDate = store.items.first().dateMillis.toDouble()
        val loadedDate = reloaded.items.first().dateMillis.toDouble()
        // iso8601 往復で秒オーダーの丸め以内（Swift テストの accuracy: 1.0 秒 = 1000ms 相当）
        assertEquals(savedDate, loadedDate, 1000.0)
    }

    @Test
    fun testLoadCorruptedJSONStartsEmpty() {
        val store = makeStore()
        store.add("keep-me")
        assertTrue(writeFileBytesAtomic(store.fileURL, "not json {{{".encodeToByteArray()))

        val reloaded = makeStore()
        reloaded.load()
        assertEquals(0, reloaded.count, "壊れた JSON では空開始（起動が最優先）")
        assertTrue(reloaded.add("fresh"), "空開始後も普通に追加できる")
    }

    @Test
    fun testLoadWithoutFileStartsEmpty() {
        val store = makeStore()
        store.load() // ファイル無しで落ちないこと
        assertEquals(0, store.count)
    }

    @Test
    fun testLoadDedupesKeepingMostRecent() {
        // 重複込みの旧ファイル [a, b, b, z]（新しい順）→ 最初の出現だけ残して [a, b, z]
        val store = makeStore()
        val base = nowEpochMillis()
        val legacy = listOf("a", "b", "b", "z").mapIndexed { offset, text ->
            HistoryItem(text = text, dateMillis = base - offset * 1000L)
        }
        // 保存フォーマットに合わせて書く（iso8601 codec 経由 = Swift の JSONEncoder .iso8601 と同じ形式）
        assertTrue(writeFileBytesAtomic(store.fileURL, encodeHistoryJSON(legacy).encodeToByteArray()))

        val reloaded = makeStore()
        reloaded.load()
        assertEquals(listOf("a", "b", "z"), reloaded.items.map { it.text }, "重複は出現位置が新しい方だけ残す")
    }
}
