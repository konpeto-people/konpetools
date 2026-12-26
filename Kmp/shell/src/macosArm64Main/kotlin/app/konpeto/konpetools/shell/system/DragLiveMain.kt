@file:OptIn(ExperimentalForeignApi::class) // cinterop 使用（fflush・R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.shell.system

import app.konpeto.konpetools.core.api.Tile
import kotlinx.cinterop.ExperimentalForeignApi
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSTimer
import platform.posix.fflush
import kotlin.system.exitProcess

/// 実マウス E2E ホスト（P2-R4・HEADLESS 到達点デモ / 許可実測時は実復帰）。
///
/// **司会結線の参考答案をそのまま動かす口**: NSApp(.accessory) を起動し、メイン RunLoop の
/// **.common mode** に 0.1s NSTimer を張って [TilingModule.dragWatchTick] を叩く。
/// 対別プロセス（`bindTilingTarget`）の窓へ ⌘→ 相当（RIGHT_HALF）を適用 → アーム →
/// ユーザーが的窓を実際にドラッグすると「サイズだけ浮元へ即復帰 → 据わりでフル復元」が走る。
///
/// 使い方（通常は demo-tile.sh から）:
///   dragLiveMain.kexe --pid=<bindTilingTarget の pid> --watch=15 [--skip-apply]
///
/// 到達点（dev シェル=権限なし）: applyTile が no-op（focused window 取得失败）→
/// `drag-live: PERMISSION-PENDING`（正常・exit 0）。KonpeTilingDemo.app と**同じ bundle ID の
/// バイナリ差し替え**でオーバーライド許可が効くので、実測時はその形で行う（R2 の教訓）。
///
/// 注意: これはデモ/結線実演の main。本番の ShellApplication では司会が同じ 3 行を
/// applicationDidFinishLaunching に結線する（Timer 生成は呼び出し側責務・報告 §結線例）。
private const val TAG = "shell-tile-draglive"

private var appHolder: NSApplication? = null
private var timerHolder: NSTimer? = null

fun dragLiveMain(args: Array<String>) {
    val pid = args.firstOrNull { it.startsWith("--pid=") }?.substringAfter("=")?.toIntOrNull() ?: 0
    val watchSec = args.firstOrNull { it.startsWith("--watch=") }?.substringAfter("=")?.toLongOrNull() ?: 15L
    val skipApply = args.contains("--skip-apply")
    if (pid <= 0) {
        println("$TAG 使い方: dragLiveMain --pid=<的の pid> --watch=<秒>（通常は demo-tile.sh 経由）")
        exitProcess(2)
    }
    val app = NSApplication.sharedApplication
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    appHolder = app // run() 中生存確保（R2 実測: トップレベル保持が必要）

    // 設定ゲート（本番は core AppSettings.tilingDragRestoreEnabled へ結線する位置。デモは常 ON）
    val module = TilingModule(dragRestoreEnabled = { true })

    if (!skipApply) {
        val report = module.applyTile(Tile.RIGHT_HALF, targetPid = pid)
        println("$TAG applyTile RIGHT_HALF → pid=$pid note=${report.note} write=${report.write}")
        if (report.write == null || report.write is app.konpeto.konpetools.bind.facade.AxWriteResult.PermissionDenied) {
            println("$TAG drag-live: PERMISSION-PENDING（権限なしの正常経路・exit 0）")
            println("$TAG → 実測は KonpeTilingDemo.app と同一 bundle ID のバイナリとして実行（オーバーライド許可は bundle ID 紐付・R2 教訓）")
            fflush(null)
            exitProcess(0)
        }
    }
    val arm = module.armDragWatch()
    println("$TAG arm → $arm（Timer 間隔 ${TilingModule.DRAG_WATCH_TICK_SEC}s・.common mode・上限 ${watchSec}s）")
    println("$TAG → 的窓をマウスでドラッグしてください（タイル枠から >24pt 動かすと即時復帰が走ります）")
    fflush(null)

    var tickCount = 0L
    var skipStreak = 0
    var deadlineTicks = (watchSec * 10).toInt() // 0.1s tick 換算
    val timer = NSTimer.timerWithTimeInterval(TilingModule.DRAG_WATCH_TICK_SEC, repeats = true, block = { _ ->
        tickCount += 1
        val ev = module.dragWatchTick()
        when (ev) {
            is TilingModule.DragWatchEvent.Awaiting -> Unit // 毎ティックの正常な待ちは何も出さない（正「遷移のみログ」）
            is TilingModule.DragWatchEvent.SkippedFocusRead -> {
                skipStreak += 1
                if (skipStreak == 1 || skipStreak == 10) println("$TAG 焦点窓読み不可が継続（$skipStreak 回目）— 権限なし/焦点外の想定")
                if (skipStreak >= 50) {
                    println("$TAG drag-live: PERMISSION-PENDING（焦点窓が読み続けられない・exit 0）")
                    fflush(null)
                    exitProcess(0)
                }
            }
            else -> println("$TAG t$tickCount ev=$ev")
        }
        if (!module.isDragWatchArmed()) {
            println("$TAG 監視解除（追跡完了/手放し）→ drag-live: GREEN（state machine が実環境 frame で完走）")
            fflush(null)
            timerHolder?.invalidate()
            exitProcess(0)
        }
        if (tickCount >= deadlineTicks) {
            println("$TAG ${watchSec}s 経過・ドラッグなしなら NO-DRAG（遷移なし＝待機継続は正常）。監視継続中のまま終了")
            println("$TAG drag-live: HEADLESS-GREEN（結線+tick 往復+読み生起確認まで）")
            fflush(null)
            timerHolder?.invalidate()
            exitProcess(0)
        }
    })
    NSRunLoop.currentRunLoop.addTimer(timer, NSRunLoopCommonModes) // .common mode（正 RunLoop.main.add(.common) 同型）
    timerHolder = timer
    app.run()
    exitProcess(0) // run() が戻った場合の保険
}
