@file:OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class) // cinterop+GC（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.shell.system

import app.konpeto.konpetools.bind.facade.AxWriteResult
import app.konpeto.konpetools.bind.facade.BindAccessibility
import app.konpeto.konpetools.core.api.Tile
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSScreen
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.posix.fflush
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.system.exitProcess
import kotlin.time.TimeSource

/// 適用 1 件の**時間分解**実測ホスト（F2 遅延切り分け・HEADLESS 到達点 / 実機で実 ms）。
///
/// 症状「⌘→/⌘← 連打後、入力をやめても変更が続く」の真因計測用。二プロセス構成（自己照射
/// trap 回避・R2 教訓）: 的は `bindTilingTarget`、本 kexe がコントローラとして
/// **applyTile と同じ AX 呼び出し系列**を 1 呼称ずつ wall-clock で測る:
/// `appHandle` → `focusedWindowHandle` → `isFullScreen` → `frame`（pos+size 2 読み）→
/// `NSScreen.screens` → `applyTile 合計` →（権限あり時のみ）**旧同期 setFrame と新検証連鎖の比較** →
/// `dragWatchTick` 1 件 → `GC.collect`（GC 仮説の切り分け）。
///
/// 使い方（通常は demo-tile.sh の 5) 節から）:
///   tileTimingMain.kexe --pid=<bindTilingTarget の pid> [--rounds=6]
///
/// 到達点: 権限なし（開発シェル）でも全項目の実測は出る（AX 失敗 IPC の速さ＝「通信自体は速い」の
/// 証拠 + 構造上の worst case: 旧同期 setFrame は 読み戻し不一致時 3×50ms sleep が
/// そのまま発火ハンドラを塞ぐ）。**実 ms（読み戻し・sleep 込み）は同一 bundle ID バイナリで
/// 実機実行**（R2/R4 と同じオーバーライド許可導線）— real-machine ではこの出力と
/// `shell-system-tile: apply … set=…ms` / 連鎖ログがそのまま時間分解ログになる。
private const val TAG = "shell-tile-timing"

private var appHolder: NSApplication? = null

/// 1 操作を wall-clock で測って `op=<name> ms=<x.x>` を印字する計測器（0.1ms 分解）。
private fun <T> timed(name: String, detail: String = "", block: () -> T): T {
    val start = TimeSource.Monotonic.markNow()
    val out = block()
    val us = start.elapsedNow().inWholeMicroseconds
    println("$TAG op=$name ms=${(us / 100) / 10.0}$detail")
    fflush(null)
    return out
}

/// 返り値も印字する計測器（CFRunLoopRunInMode の result コード照合用・F2 切り分け）。
private fun timedRun(name: String, block: () -> Int): Int {
    val start = TimeSource.Monotonic.markNow()
    val out = block()
    val us = start.elapsedNow().inWholeMicroseconds
    // CFRunLoop.h: 1=Finished 2=HandledInput 3=TimedOut 4=Cancelled 5=Stopped
    println("$TAG op=$name ms=${(us / 100) / 10.0} result=$out")
    fflush(null)
    return out
}

fun tileTimingMain(args: Array<String>) {
    val pid = args.firstOrNull { it.startsWith("--pid=") }?.substringAfter("=")?.toIntOrNull() ?: 0
    val rounds = args.firstOrNull { it.startsWith("--rounds=") }?.substringAfter("=")?.toIntOrNull() ?: 6
    if (pid <= 0) {
        println("$TAG 使い方: tileTimingMain --pid=<的の pid> [--rounds=N]（通常は demo-tile.sh 経由）")
        exitProcess(2)
    }
    val app = NSApplication.sharedApplication
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    appHolder = app // run なしでも NSScreen/AX が動く状態（R2 実測: トップレベル保持が必要）

    println("$TAG target pid=$pid rounds=$rounds（applyTile と同一系列の AX 呼称を個別実測）")
    val module = TilingModule(dragRestoreEnabled = { true }) // dragWatchTick の読み実測のため ON（司会結線と同じ動作）

    // 1) 生 AX 呼称の個別 ms（applyTile が内部で叩く順と同じ）。**権限なしでも早期 exit せず**
    //    失敗 IPC の実測を全項目出す（初回呼出に AX サーバ起動の一時コストが乗る実測が出た）。
    val app0 = timed("appHandle") { BindAccessibility.appHandle(pid) }
    if (app0 == null) println("$TAG note: appHandle=null（権限なし。失敗 IPC の実測のみ継続）")
    val win0 = app0?.let { timed("focusedWindowHandle") { it.focusedWindowHandle() } }
    if (app0 != null && win0 == null) println("$TAG note: focused window=null（権限なし? status=${BindAccessibility.lastReadStatus()}）")

    timed("isFullScreen") { win0?.isFullScreen() }
    timed("frame(pos+size)") { win0?.frame() }
    timed("NSScreen.screens") { NSScreen.screens.size }

    // 2) applyTile 総合（RIGHT/LEFT 交互）。内部で gen++/writeFrameOnce/検証連鎖予約が走る。
    var writeOk = false
    var lastWrite: AxWriteResult? = null
    repeat(rounds) { i ->
        val tile = if (i % 2 == 0) Tile.RIGHT_HALF else Tile.LEFT_HALF
        val report = timed("applyTile[$i ${tile.name}]") { module.applyTile(tile, targetPid = pid) }
        lastWrite = report.write
        if (report.write is AxWriteResult.Ok) writeOk = true
        // 検証連鎖（0.05s NSTimer・.common）を RunLoop を回して発火させる。
        // 収束していれば Converged（無音）、ズレていれば「再適用」ログが ms 付きで出る。
        // pump は CFRunLoopRunInMode（K/N で runUntilDate 解決不可・P2-V プローブ実証の口。
        // .common 登録 timer は default mode pump で発火する）。返り値=CFRunLoopRunResult
        // （1=Finished 2=Stopped 3=TimedOut 4=HandledSource・CFRunLoop.h 実測）。
        timedRun("pump0.35s(verify chain)") { CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.35, true).toInt() }
    }
    println("$TAG last write=$lastWrite writeOk=$writeOk")

    // GC 仮説の切り分け（pump の外れ値が K/N GC pause ならここで同規模が出る）。権限なしでも実施。
    @OptIn(NativeRuntimeApi::class)
    timed("GC.collect") { GC.collect() }

    if (!writeOk) {
        println("$TAG tile-timing: PERMISSION-PENDING（AX set 不可＝実 ms は同一 bundle ID バイナリで実機実行。上記は失敗 IPC の実測）")
        println("$TAG 構造 worst case: 旧同期 setFrame=読み戻し不一致毎に 50ms sleep×最大3+AX往復≈150ms+ を発火ハンドラ内で同期ブロック（F2 真因）")
        fflush(null)
        exitProcess(0)
    }

    // 3) 権限あり実機のみ: 旧同期 setFrame の 1 件実測（比較用・1 発だけ）と検証連鎖の実ログ。
    val win = win0 ?: BindAccessibility.appHandle(pid)?.focusedWindowHandle()
    val home = win?.frame()
    if (home != null && win != null) {
        val shifted = home.copy(x = home.x + 40.0)
        val apply = timed("OLD-sync setFrame(比較)") { win.setFrame(shifted) }
        println("$TAG old-sync result=${apply.result} attempts=${apply.attempts}")
        timed("restore(home)") { win.setFrame(home) }
    }

    // 4) dragWatchTick 1 件（0.1s timer 結線時の常駐 AX 負荷の切り分け）。
    module.applyTile(Tile.RIGHT_HALF, targetPid = pid)
    timed("dragWatchTick(armed/読み)") { module.dragWatchTick() }
    timedRun("pump0.35s(verify chain)") { CFRunLoopRunInMode(kCFRunLoopDefaultMode, 0.35, true).toInt() }

    println("$TAG tile-timing: MEASURED（実 ms 取得完了。実機では shell-system-tile: apply … set=…ms / 連鎖ログと合わせて時間分解になる）")
    fflush(null)
    exitProcess(0)
}
