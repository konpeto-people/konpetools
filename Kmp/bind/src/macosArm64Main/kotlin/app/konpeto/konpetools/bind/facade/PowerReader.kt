@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFBooleanGetValue
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetCStringPtr
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFNumberSInt64Type
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.IOKit.IOPSCopyPowerSourcesInfo
import platform.IOKit.IOPSCopyPowerSourcesList
import platform.IOKit.IOPSGetPowerSourceDescription
import platform.IOKit.IOPSGetTimeRemainingEstimate
import platform.IOKit.IOObjectRelease
import platform.IOKit.IORegistryEntryCreateCFProperties
import platform.IOKit.IOServiceGetMatchingService
import platform.IOKit.IOServiceMatching
import platform.IOKit.kIOMainPortDefault

/// 製品化 facade ③（P2-R1）: バッテリー/電源の読み取り（Swift `BatteryCenter` の読み取り部対応）。
///
/// 二段構え（Swift 版の設計を踏襲・kb-battery-menubar）:
/// 1. **IOPS**（`IOPSCopyPowerSourcesInfo` 系）で internal 電源辞書を読む。
///    Apple Silicon では空を返す実報があるためこれ単独では当てにしない。
/// 2. **AppleSmartBattery / AppleSmartBatteryPack** の IORegistry プロパティを読む
///    （Apple Silicon では主経路）。補助項目（健康度/電圧/電流）は機種・macOS で
///    キー位置が動くため top-level → `BatteryData` 辞書 → Pack 側の順で探索する。
/// 残り時間は IOPS の**システム統一推定**（`IOPSGetTimeRemainingEstimate`・`pmset -g batt` と同系）
/// を優先する（registry 素の TimeRemaining は強気に出た実測あり・kb）。
///
/// 辞書値は**素の CF アクセサで読む**（`CFDictionaryGetValue` + unchecked pointer cast +
/// `CFStringGetCStringPtr`/`CFNumberGetValue`/`CFBooleanGetValue`）。
/// `as? NSDictionary` は K/N では不可（"cast can never succeed"・ラウンド2実測）。
/// `CFRelease` 系も生成されない — CF/IO 参照の解放は K/N 自動 RC に任せる
/// （`IOObjectRelease` は mach ポートなので**明示解放が必要**。ここだけ手動）。
///
/// 表示規則（テキスト化・⚡・ワット計算）は **Core の `BatteryDisplay` 純関数**の役目。
/// 本 facade は生値だけを渡す（D-11: OS 固有型を Core に流さない / D-7: bind に表示ロジックを入れない）。
///
/// 注意: 本機（Apple Silicon デスクトップ）はバッテリー非搭載で **hasBattery=false が正常値**。
/// 「バッテリーなし」も結果であり失敗ではない。

/// 電源実測の生値（[hasBattery]=false なら「出すものなし」= Core 側で非表示扱い）。
data class PowerReading(
    /** 内部バッテリーの有無（無ければ他項目は無視してよい）。 */
    val hasBattery: Boolean,
    /** バッテリー駆動中か（AC 未接続）。 */
    val isOnBattery: Boolean = false,
    /** 充電中か。 */
    val isCharging: Boolean = false,
    /** 残量 %（0...100、不明 null）。 */
    val percent: Int? = null,
    /** 残り時間（分・システム推定優先、不明/不定 null）。 */
    val remainingMinutes: Int? = null,
    /** 充電完了予測（分・常識域 1..360 のみ採用、不明 null）。 */
    val minutesToFull: Int? = null,
    /** 最大容量 %（満充電容量÷設計容量・M13。registry 派生。Apple 表示値とは数 % ずれる）。 */
    val healthPercent: Int? = null,
    /** 電圧 mV（registry のみ）。 */
    val voltageMillivolts: Int? = null,
    /** 電流 mA（符号付き。registry の 2 の補数 UInt64 を縮んで解釈・kb-battery-menubar）。 */
    val amperageMilliamps: Int? = null,
    /** 電源種別名（IOPS "Name"。内部電源なら `__PSInternalPowerSource` 等。取れなければ null）。 */
    val sourceName: String? = null,
    /** 読み取り経路の診断（"iops" / "registry" / "none"）。 */
    val via: String,
)

/// バッテリー読み取り facade。
object BindPowerReader {
    /** 1 回読む（上記の二段構え + システム残り時間優先 + registry 補助項目）。 */
    @OptIn(ExperimentalForeignApi::class)
    fun read(): PowerReading {
        val viaIops = readViaIops()
        val registryMain = registryProps("AppleSmartBattery")
        val registryPack = registryProps("AppleSmartBatteryPack")

        val base = viaIops ?: parseRegistry(registryMain)
        val reading = base ?: PowerReading(hasBattery = false, via = "none")

        // 補助項目（健康度/電圧/電流/電源名）は registry から補う（IOPS 成功時もマージ・M13）。
        val auxHealth = registryMain?.let { healthPercent(it, registryPack) }
        val volts = registryMain?.let { dictInt(it, registryPack, "Voltage") }?.takeIf { it > 0 }
        val amps = registryMain?.let { signedIntProp(it, registryPack, "Amperage") }

        // 残り時間: バッテリー駆動時はシステム統一推定を優先（registry/IOPS 素値より実機一致）。
        val systemRemaining = if (reading.isOnBattery) systemRemainingMinutes() else null

        return reading.copy(
            healthPercent = auxHealth ?: reading.healthPercent,
            voltageMillivolts = volts ?: reading.voltageMillivolts,
            amperageMilliamps = amps ?: reading.amperageMilliamps,
            remainingMinutes = systemRemaining ?: reading.remainingMinutes,
        )
    }

    /** `IOPSGetTimeRemainingEstimate` の解釈値（分）。負値（-1 不明 / -2 無制限=AC 等）は null。
     *  単位は分の仕様だが常識域（24h）超は秒とみなして換算（Swift 版同様・ponytail）。 */
    fun systemRemainingMinutes(): Int? {
        val raw = IOPSGetTimeRemainingEstimate()
        if (raw <= 0.0) return null
        val minutes = raw.toInt()
        return if (minutes <= 1440) minutes else minutes / 60
    }

    // ---- IOPS 経路 ----

    @OptIn(ExperimentalForeignApi::class)
    private fun readViaIops(): PowerReading? {
        val blob = IOPSCopyPowerSourcesInfo() ?: return null
        val list = IOPSCopyPowerSourcesList(blob) ?: return null
        val count = CFArrayGetCount(list)
        for (i in 0 until count) {
            val ps = CFArrayGetValueAtIndex(list, i) ?: continue
            val desc = IOPSGetPowerSourceDescription(blob, ps) ?: continue
            val name = cfDictString(desc, "Name")
            // internal 電源のみ採用（UPS 等は対象外・Swift 版と同条件）。
            if (name != null && name != "__PSInternalPowerSource") continue
            val state = cfDictString(desc, "PowerSourceState")
            val current = cfDictNumber(desc, "CurrentCapacity")
            val max = cfDictNumber(desc, "MaxCapacity")
            val remaining = cfDictNumber(desc, "TimeRemaining")?.takeIf { it > 0 }
            val toFull = cfDictNumber(desc, "TimeToFull")?.takeIf { it > 0 }
            val isCharging = cfDictBool(desc, "IsCharging") ?: false
            return PowerReading(
                hasBattery = true,
                isOnBattery = state == "Battery",
                isCharging = isCharging,
                percent = percentFromCapacity(current, max),
                remainingMinutes = remaining?.toInt(),
                minutesToFull = toFull?.toInt()?.takeIf { it in 1..360 },
                sourceName = name,
                via = "iops",
            )
        }
        return null // list 空 / internal 無し → registry 経路へ
    }

    // ---- registry 経路 ----

    /** クラス名で IORegistry サービスを 1 個引いてプロパティ辞書を取る（無い/失敗 null）。 */
    @OptIn(ExperimentalForeignApi::class)
    private fun registryProps(className: String): platform.CoreFoundation.CFDictionaryRef? {
        val service = IOServiceGetMatchingService(kIOMainPortDefault, IOServiceMatching(className))
        if (service == 0u) return null
        try {
            return memScoped {
                val propsRef = alloc<CFTypeRefVar>()
                // 出力引数は CFMutableDictionaryRef* — klib に Var 型が保証無いので CFTypeRefVar に
                // reinterpret（ポインタ同士の受け渡しなので実行時は素通り・値は Create の返り）。
                val kr = IORegistryEntryCreateCFProperties(
                    service, propsRef.ptr.reinterpret(), null, 0u
                )
                if (kr != 0) return@memScoped null
                @Suppress("UNCHECKED_CAST")
                propsRef.value as platform.CoreFoundation.CFDictionaryRef?
            }
        } finally {
            // IORegistry の mach オブジェクトは自動 RC でないので明示解放（CF と違う点・注意）。
            IOObjectRelease(service)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun parseRegistry(props: platform.CoreFoundation.CFDictionaryRef?): PowerReading? {
        props ?: return null
        // デスクトップ機はノードだけ存在して BatteryInstalled=false（本機実測）。
        val installed = cfDictBool(props, "BatteryInstalled") ?: true
        if (!installed) return PowerReading(hasBattery = false, via = "registry")
        val externalConnected = cfDictBool(props, "ExternalConnected") ?: false
        val charging = cfDictBool(props, "IsCharging") ?: false
        val current = cfDictNumber(props, "CurrentCapacity")
        val max = cfDictNumber(props, "MaxCapacity")
        val remaining = cfDictNumber(props, "TimeRemaining")?.takeIf { it > 0 }
        val toFull = cfDictNumber(props, "AvgTimeToFull")?.takeIf { it.toInt() in 1..360 }
        return PowerReading(
            hasBattery = true,
            isOnBattery = !externalConnected,
            isCharging = charging,
            percent = percentFromCapacity(current, max),
            remainingMinutes = remaining?.toInt(),
            minutesToFull = toFull?.toInt(),
            via = "registry",
        )
    }

    /** 最大容量 %。Nominal 系を分子に（**MaxCapacity は Apple Silicon では常時 100 の正規化値**で
     *  健康度の分子に使ってはいけない・kb-battery-menubar）。10% 未満は単位疑いで不明扱い。 */
    private fun healthPercent(
        main: platform.CoreFoundation.CFDictionaryRef,
        pack: platform.CoreFoundation.CFDictionaryRef?,
    ): Int? {
        val nominal = dictInt(main, pack, "NominalChargeCapacity")
            ?: dictInt(main, pack, "AppleRawMaxCapacity")
            ?: dictInt(main, pack, "FullChargeCapacity")
        val design = dictInt(main, pack, "DesignCapacity")
        if (nominal == null || design == null || design <= 0 || nominal <= 0) return null
        val pct = minOf(100, (nominal * 100 + design / 2) / design)
        return if (pct >= 10) pct else null
    }

    // ---- 辞書アクセス（素の CF・機種越え探索込み） ----

    /// 整数探索: main top-level → main BatteryData 辞書 → pack top-level → pack BatteryData。
    private fun dictInt(
        main: platform.CoreFoundation.CFDictionaryRef,
        pack: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): Int? {
        cfNestedInt(main, key)?.let { return it }
        cfNestedDict(main, "BatteryData")?.let { cfDictNumber(it, key)?.toInt()?.let { v -> return v } }
        if (pack != null) {
            cfNestedInt(pack, key)?.let { return it }
            cfNestedDict(pack, "BatteryData")?.let { cfDictNumber(it, key)?.toInt()?.let { v -> return v } }
        }
        return null
    }

    /// 符号付き解釈（Amperage の 2 の補数 UInt64 対策: SInt64 ビットパターンへ縮む）。
    private fun signedIntProp(
        main: platform.CoreFoundation.CFDictionaryRef,
        pack: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): Int? {
        cfNestedLong(main, key)?.let { return it.toInt() }
        cfNestedDict(main, "BatteryData")?.let { cfDictNumber(it, key)?.let { v -> return v.toInt() } }
        if (pack != null) {
            cfNestedLong(pack, key)?.let { return it.toInt() }
            cfNestedDict(pack, "BatteryData")?.let { cfDictNumber(it, key)?.let { v -> return v.toInt() } }
        }
        return null
    }

    private fun cfNestedInt(d: platform.CoreFoundation.CFDictionaryRef?, key: String): Int? =
        cfDictNumber(d, key)?.toInt()

    private fun cfNestedLong(d: platform.CoreFoundation.CFDictionaryRef?, key: String): Long? =
        cfDictNumber(d, key)

    @OptIn(ExperimentalForeignApi::class)
    private fun cfNestedDict(
        d: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): platform.CoreFoundation.CFDictionaryRef? {
        d ?: return null
        val v = cfDictValue(d, key) ?: return null
        @Suppress("UNCHECKED_CAST")
        return v as platform.CoreFoundation.CFDictionaryRef?
    }

    // ---- CF 辞書プリミティブ（demo-ps で実証済み形状・facade 版） ----

    @OptIn(ExperimentalForeignApi::class)
    private fun cfDictValue(
        d: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): platform.CoreFoundation.CFTypeRef? {
        d ?: return null
        val cfKey = CFStringCreateWithCString(null, key, kCFStringEncodingUTF8) ?: return null
        return CFDictionaryGetValue(d, cfKey)
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun cfDictString(
        d: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): String? {
        val v = cfDictValue(d, key) ?: return null
        @Suppress("UNCHECKED_CAST")
        return CFStringGetCStringPtr(v as CFStringRef?, kCFStringEncodingUTF8)?.toKString()
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun cfDictNumber(
        d: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): Long? {
        val v = cfDictValue(d, key) ?: return null
        @Suppress("UNCHECKED_CAST")
        val num = v as platform.CoreFoundation.CFNumberRef? ?: return null
        return memScoped {
            val out = alloc<kotlinx.cinterop.LongVar>()
            if (CFNumberGetValue(num, kCFNumberSInt64Type, out.ptr)) out.value else null
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun cfDictBool(
        d: platform.CoreFoundation.CFDictionaryRef?,
        key: String,
    ): Boolean? {
        val v = cfDictValue(d, key) ?: return null
        @Suppress("UNCHECKED_CAST")
        return CFBooleanGetValue(v as platform.CoreFoundation.CFBooleanRef?)
    }

    /** CurrentCapacity / MaxCapacity → %（0...100 に収める・Swift 版同じ式。
     *  Apple Silicon は MaxCapacity=100 の正規化値なので同じ式で両対応）。 */
    private fun percentFromCapacity(current: Long?, capacity: Long?): Int? {
        val c = current ?: return null
        if (capacity != null && capacity > 0) return minOf(100, maxOf(0, (c * 100 / capacity).toInt()))
        return if (c in 0..100) c.toInt() else null
    }
}
