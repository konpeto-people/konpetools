@file:OptIn(ExperimentalForeignApi::class) // cinterop 使用多数（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.bind.tilingdemo

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.useContents
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.AppKit.NSScreen
import platform.AppKit.NSWindow
import platform.AppKit.NSWindowStyleMaskClosable
import platform.AppKit.NSWindowStyleMaskMiniaturizable
import platform.AppKit.NSWindowStyleMaskResizable
import platform.AppKit.NSWindowStyleMaskTitled
import platform.Foundation.NSMakeRect
import platform.Foundation.NSNotification
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.fflush
import app.konpeto.konpetools.bind.facade.AxRect
import app.konpeto.konpetools.bind.facade.AxWriteResult
import app.konpeto.konpetools.bind.facade.BindAccessibility

/// デモ（P2-R2・タイル②）: **別プロセスの窓を AX で read→compute→write→restore** する書き込み実検証。
///
/// 安全設計（お題の制約「他アプリの実窓を勝手に動かさない」）:
/// ターゲットは必ず **自分で起動した的プロセス（[TilingTarget]）**の窓だけ。的の pid を
/// `--target-pid` で受け取り、その pid に対してのみ `focusedWindowHandle` する。
///
/// 対別プロセスにした理由（27.3 実測の陷阱・kb-kotlin-native 行き）:
/// **自分自身の pid に対する AX 書き込みは自己照射（same-process AX round-trip）になり、
/// 同期 IPC が自分の run loop を待って詰まる／メインだと応答できない。**加えて非許可時、
/// own-pid read ですら status=-25205（apiDisabled 相当）で不安定に拒否された（実測ログ）。
/// 他アプリを操作する本番 TilingCenter と同じ「対別プロセス」形状が実検証として正しいため、
/// 的アプリを分離した（AX 呼び出し側=許可が取れる .app 側に立てる構成にもそのまま流用可）。
///
/// 検証等級（HEADLESS 到達点）:
/// - 権限なし: 自窓表示 + ターゲット計算 + read/write 試行 → `PERMISSION-PENDING`（正常・exit 0）。
///   許可は「システムとアプリ保護のオーバーライド」ペインに **KonpeTilingDemo.app**
///   （bundle-tilingdemo.sh・ID app.konpeto.konpetools.tilingdemo）を追加（demo-ax の grant-help と同じ）。
/// - 権限あり: `tiling-demo: GREEN`（read→compute→write→restore + 的の Cocoa frame が動いた照合）。
///
/// ターゲット矩形 = 的窓のいる画面の visibleFrame 右半分 = core `Tile.RIGHT_HALF.unit` と同じ式
/// （bind は :core 非依存（D-7）なので 1 行展開・対応を示す。正は shell 側 TilingModule の golden 実測）。
/// 座標系: AX=左上原点。Cocoa(左下原点)→AX 反転は `primaryHeight-(origin.y+height)` の 1 箇所だけ。
private const val TAG = "bind-tile"

/// NSWindow はメインスレッドのみ。保持はトップレベル（run() 中に生存させる）。
private var windowHolder: NSWindow? = null
private var delegateHolder: Any? = null

/// 起動した的プロセスの pid（AX 対象）。0 未設定なら自窓フォールバック（開発中の手動実行用）。
private var targetPid = 0

private fun axRectText(r: AxRect?): String =
    if (r == null) "null" else "ax(${r.x}, ${r.y} ${r.width}x${r.height})"

private fun cocoaText(): String {
    val w = windowHolder ?: return "no-window"
    return w.frame.useContents { "cocoa(${origin.x}, ${origin.y} ${size.width}x${size.height})" }
}

private class Delegate : NSObject(), NSApplicationDelegateProtocol {
    override fun applicationDidFinishLaunching(notification: NSNotification) {
        println("$TAG NSApp launched (Accessory) — GUI セッション接続確立")

        // 自デモ窓（念のため 1 枚・他アプリには一切触らない）。AX 対象は targetPid の窓。
        val styleMask = (NSWindowStyleMaskTitled or NSWindowStyleMaskClosable or
            NSWindowStyleMaskMiniaturizable or NSWindowStyleMaskResizable).toULong()
        // backing=2u は NSBackingStoreBuffered（klib で enum メンバ参照が生成されない・実測値で渡す）。
        val window = NSWindow(
            contentRect = NSMakeRect(320.0, 520.0, 420.0, 260.0),
            styleMask = styleMask,
            backing = 2u,
            defer = false,
        )
        window.setTitle("KonpeTools P2-R2 tiling demo (controller)")
        window.makeKeyAndOrderFront(null)
        windowHolder = window
        println("$TAG controller window ${cocoaText()}")

        // 的の窓がでるまで少し待ってから AX シーケンス（対別プロセスなので自分の main を塞がない）。
        dispatch_after(dispatch_time(0uL, 700L * 1_000L * 1_000L), dispatch_get_main_queue()) {
            runSequence()
        }
    }
}

/// 指定 AX 枠の中心を含む画面の visibleFrame 右半分を **AX 空間**で返す。
/// 式は core `Tile.RIGHT_HALF.unit`(0.5,0,0.5,1) を visibleFrame へ写像したものと同一
/// （bind は :core 非依存なので 1 行展開・正は shell 側 TilingModule の golden 実測）。
private fun axRightHalfAt(cx: Double, cyCocoa: Double): AxRect? {
    val screens = NSScreen.screens.filterIsInstance<NSScreen>()
    if (screens.isEmpty()) return null
    val primaryHeight = screens.first().frame.useContents { size.height }
    val host = screens.firstOrNull { s ->
        s.frame.useContents {
            cx >= origin.x && cx <= origin.x + size.width &&
                cyCocoa >= origin.y && cyCocoa <= origin.y + size.height
        }
    } ?: screens.first()
    return host.visibleFrame.useContents {
        val axTopLeftY = primaryHeight - (origin.y + size.height)
        AxRect(origin.x + size.width / 2.0, axTopLeftY, size.width / 2.0, size.height)
    }
}

/// 対別プロセス AX: 的窓 read→compute→write→restore + write リーク検査
/// （自分の run loop を塞がない同期形状・Swift TilingCenter と同じ主スレッド同期）。
private fun runSequence() {
    val pid = targetPid
    val trusted = BindAccessibility.isTrusted()
    println("$TAG AX target pid=$pid AXIsProcessTrusted=$trusted")
    val handle = BindAccessibility.focusedWindowHandle(pid)
    if (handle == null) {
        val st = BindAccessibility.lastReadStatus()
        println("$TAG focusedWindow(pid=$pid)=null status=$st（権限なしの典型）")
        pending("focusedWindow なし status=$st")
        return
    }
    val before = handle.frame()
    if (before == null) {
        val st = BindAccessibility.lastReadStatus()
        println("$TAG frame read failed status=$st（権限なしの典型）")
        pending("frame read なし status=$st")
        return
    }
    // 窓中心（AX→Cocoa 変換）から右半分ターゲットを計算。
    val primaryHeight = NSScreen.screens.filterIsInstance<NSScreen>().firstOrNull()?.frame?.useContents { size.height } ?: return red("primaryHeight 0")
    val cx = before.x + before.width / 2.0
    val cyCocoa = primaryHeight - (before.y + before.height / 2.0)
    val target = axRightHalfAt(cx, cyCocoa) ?: return red("target 計算失敗（NSScreen 0 枚）")
    println("$TAG before(ax)=${axRectText(before)} target=${axRectText(target)}")

    val apply = handle.setFrame(target)
    when (val res = apply.result) {
        is AxWriteResult.PermissionDenied -> pending("write=PermissionDenied(${res.status})")
        is AxWriteResult.Error -> red("write=Error(${res.status}) ${res.reason}")
        is AxWriteResult.Ok -> {
            val landed = apply.landed
            val landedOk = landed != null && within(landed, target, 2.0)
            println("$TAG write OK attempts=${apply.attempts} landed(ax)=${axRectText(landed)}")
            val restore = handle.setFrame(before)
            val after = handle.frame()
            val restoredOk = after != null && within(after, before, 2.0)
            println("$TAG restore(ax)=${axRectText(after)} write=${restore.result}")
            // リーク検査: 対別プロセスなので write を 200 回安全に回せる（AXValue/AXValueRef 解放）。
            val leakOk = leakCheck(handle, before, loops = 200)
            if (landedOk && restoredOk && leakOk) {
                println("$TAG read→compute→write→restore 実測 OK + リーク PASS（的窓が実際に動く。Cocoa 側は的プロセスログで確認）")
                println("$TAG tiling-demo: GREEN")
                fflush(null)
                exitProcess(0)
            } else {
                red("done だが照合不成立 landedOk=$landedOk restoredOk=$restoredOk leakOk=$leakOk")
            }
        }
    }
}

/// write を loops 回くり返し、GC.collect 前後の resident 増分が 4MB 未満なら PASS。
/// 対別プロセス（的窓）なので実 window を安全に 200 回 set できる（AXValue 解放の実測）。
@OptIn(NativeRuntimeApi::class)
private fun leakCheck(handle: app.konpeto.konpetools.bind.facade.AxWindowHandle, home: AxRect, loops: Int): Boolean {
    repeat(50) { handle.setFrame(home) }
    GC.collect()
    val before = residentSize()
    repeat(loops) { handle.setFrame(home) }
    GC.collect()
    val after = residentSize()
    val diffKb = (after - before) / 1024
    val ok = after - before < 4L * 1024 * 1024
    println("$TAG write-leak loops=$loops resident $before -> $after diffKB=$diffKb leak=${if (ok) "PASS" else "REVIEW"}")
    return ok
}

@OptIn(ExperimentalForeignApi::class)
private fun residentSize(): Long = memScoped {
    val info = alloc<proc_taskinfo>()
    val rc = proc_pidinfo(platform.posix.getpid(), PROC_PIDTASKINFO, 0uL, info.ptr, sizeOf<proc_taskinfo>().toInt())
    if (rc <= 0) -1L else info.pti_resident_size.toLong()
}

private fun within(a: AxRect, b: AxRect, tol: Double): Boolean =
    kotlin.math.abs(a.x - b.x) <= tol && kotlin.math.abs(a.y - b.y) <= tol &&
        kotlin.math.abs(a.width - b.width) <= tol && kotlin.math.abs(a.height - b.height) <= tol

private fun pending(why: String) {
    println("$TAG 到達点: 窓表示 + ターゲット計算 + AX read/write 試行まで（$why）")
    println("$TAG tiling-demo: PERMISSION-PENDING（権限なしの正常経路・exit 0）")
    println("$TAG → bash Kmp/bind/scripts/bundle-tilingdemo.sh → open →")
    println("$TAG   「システムとアプリ保護のオーバーライド」に KonpeTilingDemo を追加（demo-ax grant-help と同じ）")
    fflush(null)
    exitProcess(0)
}

private fun red(why: String) {
    println("$TAG tiling-demo: RED（$why）")
    fflush(null)
    exitProcess(1)
}

fun main(args: Array<String>) {
    targetPid = args.firstOrNull { it.startsWith("--pid") }
        ?.substringAfter("=")?.toIntOrNull() ?: 0
    if (targetPid <= 0) {
        println("$TAG 使い方: bindTilingDemo --pid=<bindTilingTarget の pid>（通常は demo-tile.sh 経由）")
        exitProcess(2)
    }
    val app = NSApplication.sharedApplication
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    val delegate = Delegate()
    delegateHolder = delegate
    app.setDelegate(delegate)
    println("$TAG NSApplication 起動（Accessory・対別プロセスの窓 1 枚を AX で実測）targetPid=$targetPid")
    fflush(null)
    app.run()
    // run() が戻った場合の保険（通常は pending/red/GREEN で exitProcess 済み）。
    exitProcess(0)
}
