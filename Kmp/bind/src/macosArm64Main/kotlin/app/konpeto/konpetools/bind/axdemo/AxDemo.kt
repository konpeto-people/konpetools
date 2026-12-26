package app.konpeto.konpetools.bind.axdemo

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.AppKit.NSRunningApplication
import platform.AppKit.NSWorkspace
import platform.ApplicationServices.AXIsProcessTrusted
import platform.ApplicationServices.AXIsProcessTrustedWithOptions
import platform.ApplicationServices.AXUIElementCopyAttributeValue
import platform.ApplicationServices.AXUIElementCreateApplication
import platform.ApplicationServices.AXUIElementRef
import platform.ApplicationServices.AXValueGetValue
import platform.ApplicationServices.AXValueRef
import platform.ApplicationServices.kAXTrustedCheckOptionPrompt
import platform.ApplicationServices.kAXErrorAPIDisabled
import platform.ApplicationServices.kAXErrorAttributeUnsupported
import platform.ApplicationServices.kAXErrorCannotComplete
import platform.ApplicationServices.kAXErrorFailure
import platform.ApplicationServices.kAXErrorNoValue
import platform.ApplicationServices.kAXFocusedWindowAttribute
import platform.ApplicationServices.kAXPositionAttribute
import platform.ApplicationServices.kAXSizeAttribute
import platform.ApplicationServices.kAXValueTypeCGPoint
import platform.ApplicationServices.kAXValueTypeCGSize
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGSize
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.fflush
import platform.posix.getpid

/// デモ ②（P1-B）: Accessibility API（AXUIElement）で frontmost アプリの
/// focused window の position/size を読み取る。
///
/// cinterop **不要** — AX 系は K/N 同梱の `platform.ApplicationServices` に生成済み
/// （AXUIElementCopyAttributeValue / AXValueGetValue / kAX* 定数とも実測で存在確認）。
///
/// 読み取り手順は Swift 側 TilingCenter.focusedWindow / copyPoint / copySize の対応物:
/// NSWorkspace.frontmostApplication → `AXUIElementCreateApplication(pid)` →
/// `AXUIElementCopyAttributeValue(kAXFocusedWindowAttribute)` → position/size を
/// `AXValueGetValue(kAXValueTypeCGPoint/CGSize)` で取り出す。
///
/// 座標系（kb-window-tiling の要点）: **AX の position は左上原点**の画面合成座標。
/// NSScreen の左下原点とは y が逆なので、タイル計算では必ず左上基準で扱うこと。
///
/// TCC の壁（正直ログ）: AX の読み取りは「アクセシビリティ」権限（=AXIsProcessTrusted）が
/// 要る。開発シェルの未署名 kexe は通常 trusted=false で、CopyAttributeValue は
/// kAXErrorAPIDisabled(-25211) 等を返す。**権限が無いこと自体はこのデモの失敗にしない**
/// （エラーコードと意味をログに残す）。座標が読めた場合はそれを logs に出す。
///
/// K/N の陷阱（実測で確定・kb 行き）:
/// - `kAX*Attribute` 定数は **Kotlin String に畳まれて**生える（CFSTR マクロ展開）。
///   API の引数は CFStringRef なので `CFStringCreateWithCString` で明示変換する。
/// - `NSWorkspace.runningApplications` は K/N の AppKit バインディングに**無い**。
///   アプリ検索は `NSRunningApplication.runningApplicationsWithBundleIdentifier` を使う。
/// - 返り値の CF/AX 参照は K/N の自動 RC が管理（CFRelease は生成されず不要）。
///   リーク検査は leakLoop で resident size 増分として実測する。
private const val TAG = "bind-ax-demo"

/// AX 属性名の CFString（String 定数 → CFStringRef の変換は 1 回だけ作る。
/// Create 系なので返り値の所有権は Kotlin 側 → GC が解放する）。
@OptIn(ExperimentalForeignApi::class)
private val ATTR_FOCUSSED_WINDOW =
    CFStringCreateWithCString(null, kAXFocusedWindowAttribute, kCFStringEncodingUTF8)

@OptIn(ExperimentalForeignApi::class)
private val ATTR_POSITION = CFStringCreateWithCString(null, kAXPositionAttribute, kCFStringEncodingUTF8)

@OptIn(ExperimentalForeignApi::class)
private val ATTR_SIZE = CFStringCreateWithCString(null, kAXSizeAttribute, kCFStringEncodingUTF8)

/// AXError の代表値を人間可読に（TilingCenter が握りつぶした理由をここで見えるようにする）。
private fun axErrorName(code: Int): String = when (code) {
    0 -> "kAXErrorSuccess"
    kAXErrorFailure -> "kAXErrorFailure"
    kAXErrorCannotComplete -> "kAXErrorCannotComplete(対象アプリが無応答/タイミング)"
    kAXErrorAttributeUnsupported -> "kAXErrorAttributeUnsupported"
    kAXErrorAPIDisabled -> "kAXErrorAPIDisabled(アクセシビリティ権限なし)"
    kAXErrorNoValue -> "kAXErrorNoValue"
    else -> "AXError($code)"
}

/// アクセシビリティ許可の**要求プロンプト**を出す（ラウンド 2 追加）。
///
/// 実機判明（macOS 27）: アクセシビリティ設定ペインに **「＋ボタンが無く」**、リストには
/// 「アクセスを要求したアプリ」だけが出る仕様。よって未登録アプリは、自分で
/// `AXIsProcessTrustedWithOptions({ kAXTrustedCheckOptionPrompt: true })` を呼んで
/// **TCC 一覧にエントリを生やす**必要がある（既存 KonpeTools もこの経路で許可を取っている）。
///
/// 引数の CFDictionaryRef は K/N で Foundation 辞書から作れないので、素の
/// `CFDictionaryCreateMutable` + `CFDictionaryAddValue` で組み立てる。値は `kCFBooleanTrue`
/// （CFBoolean 実体。Boolean/NSNumber では渡せない — 生成バインディングは CFTypeRef 直取り）。
///
/// 注意（TCC）: エントリは**実行主体（ターミナル等）の bundle ID + 署名**に紐付く。
/// 開発シェル直実行は責任親が不定になるので **Terminal.app から実行**すること（kb-signing-tcc）。
@OptIn(ExperimentalForeignApi::class)
private fun promptForAccessibility(): Boolean {
    val options = CFDictionaryCreateMutable(
        null, 0L,
        kCFTypeDictionaryKeyCallBacks.ptr,
        kCFTypeDictionaryValueCallBacks.ptr,
    )
    CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
    val trusted = AXIsProcessTrustedWithOptions(options)
    println("$TAG AXIsProcessTrustedWithOptions(prompt=true) trusted=$trusted")
    if (trusted) {
        println("$TAG すでに信頼済み。このまま通常モード（座標読み）へ進めます。")
    } else {
        println("$TAG アクセシビリティ許可を要求しました。システム設定にこのアプリ（の実行主体ターミナル）が")
        println("$TAG 一覧に出ます → トグル ON → ターミナル再起動 → 再実行、で通るようになります。")
        println("$TAG 詳細は `bash Kmp/bind/scripts/demo-ax.sh --grant-help`")
    }
    fflush(null)
    return trusted
}

@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
fun main(args: Array<String>) {
    // --prompt: 許可要求だけ出して終了（一覧にエントリを生やすのが目的・座標読みはしない）。
    if (args.contains("--prompt")) {
        promptForAccessibility()
        return
    }

    println("$TAG AXIsProcessTrusted=${AXIsProcessTrusted()}")

    val target = pickTarget(args)
    if (target == null) {
        println("$TAG 対象アプリが見つからない（frontmost も Finder も取れない）— この環境では検証不能")
        fflush(null)
        return
    }
    val (name, pid) = target
    println("$TAG target=\"$name\" pid=$pid")

    val result = readFocusedWindow(pid)
    if (result.frame != null) {
        println("$TAG focused window (AX 左上原点): ${result.frame}")
    }

    leakLoop(args.firstOrNull { it.startsWith("leaks:") }?.removePrefix("leaks:")?.toIntOrNull() ?: 1000)
    fflush(null)
}

/// 読み取り結果（frame が入れば座標文字列、失敗なら errorCode と意味をログ済み）。
private class AxResult(
    var errorCode: Int? = null,
    var x: Double? = null,
    var y: Double? = null,
    var w: Double? = null,
    var h: Double? = null,
) {
    val frame: String?
        get() = if (x != null && w != null) "x=$x y=$y w=$w h=$h" else null
}

/// 対象アプリ選定: `app:<bundle id>` 引数 > frontmost > Finder（bundle id 名指し）。
/// （K/N に NSWorkspace.runningApplications が無いので、名指しは bundle id 経由。）
private fun pickTarget(args: Array<String>): Pair<String, Int>? {
    fun appList(bundleId: String): List<NSRunningApplication> =
        NSRunningApplication.runningApplicationsWithBundleIdentifier(bundleId)
            .filterIsInstance<NSRunningApplication>()

    val bundleArg = args.firstOrNull { it.startsWith("app:") }?.removePrefix("app:")
    if (bundleArg != null) {
        appList(bundleArg).firstOrNull()?.let { return it.toPair() }
        println("$TAG app:$bundleArg が見つからない — frontmost にフォールバック")
    }
    NSWorkspace.sharedWorkspace.frontmostApplication?.let { return it.toPair() }
    // frontmost が取れない環境（セッション種別依存）では Finder を名指しで掴む。
    return appList("com.apple.finder").firstOrNull()?.let { ("Finder" to it.processIdentifier) }
}

private fun NSRunningApplication.toPair(): Pair<String, Int> =
    (localizedName ?: bundleIdentifier ?: "?") to processIdentifier

/// focused window の position/size を読む。失敗時は errorCode をセット（ログ済み）。
@OptIn(ExperimentalForeignApi::class)
private fun readFocusedWindow(pid: Int, quiet: Boolean = false): AxResult {
    val out = AxResult()
    val appElement = AXUIElementCreateApplication(pid) ?: run {
        out.errorCode = Int.MIN_VALUE
        return out
    }
    memScoped {
        val winRef = alloc<CFTypeRefVar>()
        val st = AXUIElementCopyAttributeValue(appElement, ATTR_FOCUSSED_WINDOW, winRef.ptr)
        if (st != 0) {
            out.errorCode = st
            if (!quiet) println("$TAG copy focusedWindow status=$st (${axErrorName(st)})")
            return out
        }
        // CFTypeRef → AXUIElementRef（pointer 変換。スキーマ保証つきの unchecked）。
        @Suppress("UNCHECKED_CAST")
        val window = winRef.value as AXUIElementRef?
        if (window == null) {
            out.errorCode = Int.MIN_VALUE + 1
            return out
        }
        // position: kAXValueTypeCGPoint の AXValue に格納されて返る（Swift copyPoint と同じ）。
        // 注意: memScoped の alloc 参照はスコープ外で使えないので Double 組に写して返す。
        val pos = readAxPoint(window, ATTR_POSITION, quiet)
        if (pos != null) {
            out.x = pos.first
            out.y = pos.second
        }
        val size = readAxSize(window, ATTR_SIZE, quiet)
        if (size != null) {
            out.w = size.first
            out.h = size.second
        }
    }
    return out
}

/// AXValue の入った属性を (x, y) で読む（TilingCenter.copyPoint 対応）。
@OptIn(ExperimentalForeignApi::class)
private fun readAxPoint(window: AXUIElementRef, attr: platform.CoreFoundation.CFStringRef?, quiet: Boolean): Pair<Double, Double>? =
    memScoped {
        val ref = alloc<CFTypeRefVar>()
        val st = AXUIElementCopyAttributeValue(window, attr, ref.ptr)
        if (st != 0) {
            if (!quiet) println("$TAG copy position status=$st (${axErrorName(st)})")
            null
        } else {
            @Suppress("UNCHECKED_CAST")
            val valueRef = ref.value as AXValueRef?
            val point = alloc<CGPoint>()
            if (valueRef != null && AXValueGetValue(valueRef, kAXValueTypeCGPoint, point.ptr)) {
                point.x to point.y
            } else {
                null
            }
        }
    }

/// AXValue の入った属性を (width, height) で読む（TilingCenter.copySize 対応）。
@OptIn(ExperimentalForeignApi::class)
private fun readAxSize(window: AXUIElementRef, attr: platform.CoreFoundation.CFStringRef?, quiet: Boolean): Pair<Double, Double>? =
    memScoped {
        val ref = alloc<CFTypeRefVar>()
        val st = AXUIElementCopyAttributeValue(window, attr, ref.ptr)
        if (st != 0) {
            if (!quiet) println("$TAG copy size status=$st (${axErrorName(st)})")
            null
        } else {
            @Suppress("UNCHECKED_CAST")
            val valueRef = ref.value as AXValueRef?
            val size = alloc<CGSize>()
            if (valueRef != null && AXValueGetValue(valueRef, kAXValueTypeCGSize, size.ptr)) {
                size.width to size.height
            } else {
                null
            }
        }
    }

/// resident size の実測（PS デモと同じ口: proc_pidinfo(PROC_PIDTASKINFO)）。
@OptIn(ExperimentalForeignApi::class)
private fun residentSize(): Long = memScoped {
    val info = alloc<proc_taskinfo>()
    val rc = proc_pidinfo(getpid(), PROC_PIDTASKINFO, 0uL, info.ptr, sizeOf<proc_taskinfo>().toInt())
    if (rc <= 0) -1L else info.pti_resident_size.toLong()
}

/// focused window 読み取りを loops 回くり返して CF/AX 参照のリークを実測する。
/// 権限無し環境では「CreateApplication まで」でも回す（通る経路のリーク検証）。
@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
private fun leakLoop(loops: Int) {
    val target = pickTarget(emptyArray()) ?: return
    val pid = target.second
    repeat(50) { readFocusedWindow(pid, quiet = true) }
    GC.collect()
    val before = residentSize()
    repeat(loops) { readFocusedWindow(pid, quiet = true) }
    GC.collect()
    val after = residentSize()
    val diffKb = (after - before) / 1024.0
    println("$TAG leakcheck loops=$loops resident ${before}B -> ${after}B diff=${fmtKb(diffKb)}")
    println("$TAG leakcheck ${if (after - before < 4L * 1024 * 1024) "PASS" else "GROWTH-CHECK-REVIEW"}")
}

/// Double を小数 1 桁まで自前整形（String.format 非対応対策・PS デモと同様）。
private fun fmtKb(kb: Double): String {
    val scaled = (kb * 10.0).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}KB"
}
