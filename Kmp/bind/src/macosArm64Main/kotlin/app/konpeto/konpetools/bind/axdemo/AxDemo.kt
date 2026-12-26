package app.konpeto.konpetools.bind.axdemo

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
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
import platform.ApplicationServices.kAXErrorAPIDisabled
import platform.ApplicationServices.kAXErrorAttributeUnsupported
import platform.ApplicationServices.kAXErrorCannotComplete
import platform.ApplicationServices.kAXErrorFailure
import platform.ApplicationServices.kAXErrorNoValue
import platform.ApplicationServices.kAXFocusedWindowAttribute
import platform.ApplicationServices.kAXPositionAttribute
import platform.ApplicationServices.kAXSizeAttribute
import platform.ApplicationServices.kAXTrustedCheckOptionPrompt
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
import platform.Foundation.NSBundle
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.ctime
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getenv
import platform.posix.getpid
import platform.posix.mkdir
import platform.posix.sleep
import platform.posix.time
import platform.posix.time_tVar

/// デモ ②（P1-B・ラウンド4）: Accessibility API（AXUIElement）で focused window の
/// position/size を読み取る。**`.app` バンドル内で `open` 起動しても動く**ことと、
/// `--prompt` で許可要求を TCC に記録することが追加目的。
///
/// ラウンド4で確定（司会調査・macOS 27.3 で AX 許可モデルが分割）:
/// - 「アクセシビリティ」ペインは**支援技術専用**。一般 AX アプリ（ウィンドウマネージャ等）は
///   要求してもあの一覧に**一切出ない**（ラウンド3まで「一覧に出ない」の真因。
///   コード・バンドルのバグではなかった）。
/// - 一般 AX アプリの許可先は **「システムとアプリ保護のオーバーライド」**。
///   `prompt=true` のダイアログも 27.3 では出ず、要求は「Recently Requested」に記録されるだけ。
/// - .app バンドル化（`bundle-axdemo.sh`）は依然として前提（kexe 単体では主体登録不可）。
///   `open KonpeAxDemo.app --args --prompt` → Override ペインで追加、の順。
///   これは **P3「K/N 産 .app で TCC 許可が取得できるか」の事前検証**を兼ねる。
///
/// open 起動は stdout が取れないため、全ログは **~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log**
/// にも書く（C の KonpeUiDemo と同じ流儀。demo-ax.sh はこのファイルを検査する）。
///
/// 読み取り手順（従来）: NSWorkspace.frontmostApplication →
/// `AXUIElementCreateApplication(pid)` → `AXUIElementCopyAttributeValue(kAXFocusedWindowAttribute)`
/// → position/size を `AXValueGetValue(kAXValueTypeCGPoint/CGSize)` で取り出す。
/// 座標系（kb-window-tiling）: **AX の position は左上原点**。
///
/// K/N の陷阱（実測で確定・kb 行き）:
/// - `kAX*Attribute`（CFSTR マクロ）は Kotlin String に畳まる → `CFStringCreateWithCString` で
///   CFStringRef に明示変換。`kAXTrustedCheckOptionPrompt`（extern const CFStringRef）は
///   CPointer のまま生える（畳み込みはマクロ限定）。
/// - `CFDictionaryRef as? NSDictionary` は「cast can never succeed」（常に null）。
///   辞書引数は `CFDictionaryCreateMutable` + `CFDictionaryAddValue(kCFBooleanTrue)` で組む。
/// - `NSWorkspace.runningApplications` は AppKit バインディングに無い →
///   `NSRunningApplication.runningApplicationsWithBundleIdentifier` を使う。
/// - 返り値の CF/AX 参照は K/N の自動 RC が管理（CFRelease は生成されず不要）。
private const val TAG = "bind-ax-demo"

/// ファイルログの置き場所（open 起動で stdout が消えるため。C の KonpeUiDemo と同流儀）。
private const val LOG_DIR_REL = "Library/Logs/KonpeAxDemo"
private const val LOG_FILE_REL = "$LOG_DIR_REL/KonpeAxDemo.log"

/// 行ログ: stdout（kexe 直実行時）+ ファイル（open 起動時の検査口）の両方へ。
/// ファイル行には ctime 形式のタイムスタンプを接頭する（run 単位の切り分け用）。
@OptIn(ExperimentalForeignApi::class)
private fun logLine(msg: String) {
    println(msg)
    fflush(null)
    val home = getenv("HOME")?.toKString() ?: return
    // ~/.config より標準的な ~/Library/Logs へ（mode 0700。既存なら EEXIST で失敗してよい・無視）。
    mkdir("$home/$LOG_DIR_REL", 0x1C0u) // 0700u（platform.posix に ACCESS_DEFAULT は無い）
    val file = fopen("$home/$LOG_FILE_REL", "a") ?: return
    try {
        memScoped { fputs("${stamp()} $msg\n".cstr, file) }
    } finally {
        fclose(file)
    }
}

/// ctime 形式のタイムスタンプ `[EEE MMM  d HH:mm:ss yyyy]`（ctime は静的バッファだが本デモは単一スレッド）。
@OptIn(ExperimentalForeignApi::class)
private fun stamp(): String = memScoped {
    val t = alloc<time_tVar>()
    t.value = time(null)
    "[" + (ctime(t.ptr.reinterpret())?.toKString()?.trim() ?: t.value.toString()) + "]"
}

/// AX 属性名の CFString（String 定数 → CFStringRef の変換は 1 回だけ作る。
/// Create 系なので返り値の所有権は Kotlin 側 → GC が解放する）。
@OptIn(ExperimentalForeignApi::class)
private val ATTR_FOCUSSED_WINDOW =
    CFStringCreateWithCString(null, kAXFocusedWindowAttribute, kCFStringEncodingUTF8)

@OptIn(ExperimentalForeignApi::class)
private val ATTR_POSITION = CFStringCreateWithCString(null, kAXPositionAttribute, kCFStringEncodingUTF8)

@OptIn(ExperimentalForeignApi::class)
private val ATTR_SIZE = CFStringCreateWithCString(null, kAXSizeAttribute, kCFStringEncodingUTF8)

/// AXError の代表値を人間可読に。
private fun axErrorName(code: Int): String = when (code) {
    0 -> "kAXErrorSuccess"
    kAXErrorFailure -> "kAXErrorFailure"
    kAXErrorCannotComplete -> "kAXErrorCannotComplete(対象アプリが無応答/タイミング)"
    kAXErrorAttributeUnsupported -> "kAXErrorAttributeUnsupported"
    kAXErrorAPIDisabled -> "kAXErrorAPIDisabled(アクセシビリティ権限なし)"
    kAXErrorNoValue -> "kAXErrorNoValue"
    else -> "AXError($code)"
}

@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
fun main(args: Array<String>) {
    // 起動文脈（.app 内か kexe か／TCC に見える bundle ID）を必ず残す — TCC 調査の生命線。
    val bundlePath = NSBundle.mainBundle.bundlePath // open 起動なら .app のパスが現れる
    val bundleId = NSBundle.mainBundle.bundleIdentifier ?: "(no bundle)"
    logLine("$TAG run args=${args.joinToString(" ")} pid=${getpid()} bundleId=$bundleId bundle=$bundlePath")

    if (args.contains("--prompt")) {
        // 要求モード。trusted=true のときだけ読み取り本編へ進む。
        val trusted = promptForAccessibility()
        if (!trusted) {
            // 挙動の選択: **即終了**（wait:<秒> を明示指定したときだけ待機）。根拠:
            // 1) TCC への「要求したアプリ」登録は AXIsProcessTrustedWithOptions を呼んだ
            //    時点で完了する — プロセス生存に依存しない。
            // 2) 生存したままだと、許可 ON 後の再 `open` が LaunchServices に「起動済み」と
            //        扱われて new args 渡し取り込み（=し直しフロー）を壊す。即終了が冪等。
            // 3) 許可 ON はユーザーがシステム設定でやる作業で、この待ち時間は無意味。
            val keepAlive = args.firstOrNull { it.startsWith("wait:") }
                ?.removePrefix("wait:")?.toIntOrNull() ?: 0
            if (keepAlive > 0) {
                logLine("$TAG ${keepAlive}s 待機する（wait 指定。終了は kill かプロセス寿命待ち）")
                repeat(keepAlive) { sleep(1u) }
            } else {
                logLine("$TAG 要求を出して終了。許可 ON 後に起動し直してください（即終了設計・理由はコード内コメント）")
            }
            return
        }
        // trusted なら本編（focused window 座標 + リーク再計測）へそのまま進む。
        logLine("$TAG trusted=true — 読み取り本編へ")
    }

    readAndLeakCheck(args)
}

/// 従来本編: frontmost / app:<bundle id> の focused window 座標 + リーク再計測。
@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
private fun readAndLeakCheck(args: Array<String>) {
    logLine("$TAG AXIsProcessTrusted=${AXIsProcessTrusted()}")

    val target = pickTarget(args)
    if (target == null) {
        logLine("$TAG 対象アプリが見つからない（frontmost も Finder も取れない）— この環境では検証不能")
        return
    }
    val (name, pid) = target
    logLine("$TAG target=\"$name\" pid=$pid")

    val result = readFocusedWindow(pid)
    if (result.frame != null) {
        logLine("$TAG focused window (AX 左上原点): ${result.frame}")
    }

    leakLoop(args.firstOrNull { it.startsWith("leaks:") }?.removePrefix("leaks:")?.toIntOrNull() ?: 1000)
}

/// アクセシビリティ許可の**要求**を出す（ラウンド2追加・ラウンド4で macOS 27.3 実態に合わせ更新）。
///
/// macOS 27.3 の実態（司会調査 / WinPin 26C62 実測レポート）:
/// - `prompt=true` でも**ダイアログは一切出ない**。代わりに要求が「Recently Requested」
///   （新設定ページの + ボタンの奥）に記録されるだけになる。
/// - 許可先は「アクセシビリティ」ペイン**ではない**（27.3 で支援技術専用に分家され、
///   一般 AX アプリは要求してもあの一覧に一切出ない）。許可先は
///   **「システムとアプリ保護のオーバーライド」（System & App Protection Override）**。
///   ＋ → Recently Requested / Add App で追加 → Ask First / At Any Time、広域は
///   Bypass System Protections（パスワード認証）。
/// → アプリ自身がログで場所を説明する必要がある（extern 参照: grant-help）。
///
/// 実装: 引数 CFDictionaryRef は Foundation 辞書から作れないので素の
/// `CFDictionaryCreateMutable` + `CFDictionaryAddValue(kCFBooleanTrue)` で組む。
/// ※ `kAXTrustedCheckOptionTargetBundleIdentifier`（ターゲット単位信頼）は
///   platform ApplicationServices klib に**未生成**（kAXTrustedCheckOptionPrompt のみ）。
///   cinterop .def 追加なしでは使えない → P2 検討（ラウンド4レポート）。
///
/// 注意（TCC）: エントリは**この .app の bundle ID + 署名 ID**に紐付く
/// （`app.konpeto.konpetools.axdemo`。本番 ID 流用禁止 — kb-signing-tcc / D-2）。
@OptIn(ExperimentalForeignApi::class)
private fun promptForAccessibility(): Boolean {
    val options = CFDictionaryCreateMutable(
        null, 0L,
        kCFTypeDictionaryKeyCallBacks.ptr,
        kCFTypeDictionaryValueCallBacks.ptr,
    )
    CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
    val trusted = AXIsProcessTrustedWithOptions(options)
    logLine("$TAG AXIsProcessTrustedWithOptions(prompt=true) trusted=$trusted")
    if (trusted) {
        logLine("$TAG すでに信頼済み。そのまま読み取り本編を実行します。")
    } else {
        logLine("$TAG 要求を記録しました（macOS 27.3 ではダイアログは出ません。これが正常）。")
        logLine("$TAG 許可先は「アクセシビリティ」ペインではなく")
        logLine("$TAG **システムとアプリ保護のオーバーライド**（System & App Protection Override）。")
        logLine("$TAG ＋ から KonpeAxDemo を追加（Recently Requested に出ていればそれを選ぶか、")
        logLine("$TAG Add App で build/bundle/KonpeAxDemo.app を指定）→ At Any Time か Bypass。")
        logLine("$TAG 詳細は `bash Kmp/bind/scripts/demo-ax.sh --grant-help`")
    }
    return trusted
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
private fun pickTarget(args: Array<String>): Pair<String, Int>? {
    fun appList(bundleId: String): List<NSRunningApplication> =
        NSRunningApplication.runningApplicationsWithBundleIdentifier(bundleId)
            .filterIsInstance<NSRunningApplication>()

    val bundleArg = args.firstOrNull { it.startsWith("app:") }?.removePrefix("app:")
    if (bundleArg != null) {
        appList(bundleArg).firstOrNull()?.let { return it.toPair() }
        logLine("$TAG app:$bundleArg が見つからない — frontmost にフォールバック")
    }
    NSWorkspace.sharedWorkspace.frontmostApplication?.let { return it.toPair() }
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
            if (!quiet) logLine("$TAG copy focusedWindow status=$st (${axErrorName(st)})")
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
            if (!quiet) logLine("$TAG copy position status=$st (${axErrorName(st)})")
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
            if (!quiet) logLine("$TAG copy size status=$st (${axErrorName(st)})")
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

/// resident size の実測（byte）。自分のプロセスを proc_pidinfo(PROC_PIDTASKINFO) で見る。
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
    logLine("$TAG leakcheck loops=$loops resident ${before}B -> ${after}B diff=${fmtKb(diffKb)}")
    logLine("$TAG leakcheck ${if (after - before < 4L * 1024 * 1024) "PASS" else "GROWTH-CHECK-REVIEW"}")
}

/// Double を小数 1 桁まで自前整形（String.format 非対応対策・PS デモと同様）。
private fun fmtKb(kb: Double): String {
    val scaled = (kb * 10.0).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}KB"
}
