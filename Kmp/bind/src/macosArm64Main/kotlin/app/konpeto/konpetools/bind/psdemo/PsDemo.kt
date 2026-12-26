package app.konpeto.konpetools.bind.psdemo

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFNumberGetValue
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetCStringPtr
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.kCFNumberSInt64Type
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.IOKit.IOPSCopyPowerSourcesInfo
import platform.IOKit.IOPSCopyPowerSourcesList
import platform.IOKit.IOPSGetPowerSourceDescription
import platform.IOKit.IOPSGetTimeRemainingEstimate
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.fflush
import platform.posix.getpid

/// デモ ③（P1-B）: IOKit 旧電源情報 API（IOPS）でバッテリー情報を読む。
///
/// cinterop **不要** — K/N 同梱の `platform.IOKit` に IOPSCopyPowerSourcesInfo 等が
/// 生成済みだと確認できた（def を起こすより依存・リスクが減る。kb 行きの知見）。
///
/// 読み取り手順は Swift 側 BatteryCenter.readViaIOPS の対応物:
/// `IOPSCopyPowerSourcesInfo`（blob）→ `IOPSCopyPowerSourcesList`（配列）→
/// 各要素を `IOPSGetPowerSourceDescription`（辞書）→ Name / PowerSourceState /
/// CurrentCapacity / MaxCapacity / TimeRemaining。
///
/// 辞書の値読みは素の CF アクセサ（CFDictionaryGetValue → CFStringGetCStringPtr /
/// CFNumberGetValue）で実装。K/N では `CFDictionaryRef as? NSDictionary` のような
/// CPointer→ObjC クラスの toll-free bridging cast は**コンパイルは通るが常に null**
/// （"cast can never succeed"）。返り CFTypeRef は値の型がスキーマ既知なので
/// CFStringRef / CFNumberRef へ unchecked cast して読む（opaque 型名は書かなくて済む）。
///
/// 本機（Apple Silicon デスクトップ）はバッテリー非搭載なので **list が空で正常**。
/// 「バッテリー無し経路」（blob は取れる・list 空・TimeRemaining は kIOPSUnknownTime）が
/// 正しく取れることを green とする（kb-battery-menubar の落とし穴の裏側検証）。
///
/// メモリ管理（K/N の陷阱）: K/N の CoreFoundation バインディングには `CFRelease` /
/// `CFRetain` が**生成されない**（ランタイムが CFTypeRef の参照カウントを自動管理）。
/// 手動解放は不要かつ不可能なので、リーク検査は「GC.collect 前後の resident size 増分」で
/// 実測検証する（leakLoop）。
private const val TAG = "bind-ps-demo"

@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
fun main(args: Array<String>) {
    val ok = readOnce(quiet = false)
    println("$TAG iops calls ok=$ok")

    // リーク検査: 同一読み取りを 1000 回（CFTypeRef 自動解放の実測検証）。
    leakLoop(args.firstOrNull()?.toIntOrNull() ?: 1000)
    fflush(null)
}

/// 1 回読む。quiet=false なら内容をログ。API 経路が成立すれば true。
@OptIn(ExperimentalForeignApi::class)
private fun readOnce(quiet: Boolean): Boolean {
    val blob = IOPSCopyPowerSourcesInfo()
    if (blob == null) {
        println("$TAG IOPSCopyPowerSourcesInfo -> null (FAIL)")
        return false
    }
    val list = IOPSCopyPowerSourcesList(blob)
    if (list == null) {
        println("$TAG IOPSCopyPowerSourcesList -> null (FAIL)")
        return false
    }
    val count = CFArrayGetCount(list)
    val estimate = IOPSGetTimeRemainingEstimate()
    if (!quiet) {
        // 「不定」は正常値: -1 = kIOPSUnknownTime、-2 = kIOPSInfinityTime（AC 給電/バッテリー無し）。
        val estimateNote = when {
            estimate == -1.0 -> " (=kIOPSUnknownTime)"
            estimate == -2.0 -> " (=kIOPSInfinityTime: AC 給電/バッテリー無しの正常値)"
            estimate < 0.0 -> " (<0 = 不定の正常値)"
            else -> ""
        }
        println("$TAG sources=$count timeRemainingEstimate=$estimate$estimateNote")
    }
    if (count == 0L) {
        if (!quiet) {
            println("$TAG battery-absent path OK: list 空 = BatteryInstalled 相当 false（デスクトップ正常）")
        }
        return true
    }
    for (i in 0 until count) {
        val ps = CFArrayGetValueAtIndex(list, i) ?: continue
        val desc = IOPSGetPowerSourceDescription(blob, ps)
        if (desc == null) {
            if (!quiet) println("$TAG source[$i] description -> null")
            continue
        }
        if (quiet) continue
        // 辞書値は素の CF アクセサで読む（K/N では CFDictionaryRef を `as? NSDictionary`
        // できない — コンパイルは通るが「cast can never succeed」で常に null。陷阱として kb 行き）。
        memScoped {
            val name = cfDictString(desc, "Name")
            val state = cfDictString(desc, "PowerSourceState")
            val current = cfDictNumber(desc, "CurrentCapacity")
            val max = cfDictNumber(desc, "MaxCapacity")
            val remaining = cfDictNumber(desc, "TimeRemaining")
            println("$TAG source[$i] name=$name state=$state current=$current max=$max remaining=$remaining")
        }
    }
    return true
}

/// IOPS 辞書から CFString 値を読む（Name / PowerSourceState 用）。
/// CFDictionaryGetValue の返り CFTypeRef はスキーマ既知なので CFStringRef へ unchecked cast。
@OptIn(ExperimentalForeignApi::class)
private fun cfDictString(desc: platform.CoreFoundation.CFDictionaryRef?, key: String): String? = memScoped {
    val cfKey = CFStringCreateWithCString(null, key, kCFStringEncodingUTF8) ?: return@memScoped null
    val v = CFDictionaryGetValue(desc, cfKey) ?: return@memScoped null
    @Suppress("UNCHECKED_CAST")
    CFStringGetCStringPtr(v as CFStringRef?, kCFStringEncodingUTF8)?.toKString()
}

/// IOPS 辞書から CFNumber 値を読む（CurrentCapacity / MaxCapacity / TimeRemaining 用）。
@OptIn(ExperimentalForeignApi::class)
private fun cfDictNumber(desc: platform.CoreFoundation.CFDictionaryRef?, key: String): Long? = memScoped {
    val cfKey = CFStringCreateWithCString(null, key, kCFStringEncodingUTF8) ?: return@memScoped null
    val v = CFDictionaryGetValue(desc, cfKey) ?: return@memScoped null
    @Suppress("UNCHECKED_CAST")
    val num = v as platform.CoreFoundation.CFNumberRef? ?: return@memScoped null
    val out = alloc<kotlinx.cinterop.LongVar>()
    if (CFNumberGetValue(num, kCFNumberSInt64Type, out.ptr)) out.value else null
}

/// resident size の実測（byte）。自分のプロセスを proc_pidinfo(PROC_PIDTASKINFO) で見る。
@OptIn(ExperimentalForeignApi::class)
private fun residentSize(): Long = memScoped {
    val info = alloc<proc_taskinfo>()
    val rc = proc_pidinfo(
        getpid(), PROC_PIDTASKINFO, 0uL,
        info.ptr, sizeOf<proc_taskinfo>().toInt()
    )
    if (rc <= 0) -1L else info.pti_resident_size.toLong()
}

/// 同一読み取りを loops 回くり返し、GC.collect 前後の resident size 増分をログする。
/// 増分がほぼ 0 なら CFTypeRef のリーク無し（自動 RC の実証）。
@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
private fun leakLoop(loops: Int) {
    repeat(50) { readOnce(quiet = true) } // 常駐域への暖機
    GC.collect()
    val before = residentSize()
    repeat(loops) { readOnce(quiet = true) }
    GC.collect()
    val after = residentSize()
    val diffKb = (after - before) / 1024.0
    println("$TAG leakcheck loops=$loops resident ${before}B -> ${after}B diff=${fmtKb(diffKb)}")
    println("$TAG leakcheck ${if (after - before < 4L * 1024 * 1024) "PASS" else "GROWTH-CHECK-REVIEW"}")
}

/// Double を小数 1 桁まで自前整形（K/N common に String.format は無い — kb-kotlin-native §3）。
private fun fmtKb(kb: Double): String {
    val scaled = (kb * 10.0).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}KB"
}
