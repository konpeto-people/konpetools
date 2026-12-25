package app.konpeto.konpetools.core.api

/**
 * キー値ストアの抽象（Swift 側 `UserDefaults` の穴）。macOS 実装は CFPreferences 直叩き
 * もしくはNSUserDefaults 包みをシェル/bind 側で提供する（plan P1-A「UserDefaults → CFPreferences」）。
 *
 * 読み取りは「壊れた値は null（= 未設定）」を返すこと — clamp・フォールバックは [AppSettings] 側。
 * 整数は `Long` で受け、UInt32 範囲外・負値は呼び出し側（[AppSettings]）が未設定として救う。
 */
interface KeyValueStore {
    /** 整数値。非整数・欠損なら null。 */
    fun integer(forKey: String): Long?

    /** 整数値を書き込む。 */
    fun setInteger(forKey: String, value: Long)

    /** 実数値。非実数・欠損なら null。 */
    fun double(forKey: String): Double?

    /** 実数値を書き込む。 */
    fun setDouble(forKey: String, value: Double)

    /** 真偽値。非真偽・欠損なら null。 */
    fun boolean(forKey: String): Boolean?

    /** 真偽値を書き込む。 */
    fun setBoolean(forKey: String, value: Boolean)

    /** 文字列。非文字列・欠損なら null。 */
    fun string(forKey: String): String?

    /** 文字列を書き込む。 */
    fun setString(forKey: String, value: String)

    /** キーを消して「未設定」に戻す。 */
    fun remove(forKey: String)
}
