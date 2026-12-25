package app.konpeto.konpetools.core.api

import kotlin.math.abs
import kotlin.math.floor

/**
 * バッテリー稼働時間メニューバー表示の**表示規則（純関数）**（Swift `BatteryDisplay` の契約写し）。
 *
 * 電源の実測値（IOKit 等から取った生値）を渡すと「出すテキスト + パーセント」を返す。
 * OS 固有の型・定数は受け取らない（D-11）。パーセントはアイコン（電池マーク内の数字）が担う。
 * 何も出すものがないなら null（= 非表示、バッテリー無し機械など）。
 *
 * 注意（K/N 移植）: 小数第 1 位のフォーマット（`27.4 W`）は `String.format` が
 * common に無いため自前実装（kb-kotlin-native に経緯記載）。
 */
object BatteryDisplay {
    /** メニューバーに出す 1 表示。 */
    data class MenuDisplay(
        /** ボタンに出すテキスト。空ならアイコンのみ（パーセントはアイコン内に表示）。 */
        val text: String,
        /** 電池マーク内に描くパーセント。不明なら null（マークだけ描く）。 */
        val percent: Int?,
        /** ⚡ を出すか。充電中フラグに加え「AC 接続中かつ満タン未満」も true（M15）。 */
        val isCharging: Boolean = false,
    )

    /**
     * メニューバー表示を作る。
     * - [hasBattery] false → null（非表示）
     * - 充電中 → テキスト=充電完了予測 `h:mm`（未推定なら空 text・⚡ 常時）
     * - バッテリー駆動 → 残り時間 `h:mm`。不明なら percent のみ。percent も不明なら `バッテリー`
     * - AC 接続・非充電 → percent をアイコンのみ（percent<100 なら ⚡）。不明なら `AC`
     */
    fun menuDisplay(
        hasBattery: Boolean,
        isOnBattery: Boolean,
        isCharging: Boolean,
        percent: Int?,
        remainingMinutes: Int?,
        minutesToFull: Int? = null,
    ): MenuDisplay? {
        if (!hasBattery) return null
        if (isCharging) {
            // 充電中はテキスト=充電完了予測のみ（`1:20`）。未推定ならテキストなし
            // （⚡ はアイコン側が常に担う — ユーザー指示 2026-12-20）。
            val text = minutesToFull?.let { duration(it) } ?: ""
            return MenuDisplay(text = text, percent = percent, isCharging = true)
        }
        if (isOnBattery) {
            // バッテリー駆動: 残り時間。不明ならアイコンのパーセントだけで戦う。
            val minutes = remainingMinutes
            if (minutes != null && minutes > 0) {
                return MenuDisplay(text = duration(minutes), percent = percent)
            }
            if (percent != null) {
                return MenuDisplay(text = "", percent = percent)
            }
            return MenuDisplay(text = "バッテリー", percent = null)
        }
        // AC 接続・非充電（満充電・充電保留・接続直後で IsCharging がまだ立っていない遷移の谷間）。
        // ⚡ は Apple のメニューバーと同じ建て方で「接続中かつ満タン未満」（M15）。
        if (percent != null) {
            return MenuDisplay(text = "", percent = percent, isCharging = percent < 100)
        }
        return MenuDisplay(text = "AC", percent = null)
    }

    /** クリックメニュー（情報表示・M13）の 1 表示。各行 null は「その行を出さない」。 */
    data class MenuInfo(
        /** 例 `最大容量 94%`。健康度不明なら null。 */
        val healthLine: String?,
        /** 例 `充電中 27.4 W`。充電中でない・実測不明・非常識値なら null。 */
        val chargePowerLine: String?,
    )

    /**
     * クリックメニューの行を作る**表示規則（純関数）**。
     * ワット = |mV|・|mA| / 1e6。常識域（0.05〜250W）外は行を出さない。
     */
    fun menuInfo(
        healthPercent: Int?,
        isCharging: Boolean,
        voltageMillivolts: Int?,
        amperageMilliamps: Int?,
    ): MenuInfo {
        val healthLine = healthPercent?.let { "最大容量 $it%" }
        var powerLine: String? = null
        val volts = voltageMillivolts
        val amps = amperageMilliamps
        if (isCharging && volts != null && amps != null) {
            val watts = abs(volts.toDouble()) * abs(amps.toDouble()) / 1_000_000.0
            // 常識域（0.05〜250W）外は単位疑いで行を出さない（実機で「出ない」ならここを疑う）
            if (watts > 0.05 && watts < 250) {
                powerLine = "充電中 ${formatOneDecimal(watts)} W"
            }
        }
        return MenuInfo(healthLine = healthLine, chargePowerLine = powerLine)
    }

    /** 分数 → `h:mm`（1 時間未満も `0:45` の形でそろえる）。 */
    fun duration(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return if (m < 10) "$h:0$m" else "$h:$m"
    }

    /**
     * `String(format: "%.1f", v)` 相当（小数 1 桁・四捨五入）。common stdlib に
     * `String.format` が無いため自前（kb-kotlin-native）。入力这里是正の有限（常識域で弾いた後）。
     */
    private fun formatOneDecimal(v: Double): String {
        val scaled = floor(v * 10.0 + 0.5).toLong()
        return "${scaled / 10}.${scaled % 10}"
    }
}
