package app.konpeto.konpetools.shell.uimods

import app.konpeto.konpetools.core.api.KeyValueStore
import platform.Foundation.NSNumber
import platform.Foundation.NSUserDefaults

/// [KeyValueStore] の macOS 実穴（P2-R1・C が shell 側で実装。
/// KeyValueStore.kt の設計どおり「実装はシェル/bind 側が提供する」の shell 側分担）。
///
/// Swift 版が使っていた `UserDefaults.standard`（= bundle ID スコープ）と
/// **同じ plist を読めるよう、suiteName を本番 bundle ID に固定**する:
/// Swift 側の standard UserDefaults のドメイン名 = bundle identifier なので、
/// `suiteName = "app.konpeto.konpetools"` → `~/Library/Preferences/app.konpeto.konpetools.plist`
/// で一致する。Swift 版からの設定引き継ぎがそのまま効く（移行の要）。
///
/// 壊れた値は null（= 未設定）を返し、clamp・フォールバックは [AppSettings] 側に委ねる
/// （契約は core 側ドキュメント準守）。整数は NSNumber 経由の 64bit で保持する
/// （`setInteger:` は 32bit なので通さない）。
class PreferencesKeyValueStore(
    private val defaults: NSUserDefaults = NSUserDefaults(suiteName = SUITE_NAME),
) : KeyValueStore {

    /// 64bit 整数。NSNumber でない値・欠損なら null。
    override fun integer(forKey: String): Long? =
        (defaults.objectForKey(forKey) as? NSNumber)?.longLongValue()

    override fun setInteger(forKey: String, value: Long) {
        // Kotlin の数値を `id` 引数へ渡すと interop がNSNumber（整数ボックス）へ自動ブリッジする
        // （NSNumber.numberWithLongLong はこの platform klib で公開されていないため使わない）。
        defaults.setObject(value, forKey = forKey)
        defaults.synchronize()
    }

    /// 実数。NSNumber でない値・欠損なら null。
    override fun double(forKey: String): Double? =
        (defaults.objectForKey(forKey) as? NSNumber)?.doubleValue()

    override fun setDouble(forKey: String, value: Double) {
        defaults.setObject(value, forKey = forKey) // 数値は NSNumber へ自動ブリッジ
        defaults.synchronize()
    }

    /// 真偽。NSNumber でない値（文字列等）・欠損は null（= 未設定）。
    /// Swift 側 UserDefaults.bool(forKey:) よりはstrict だが、
    /// 「壊れた値は未設定として救う」core 契約と同じ趣旨（デフォルト誤適用を防ぐ）。
    override fun boolean(forKey: String): Boolean? =
        (defaults.objectForKey(forKey) as? NSNumber)?.boolValue()

    override fun setBoolean(forKey: String, value: Boolean) {
        defaults.setObject(value, forKey = forKey) // Boolean は __NSCFBoolean へ自動ブリッジ
        defaults.synchronize()
    }

    /// 文字列。NSString でない値・欠損なら null。
    override fun string(forKey: String): String? = defaults.stringForKey(forKey)

    override fun setString(forKey: String, value: String) {
        defaults.setObject(value, forKey = forKey)
        defaults.synchronize()
    }

    /// キーを消して「未設定」に戻す（Swift の `defaults.set(nil)` と同義）。
    override fun remove(forKey: String) {
        defaults.removeObjectForKey(forKey)
        defaults.synchronize()
    }

    companion object {
        /// suite 名 = 本番 bundle ID（Swift 版 standard UserDefaults と同一 plist に一致）。
        const val SUITE_NAME = "app.konpeto.konpetools"
    }
}

/// テスト用メモリストア（往復自己検証で**実設定を汚さない**ため注入する。
/// core のテストにある InMemoryKeyValueStore と同じ立ち位置の uimods 版）。
class MemoryKeyValueStore : KeyValueStore {
    private val map = HashMap<String, Any>()

    override fun integer(forKey: String): Long? = map[forKey] as? Long
    override fun setInteger(forKey: String, value: Long) {
        map[forKey] = value
    }

    override fun double(forKey: String): Double? = map[forKey] as? Double
    override fun setDouble(forKey: String, value: Double) {
        map[forKey] = value
    }

    override fun boolean(forKey: String): Boolean? = map[forKey] as? Boolean
    override fun setBoolean(forKey: String, value: Boolean) {
        map[forKey] = value
    }

    override fun string(forKey: String): String? = map[forKey] as? String
    override fun setString(forKey: String, value: String) {
        map[forKey] = value
    }

    override fun remove(forKey: String) {
        map.remove(forKey)
    }
}
