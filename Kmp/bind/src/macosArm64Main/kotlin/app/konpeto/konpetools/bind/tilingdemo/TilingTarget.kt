@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.tilingdemo

import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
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
import platform.posix.fflush
import platform.posix.getpid

/// 的アプリ（P2-R2・タイル②の被操作側・`bindTilingTarget.kexe`）。
///
/// NSApp(.accessory) + NSWindow 1 枚をttl秒だけ表示するだけの**AX を一切呼ばない**的。
/// 操る側（[main] の TilingWriteDemo / 将来の KonpeTools 本体）が AX でこの窓を動かし、
/// こっちは **AppKit 直接読み（権限不要・同プロセス）で frame 変化をログ**する —
/// 「窓が本当に動いた」の独立証拠（AX 読み戻しとは別の経路）。
///
/// ログ:
/// - 起動時: `bind-tile-target pid=<pid> frame=cocoa(...)` （demo-tile.sh が pid を拾う）
/// - 動く毎: `bind-tile-target MOVED frame=cocoa(...)`
private const val TAG = "bind-tile-target"

private var targetWindowHolder: NSWindow? = null
private var targetDelegateHolder: Any? = null
private var targetLastLoggedFrame = ""

private fun targetFrameText(): String {
    val w = targetWindowHolder ?: return "no-window"
    return w.frame.useContents { "cocoa(${origin.x}, ${origin.y} ${size.width}x${size.height})" }
}

private class TargetDelegate : NSObject(), NSApplicationDelegateProtocol {
    override fun applicationDidFinishLaunching(notification: NSNotification) {
        val styleMask = (NSWindowStyleMaskTitled or NSWindowStyleMaskClosable or
            NSWindowStyleMaskMiniaturizable or NSWindowStyleMaskResizable).toULong()
        val window = NSWindow(
            contentRect = NSMakeRect(320.0, 520.0, 420.0, 260.0),
            styleMask = styleMask,
            backing = 2u, // NSBackingStoreBuffered（klib で enum メンバ参照が生成されない・実測値）
            defer = false,
        )
        window.setTitle("KonpeTiling target — 整列される窓（閉じないこと）")
        window.makeKeyAndOrderFront(null)
        NSApplication.sharedApplication.activateIgnoringOtherApps(true)
        targetWindowHolder = window
        targetLastLoggedFrame = targetFrameText()
        println("$TAG pid=${getpid()} frame=$targetLastLoggedFrame")
        fflush(null)
        targetWatchAndExpire(ttlMs = ttlSeconds * 1000L)
    }
}

private var ttlSeconds = 25L

/// 300ms ごとに自窓の Cocoa frame を見て、変化があったら MOVED を印字。ttl 経過で終了。
private fun targetWatchAndExpire(ttlMs: Long) {
    var elapsedMs = 0L
    val stepMs = 300L
    fun tick() {
        val now = targetFrameText()
        if (now != targetLastLoggedFrame) {
            println("$TAG MOVED frame=$now（before=$targetLastLoggedFrame）")
            fflush(null)
            targetLastLoggedFrame = now
        }
        elapsedMs += stepMs
        if (elapsedMs >= ttlMs) {
            println("$TAG ttl ${ttlSeconds}s 経過 — 終了します（frame=$now）")
            fflush(null)
            NSApplication.sharedApplication.terminate(null)
            exitProcess(0)
            return
        }
        dispatch_after(dispatch_time(0uL, stepMs * 1_000_000L), dispatch_get_main_queue()) { tick() }
    }
    dispatch_after(dispatch_time(0uL, stepMs * 1_000_000L), dispatch_get_main_queue()) { tick() }
}

/// 的アプリのエントリ（gradle entryPoint `...tilingdemo.targetMain`・コントローラの main と別名必須）。
fun targetMain(args: Array<String>) {
    args.firstOrNull { it.startsWith("--ttl=") }?.substringAfter("=")?.toLongOrNull()?.let { ttlSeconds = it }
    val app = NSApplication.sharedApplication
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    val delegate = TargetDelegate()
    targetDelegateHolder = delegate
    app.setDelegate(delegate)
    println("$TAG NSApplication 起動（Accessory・的専用。AX は呼ばない）")
    fflush(null)
    app.run()
    exitProcess(0)
}
