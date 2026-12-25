package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.KeyValueStore

/**
 * テスト用メモリ KeyValueStore（実設定を汚さない注入穴。Swift テストの
 * `UserDefaults(suiteName:)` 相当）。壊れ値テスト用に型違いの生値を直接置ける。
 */
class InMemoryKeyValueStore : KeyValueStore {
    private val values = LinkedHashMap<String, Any>()

    /** 型違い・負数を「plist を直接壊しに来た」想定でねじ込む（Swift テストの `defaults.set(...)` 相当）。 */
    fun putRaw(key: String, value: Any) {
        values[key] = value
    }

    override fun integer(forKey: String): Long? = when (val v = values[forKey]) {
        is Long -> v
        is Int -> v.toLong()
        else -> null
    }

    override fun setInteger(forKey: String, value: Long) {
        values[forKey] = value
    }

    /** Swift の NSNumber ブリッジ寄せ: 実数の他に整数値も Double として読める。 */
    override fun double(forKey: String): Double? = when (val v = values[forKey]) {
        is Double -> v
        is Long -> v.toDouble()
        is Int -> v.toDouble()
        else -> null
    }

    override fun setDouble(forKey: String, value: Double) {
        values[forKey] = value
    }

    override fun boolean(forKey: String): Boolean? = values[forKey] as? Boolean

    override fun setBoolean(forKey: String, value: Boolean) {
        values[forKey] = value
    }

    override fun string(forKey: String): String? = values[forKey] as? String

    override fun setString(forKey: String, value: String) {
        values[forKey] = value
    }

    override fun remove(forKey: String) {
        values.remove(forKey)
    }
}
