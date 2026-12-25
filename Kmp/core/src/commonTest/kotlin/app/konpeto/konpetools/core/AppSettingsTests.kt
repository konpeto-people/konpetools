package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.AppSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `AppSettings`（ストア上書き・clamp）の振る舞い（`AppSettingsTests.swift` の 1:1 移管）。
 * `InMemoryKeyValueStore` を注入し、実設定を汚さない。
 */
class AppSettingsTests {

    @Test
    fun testDefaultsWhenUnset() {
        val settings = AppSettings(InMemoryKeyValueStore())
        assertEquals(AppSettings.DEFAULT_MAX_HISTORY_COUNT, settings.maxHistoryCount)
        assertEquals(AppSettings.DEFAULT_POLL_INTERVAL, settings.pollInterval, 0.001)
        assertNull(settings.shortcutKeyCode)
        assertNull(settings.shortcutModifiers)
        assertNull(settings.shortcutDisplay)
    }

    @Test
    fun testRoundTrip() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        settings.maxHistoryCount = 300
        settings.shortcutKeyCode = 4u
        settings.shortcutModifiers = 2304u
        settings.shortcutDisplay = "⌥⌘V"

        val reloaded = AppSettings(store)
        assertEquals(300, reloaded.maxHistoryCount)
        assertEquals(4u, reloaded.shortcutKeyCode)
        assertEquals(2304u, reloaded.shortcutModifiers)
        assertEquals("⌥⌘V", reloaded.shortcutDisplay)
    }

    @Test
    fun testClampProtectsAgainstExtremeAndCorruptValues() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        settings.maxHistoryCount = 999_999
        assertEquals(2000, settings.maxHistoryCount, "書き込み時 clamp")

        // plist を直接壊しに来た想定: 型違い・負数をねじ込んで読み取り側でも救われること
        store.putRaw("maxHistoryCount", -5L)
        store.putRaw("shortcutKeyCode", "not a number")
        store.putRaw("shortcutModifiers", -1L)
        val reloaded = AppSettings(store)
        assertEquals(1, reloaded.maxHistoryCount)
        assertNull(reloaded.shortcutKeyCode, "型違いは未設定扱い")
        assertNull(reloaded.shortcutModifiers, "負数は未設定扱い")
    }

    @Test
    fun testClearShortcut() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        settings.shortcutKeyCode = 8u
        settings.shortcutDisplay = "⌃⌘C"
        settings.clearShortcut()
        val reloaded = AppSettings(store)
        assertNull(reloaded.shortcutKeyCode)
        assertNull(reloaded.shortcutDisplay)
    }

    @Test
    fun testPerIdUserShortcutRoundTripAndClear() {
        val store = InMemoryKeyValueStore()
        val settings = AppSettings(store)
        assertNull(settings.userShortcut("tile-left"), "未設定は nil（シェルが既定を使う）")

        settings.setUserShortcut(id = "tile-left", keyCode = 123u, modifiers = 256u, display = "⌘←")
        val got = settings.userShortcut("tile-left")
        assertEquals(123u, got?.keyCode)
        assertEquals(256u, got?.modifiers)
        assertEquals("⌘←", got?.display)

        // id が違えば独立。
        assertNull(settings.userShortcut("tile-right"))

        settings.clearUserShortcut("tile-left")
        assertNull(AppSettings(store).userShortcut("tile-left"))
    }

    @Test
    fun testPerIdUserShortcut壊れ値は未設定扱い() {
        // 3 値揃って初めて「設定済み」。欠け・負数・型違いは nil として救う。
        val store = InMemoryKeyValueStore()
        store.putRaw("shortcut.tile-left.keyCode", 123L)
        store.putRaw("shortcut.tile-left.modifiers", -1L)
        store.putRaw("shortcut.tile-left.display", "⌘←")
        assertNull(AppSettings(store).userShortcut("tile-left"), "負数は未設定扱い")

        store.remove("shortcut.tile-left.modifiers")
        store.putRaw("shortcut.tile-left.modifiers", 256L)
        store.remove("shortcut.tile-left.display")
        assertNull(AppSettings(store).userShortcut("tile-left"), "表示欠けは設定済みと見なさない")
    }

    @Test
    fun testTilingDragRestore既定trueと書き込み往復() {
        val store = InMemoryKeyValueStore()
        assertTrue(AppSettings(store).tilingDragRestoreEnabled, "既定は ON（甜品）")
        AppSettings(store).tilingDragRestoreEnabled = false
        assertFalse(AppSettings(store).tilingDragRestoreEnabled, "off が保存・再読込で保持")
    }

    @Test
    fun testDebugLog既定offと書き込み往復() {
        val store = InMemoryKeyValueStore()
        assertFalse(AppSettings(store).debugLogEnabled, "既定 OFF（通常は書かない）")
        AppSettings(store).debugLogEnabled = true
        assertTrue(AppSettings(store).debugLogEnabled, "ON が保存・再読込で保持")
    }
}
