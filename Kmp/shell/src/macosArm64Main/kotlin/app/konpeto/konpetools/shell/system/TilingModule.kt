@file:OptIn(ExperimentalForeignApi::class) // useContents/CValue は OptIn 必須（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.shell.system

import app.konpeto.konpetools.bind.facade.AxAppHandle
import app.konpeto.konpetools.bind.facade.AxRect
import app.konpeto.konpetools.bind.facade.AxWindowHandle
import app.konpeto.konpetools.bind.facade.AxWriteResult
import app.konpeto.konpetools.bind.facade.BindAccessibility
import app.konpeto.konpetools.bind.facade.BindHotKeys
import app.konpeto.konpetools.bind.facade.HotKeyRegisterResult
import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.core.api.TileStep
import app.konpeto.konpetools.core.api.Tiling
import app.konpeto.konpetools.core.api.UnitRect
import app.konpeto.konpetools.core.api.Utility
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.useContents
import platform.AppKit.NSScreen
import platform.Foundation.NSRunLoop
import platform.Foundation.NSRunLoopCommonModes
import platform.Foundation.NSTimer
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.getpid
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.system.exitProcess
import kotlin.time.TimeSource

/// ウィンドウタイルモジュール（P2-R2・B 領域 `shell/system`）。Swift `TilingCenter` の
/// apply 主経路（frontmost focused window を AX で整列）の対応物。
///
/// 責務分担は Swift と同じ（D-7/D-11）:
/// - `bind.BindAccessibility` … AX 読み書き（`AxWindowHandle.frame/setFrame/isFullScreen`）
/// - `core.Tiling` … 矩形表・巡回・照合の**純ロジック**（OS 非依存・移植済み）
/// - ここ … 触发（`BindHotKeys`）+ **座標系**（Cocoa NSScreen ↔ AX 反転）+ prevFrame 保持のグルー
///
/// **座標系の約束（Swift kb-window-tiling を踏承）**: AX の position/size は「左上原点・y 下向き」の
/// グローバル空間。NSScreen.frame/visibleFrame は「左下原点」。内部は AX 空間で統一し、NSScreen から
/// 受けるときだけ [axVisibleFrameOfIndex] で反転する（`flippedY` は 1 箇所だけ・反転忘れると上下反転バグ）。
/// Core の `UnitRect`（y=上起点）と同じ向きなので規格化・逆変換は反転なしで書ける。
///
/// 触发: Swift `AppDelegate.TilingShortcuts` と同じ既定キー（⌘← 左半 / ⌘→ 右半 / ⌘↑ 最大化 /
/// 4 隅 ⌘⌃←→・⌘⇧←→）。[registerShortcuts] で `BindHotKeys` に登録する（設定の userShortcut 反映は
/// 設定結線後・司会/C と絡むため既定キーのみ。設定 OFF 時 no-op）。
///
/// **ドラッグ復帰（tilingDragRestoreEnabled・P2-R4 実装）** — 正は Swift `TilingCenter` dragRestore 系
/// （「即時復帰版」ユーザー要望 2026-12-19）。方式の要点（Swift 精読で確定・R3 §G の推測メモは正に差し替え）:
/// - マウス**全局監視もボタン状態も使わない**。0.1s Timer ポーリングで**追跡窓の AX frame を読み
///   続け、静止基準からの実変位**でドラッグを検出する（クリック誤発火系譜の結論・kb-window-tiling）
/// - ドラッグ確定（静止基準から変位 >24pt）で**サイズだけ浮元（タイル前）へ即 set**（位置はドラッグ側に
///   譲る）。set を無視するアプリには再試行（≤3 回）、位置が据わったら（4 ティック静止）**位置+サイズ
///   一括のフル復元**で締める（＝自動戻しあり。R3 §G の「戻さない推奨」は正と違ったので正へ寄せた）
/// - Timer 生成は**呼び出し側（司会）**: [isDragWatchArmed] が「回す/止める」のゲート、ティック実行は
///   [dragWatchTick]（実環境）/ [tickDragWatch]（偽観測注入・テスト用）。selftest の write→restore は
///   [restoreLast] で先に提供済み。
///
/// スレッド: **メインスレッド + NSApplication(.accessory) 起動が前提**（AX/NSScreen は GUI セッション
/// 接続が必要・ラウンド2教訓。`BindHotKeys` の投递も同じ前提）。
class TilingModule(
    /** 「ドラッグ時に元のウインドウサイズに戻す」読み取り（core AppSettings へ結線する・既定 ON=Swift 既定同値）。 */
    private val dragRestoreEnabled: () -> Boolean = { true },
) : Utility {
    override val id: String = ID
    override val displayName: String = DISPLAY_NAME

    /// 直近タイルの prevFrame 保持（**1 枠だけ**・Swift と同じ割り切り）。座標は AX 空間。
    private class TileRecord(val pid: Int, val frame: AxRect, val appliedTile: Tile, val screenIndex: Int)
    private var lastTile: TileRecord? = null

    /** 適用結果（selftest・ログ用）。 */
    data class ApplyReport(
        val tile: Tile,
        val target: AxRect?,
        val landed: AxRect?,
        /** 書き込み成否（null=読み取り/計算で撤退＝no-op）。 */
        val write: AxWriteResult?,
        val attempts: Int,
        val note: String,
    )

    /** 既定タイルショートカット（Swift `AppDelegate.TilingShortcuts` と同じ既定キー・P2-R2）。 */
    data class Shortcut(val id: String, val tile: Tile, val keyCode: UInt, val modifiers: UInt, val display: String)

    /** 設定の userShortcut 反映前は既定キーを [BindHotKeys] に登録する（設定 OFF 時はハンドラ内で no-op）。 */
    fun registerShortcuts(settingsEnabled: () -> Boolean = { true }): List<HotKeyRegisterResult> =
        defaultShortcuts().map { sc ->
            BindHotKeys.register(sc.id, sc.keyCode, sc.modifiers) {
                if (settingsEnabled()) applyTile(sc.tile) // 設定 OFF 時 no-op
            }
        }

    fun defaultShortcuts(): List<Shortcut> {
        // carbon の kVK_* / modifier を shell 側から参照（keyCode/modifiers は bind と同じ空間）。
        val cmd = CARBON_CMD.toUInt()
        val cmdCtrl = (CARBON_CMD or CARBON_CTRL).toUInt()
        val cmdShift = (CARBON_CMD or CARBON_SHIFT).toUInt()
        return listOf(
            Shortcut("tile-left", Tile.LEFT_HALF, KVkLeft.toUInt(), cmd, "⌘←"),
            Shortcut("tile-right", Tile.RIGHT_HALF, KVkRight.toUInt(), cmd, "⌘→"),
            Shortcut("tile-max", Tile.MAXIMIZED, KVkUp.toUInt(), cmd, "⌘↑"),
            Shortcut("tile-top-left", Tile.TOP_LEFT, KVkLeft.toUInt(), cmdCtrl, "⌘⌃←"),
            Shortcut("tile-top-right", Tile.TOP_RIGHT, KVkRight.toUInt(), cmdCtrl, "⌘⌃→"),
            Shortcut("tile-bottom-left", Tile.BOTTOM_LEFT, KVkLeft.toUInt(), cmdShift, "⌘⇧←"),
            Shortcut("tile-bottom-right", Tile.BOTTOM_RIGHT, KVkRight.toUInt(), cmdShift, "⌘⇧→"),
        )
    }

    /**
     * 指定タイルを frontmost（または [targetPid]）アプリのフォーカスウィンドウへ適用。
     * 読み取り失敗・フルスクリーン・権限なしは静かな no-op（[ApplyReport.note] に理由）。
     * 半分タイルは画面間巡回の入口（Core `nextHalfCycleStep`・Swift apply と同じ歩目判定）。
     */
    fun applyTile(tile: Tile, targetPid: Int? = null): ApplyReport {
        val pid = targetPid ?: BindAccessibility.frontmostApplication()?.pid
            ?: return ApplyReport(tile, null, null, null, 0, "frontmost 取得失败")
        val handle = BindAccessibility.focusedWindowHandle(pid)
            ?: return ApplyReport(tile, null, null, null, 0, "focused window 取得失败（権限なし? status=${BindAccessibility.lastReadStatus()}）")
        if (handle.isFullScreen()) return ApplyReport(tile, null, null, null, 0, "フルスクリーン（別 Space）— 触らず撤退")
        val frame = handle.frame() ?: return ApplyReport(tile, null, null, null, 0, "frame 読み取り失败")

        val screens = NSScreen.screens.filterIsInstance<NSScreen>()
        if (screens.isEmpty()) return ApplyReport(tile, null, null, null, 0, "NSScreen 0 枚（GUI セッション未取得?）")
        val screenIndex = screenIndexContainingAx(frame) ?: 0
        val currentUnit = normalized(frame, axVisibleFrameOfIndex(screenIndex))

        // 半分巡回: 目的地画面・unit を决定（表の外なら今いる画面の該当半分へフォールバック）。
        var destIndex = screenIndex
        var unit = tile.unit
        var appliedTile = tile
        val anchored: TileStep? = anchoredHalfStep(screenIndex, frame, pid)
        if (tile.isHalf) {
            val step = Tiling.nextHalfCycleStep(
                screenIndex = screenIndex, rect = currentUnit,
                screenCount = screens.size,
                direction = if (tile == Tile.RIGHT_HALF) 1 else -1,
                anchored = anchored,
            )
            if (step != null) {
                destIndex = step.screenIndex
                unit = step.tile.unit
                appliedTile = step.tile
            }
        }
        val target = rectFor(unit, axVisibleFrameOfIndex(destIndex))

        // prevFrame 保持（既にタイル中の貼り直しなら浮元を守る・Swift apply と同じ趣旨・簡略版）。
        val prev = if (lastTile?.pid == pid && (Tiling.isTiled(currentUnit) || parkedAt(lastTile!!, frame))) {
            lastTile!!.frame
        } else {
            frame
        }

        // F2（連打遅れ）: 正 apply と同じ「gen++ → 一発 set（非阻塞）→ 非同期検証連鎖」。
        // gen++ は走り続けている読み戻しリトライ連鎖の一括無効化（連打時のちらつき対策・正 M18）。
        // 同期 handle.setFrame をここで呼ぶと読み戻し sleep（最大 3×50ms）が Carbon 発火ハンドラを
        // 詰まらせ、入力をやめた後も滞留イベントの適用が続く（実症状の真因）。
        setFrameGeneration += 1
        val gen = setFrameGeneration
        val writeStart = elapsedNanos()
        val writeOnce = handle.writeFrameOnce(target)
        val writeMs = (elapsedNanos() - writeStart) / 100_000 // 0.1ms 単位
        if (writeOnce is AxWriteResult.Ok) scheduleFrameVerify(gen, handle, target, attempt = 0)
        runtimeLog("apply ${tile.name} gen=$gen write=$writeOnce set=${writeMs / 10.0}ms")
        lastTile = TileRecord(pid, prev, appliedTile, destIndex)
        // ドラッグ監視アーム（Swift apply 末尾 startDragWatchIfNeeded と同じ・設定 off なら no-op。
        // write 失敗時も記録は残し arm は試みる — 正と同じ順序）。
        armDragWatch()
        return ApplyReport(
            tile = tile, target = target, landed = null, write = writeOnce,
            attempts = 1, // 読み戻し収束判定は非同期検証連鎖側（landed はそこでのみ観測）
            note = when (writeOnce) {
                is AxWriteResult.Ok -> "適用"
                is AxWriteResult.PermissionDenied -> "権限なし（27.3 では Override ペイン）"
                is AxWriteResult.Error -> "書込失敗"
            },
        )
    }

    /** 直近タイルの prevFrame へ戻す（selftest の write→restore・診断用）。
     *  ここは**同期検証版 setFrame**（一回限りの操作で、発火ハンドラ内の連打経路ではない）。
     *  正は ⌘↑ 復元経路そのものを M19 で廃止済み — メニュー等の常時結線はしないこと。 */
    fun restoreLast(targetPid: Int? = null): ApplyReport? {
        val rec = lastTile ?: return null
        val pid = targetPid ?: rec.pid
        val handle = BindAccessibility.focusedWindowHandle(pid) ?: return null
        val apply = handle.setFrame(rec.frame)
        return ApplyReport(rec.appliedTile, rec.frame, apply.landed, apply.result, apply.attempts, "復元")
    }

    /** 前回タイル記録（自己検証・診断用）。 */
    fun lastTileFrame(): AxRect? = lastTile?.frame

    // ==== 読み戻し検証連鎖（F2・正 TilingCenter.setFrame の asyncAfter 連鎖の K/N 対応） ====
    //
    // 正の構造（Sources/TilingCenter.swift 精読）: apply/set は**一発 set のみで即戻る**。
    // 収束確認は `DispatchQueue.main.asyncAfter(0.05)` の連鎖（≤3 回）が担い、連鎖は開始時の
    // `setFrameGeneration` を引き継ぐ。途中で新しい apply（gen++）が入ったら連鎖は
    // 「新しいセットで無効化 — 連鎖放棄」で自己消滅する（連打時のちらつき対策・M18）。
    // K/N では asyncAfter の block API が使えないため、**一度限りの NSTimer（.common mode）**で
    // 同じ位置（メイン RunLoop・0.05s）に検証を置く。Timer はこの内部連鎖専用で、
    // 司会の結線義務（ドラッグ監視 Timer）には含まれない。判定本体 [frameVerifyDecision] は
    // 純関数で、偽枠注入の golden（C1〜C5）で決定的に検証する。

    /** 走り続けている検証連鎖を一括無効化する番号（正 `setFrameGeneration` と同対応・apply ごとにインクリメント）。 */
    private var setFrameGeneration = 0

    /** [frameVerifyDecision] の純判定結果（AX 実行は [frameVerifyTick] の外側だけが持つ）。 */
    sealed interface FrameVerifyAction {
        /** 目標と ≤1pt で収束。連鎖終了（正はログも出さない）。 */
        data object Converged : FrameVerifyAction
        /** 途中でも新しい set（gen ズレ）が入った → 古い連鎖は**書かずに**消える（連打で最新のみ反映）。 */
        data object Abandoned : FrameVerifyAction
        /** 試行上限（正 attempt<3 gate 相当）。これ以上の再適用は諦める。 */
        data object GaveUp : FrameVerifyAction
        /** 窓が消えた等（正の `guard let now else return` 相当・静かな終止）。 */
        data object FrameUnreadable : FrameVerifyAction
        /** ズレ残存 → もう一度一発 set して次の検証へ（正の「読戻し≠→再適用」）。 */
        data class ReSet(val attempt: Int) : FrameVerifyAction
    }

    /**
     * 検証連鎖 1 ティックの**純判定**（golden 検証可能・AX なし）。
     * 判定順は正 setFrame のコールバックと同順: gen ズレ→放棄、読み取り不可→静かな終止、
     * ≤1pt→収束、attempt 尽きた→諦め、それ以外→再適用（attempt+1）。
     */
    fun frameVerifyDecision(
        chainGen: Int,
        currentGen: Int,
        landed: AxRect?,
        target: AxRect,
        attempt: Int,
    ): FrameVerifyAction = when {
        chainGen != currentGen -> FrameVerifyAction.Abandoned
        landed == null -> FrameVerifyAction.FrameUnreadable
        abs(landed.x - target.x) <= 1 && abs(landed.y - target.y) <= 1 &&
            abs(landed.width - target.width) <= 1 && abs(landed.height - target.height) <= 1 -> FrameVerifyAction.Converged
        attempt >= FRAME_MAX_ATTEMPTS -> FrameVerifyAction.GaveUp
        else -> FrameVerifyAction.ReSet(attempt + 1)
    }

    /** 検証予定をメイン RunLoop（.common mode・メニュー開閉中も飛ぶ）に 0.05s で積む。 */
    private fun scheduleFrameVerify(gen: Int, handle: AxWindowHandle, target: AxRect, attempt: Int) {
        val timer = NSTimer.timerWithTimeInterval(FRAME_RETRY_DELAY_SEC, repeats = false, block = { _ ->
            frameVerifyTick(gen, handle, target, attempt)
        })
        NSRunLoop.currentRunLoop.addTimer(timer, NSRunLoopCommonModes)
    }

    /** 検証連鎖 1 発の実行側（純判定 → AX 実行）。正の asyncAfter コールバック本体相当。 */
    private fun frameVerifyTick(gen: Int, handle: AxWindowHandle, target: AxRect, attempt: Int) {
        when (val action = frameVerifyDecision(gen, setFrameGeneration, handle.frame(), target, attempt)) {
            is FrameVerifyAction.ReSet -> {
                runtimeLog("setFrame a${attempt + 1} 読戻し不一致 — 再適用（gen=$gen）")
                handle.writeFrameOnce(target)
                scheduleFrameVerify(gen, handle, target, action.attempt)
            }
            FrameVerifyAction.Abandoned -> runtimeLog("setFrame a$attempt 新しいセットで無効化 — 連鎖放棄")
            FrameVerifyAction.GaveUp -> runtimeLog("setFrame a$attempt 試行尽きた（target=$target）— 連鎖終了")
            FrameVerifyAction.FrameUnreadable -> runtimeLog("setFrame a$attempt 読み戻し不可（窓クローズ等）— 連鎖終了")
            FrameVerifyAction.Converged -> Unit // 正常収束は静か（正「遷移のみログ」）
        }
    }

    /** 実行時ログ（正 DiagLog 相当・apply と連鎖の遷移のみ。毎ティックログはない）。 */
    private fun runtimeLog(message: String) {
        println("$RUNTIME_LOG_TAG $message")
    }

    // ==== ドラッグ監視・復帰（P2-R4・Swift TilingCenter dragRestore 系の寄せて実装） ====
    //
    // 正の方式（Sources/TilingCenter.swift 精読・2026-12-26）: マウス全局監視やボタン状態読みは
    // **存在しない**。タイル後に 0.1s Timer で「焦点窓を毎ティック再取得 → 追跡窓と同一性照合 →
    // frame の静止基準からの実変位」でドラッグを検出し、サイズだけ浮元へ即 set、据わりでフル復元。
    // 下記 [tickDragWatch] はその watchDrag() の**純粋寄り状態機械**（AX 呼び出し・設定読みを
    // すべて引数観測に剥がした形）。[dragWatchTick] が実環境の薄い外側（収集とイベント実行）で、
    // 司会の Timer からはこちらを呼ぶ。
    //
    // K/N 差分（実測・報告 §）: 正の CFEqual 同一性ゲートは `platform.CoreFoundation.CFEqual` が
    // K/N で import 不可（deprecated: Unable to import）のため、facade `sameWindowAs` の**ポインタ同一**
    // で代替し、ズレは正と同じ「枠連続 ≤4pt で乗り換え」ゲートで拾う。

    /** 監視状態の保持（Swift の同名フィールド群と同対応・AX 空間）。 */
    private var dragArmed = false
    private var watchedApp: AxAppHandle? = null            // appElement 保持相当（同一性安定のため持ち回り）
    private var watchedHandle: AxWindowHandle? = null      // watchWindow 相当（追跡窓）
    private var watchEstablished = false                   // 追跡窓確立フラグ（正の `watchWindow != nil` 相当。golden は handle なしで注入するため handle _null_ 判定の代わりに状態保持）
    private var lastWatched: Pair<Double, Double>? = null  // lastWatchedOrigin（ティック間移動検出）
    private var anchorOrigin: Pair<Double, Double>? = null // 静止基準（ドラッグ確定判定のアンカー）
    private var landingSize: Pair<Double, Double>? = null  // 実着地サイズ（目標矩形とは照合しない・M9 教訓）
    private var dragConfirmed = false
    private var identitySkipLogsLeft = IDENTITY_SKIP_LOGS
    private var dragSettleTicks = 0
    private var liveResizeTries = 0
    private var graceUntilNanos: Long? = null
    private val timeBase = TimeSource.Monotonic.markNow()  // nowNanos の単調基準（外部Clockは持たない）

    /** アーム結果（[armDragWatch] の返り値・司会ログ用）。 */
    sealed interface DragArm {
        /** 監視準備完了（司会は Timer を走らせて [dragWatchTick] を叩く）。 */
        data class Armed(val prevWidth: Double, val prevHeight: Double) : DragArm
        /** 設定 off — アームしない（走行中の Timer は [isDragWatchArmed]=false で止まる）。lastTile は保持。 */
        data object DisabledBySetting : DragArm
        data object NoTileRecord : DragArm
    }

    /** 1 ティック分の**観測**（外側が AX 読みで集める。テストは偽の枠シーケンスを注入する）。 */
    sealed interface DragObservation {
        /** 焦点窓属性が読めないティック（シートフォーカス等の一瞬・見送り）。 */
        data object FocusUnavailable : DragObservation
        /** 追跡窓と同一（または初回）。frame=null は「追跡窓が読めない（クローズ等）」＝手放し理由。 */
        data class Tracked(val frame: AxRect?, val handle: AxWindowHandle?) : DragObservation
        /** 焦点窓が追跡窓と**別**。frame はその窓の実枠（読めず null）。枠連続 ≤4pt なら乗り換え、違えば幽霊枠として見送り。 */
        data class DifferentWindow(val frame: AxRect?, val handle: AxWindowHandle?) : DragObservation
    }

    /** 1 ティックの状態機械イベント（外側は set 系イベントを見て AX 書きを実行する）。 */
    sealed interface DragWatchEvent {
        data object NotArmed : DragWatchEvent
        /** 設定 off をティック内で検出 → 監視停止（lastTile は保持・Swift stopDragWatch と同じ）。 */
        data object StoppedBySetting : DragWatchEvent
        /** 監視手放し（アプリ終了/窓クローズ/記録なし）。forget 相当で lastTile も消える。 */
        data class TargetReleased(val reason: String) : DragWatchEvent
        data object SkippedFocusRead : DragWatchEvent
        /** 幽霊枠見送り（残りログ回数）。判定には枠を入れない。 */
        data class SkippedIdentity(val remainingLogs: Int) : DragWatchEvent
        /** 基準受け直し（猶予窓内 or 初回ティック）。ここでは一切書き込まない。 */
        data class BaselineSet(val why: String) : DragWatchEvent
        data class Awaiting(val note: String = "") : DragWatchEvent
        /** サイズだけ浮元へ set（外側が実行）。据わりカウントも正と同様にこのティックで進む。 */
        data class LiveSizeSet(val tryNo: Int, val width: Double, val height: Double, val justConfirmed: Boolean, val settleTicks: Int) : DragWatchEvent
        /** 枠が浮元サイズ（±4pt）に到達 → 復帰完了・追跡解除。 */
        data object RestoreComplete : DragWatchEvent
        /** 手動リサイズ/ネイティブドラッグタイル等 → 対象外として追跡解除。 */
        data object OutOfScope : DragWatchEvent
        /** 据わり（4 ティック静止）→ 位置+サイズ一括フル復元（外側が setFrame 実行）→ 追跡解除。 */
        data class FullRestore(val target: AxRect) : DragWatchEvent
    }

    /**
     * タイル直後（[applyTile] 末尾で自動）／司会からも手動で呼べるアーム。
     * Swift `startDragWatchIfNeeded` と同じく**監視状態は毎回リセット**（再タイルで基準が変わるため）。
     * 設定 off なら「アームしない＋走行中なら止まる」だけ（lastTile は消さない — 次 apply の
     * prevFrame 守りが同じ記録を使う・Swift と同じ）。
     */
    fun armDragWatch(nowNanos: Long = elapsedNanos()): DragArm {
        clearWatchState()
        graceUntilNanos = nowNanos + GRACE_NS // 猶予窓: 自己 setFrame 収束をドラッグと誤認しない（M17 教訓）
        if (!dragRestoreEnabled()) return DragArm.DisabledBySetting
        val rec = lastTile ?: return DragArm.NoTileRecord
        dragArmed = true
        return DragArm.Armed(rec.frame.width, rec.frame.height)
    }

    /** 司会 Timer の「回す/止める」ゲート（true の間だけ [dragWatchTick] を 0.1s で叩く）。 */
    fun isDragWatchArmed(): Boolean = dragArmed

    /** 監視状態だけ止める（lastTile は保持・Swift stopDragWatch 対応。**Timer の破棄は呼び出し側**）。 */
    fun stopDragWatch() = clearWatchState()

    private fun clearWatchState() {
        dragArmed = false
        watchedApp = null
        watchedHandle = null
        watchEstablished = false
        lastWatched = null
        anchorOrigin = null
        landingSize = null
        dragConfirmed = false
        identitySkipLogsLeft = IDENTITY_SKIP_LOGS
        dragSettleTicks = 0
        liveResizeTries = 0
        graceUntilNanos = null
    }

    /** forgetTile 相当（監視状態 + タイル記録も消す）。 */
    private fun forgetTile() {
        clearWatchState()
        lastTile = null
    }

    /**
     * **純粋寄り状態機械**（Swift `watchDrag()` 本体の対応物・AX/設定呼びなし）。
     * 観測（[DragObservation]）とゲート値（設定 ON / 対象生存）を引数に取り、移行イベントだけを返す。
     * 金型テストは偽の枠シーケンス＋偽ゲートを注入して全分岐を決定的に確認する（[selftest]）。
     * 閾値（2pt/24pt/4pt/4ticks/3tries/猶予 0.3s）は正の実測なき既定値を同値で踏承（companion 定数）。
     */
    fun tickDragWatch(
        obs: DragObservation,
        settingsEnabled: Boolean,
        targetAlive: Boolean,
        nowNanos: Long = elapsedNanos(),
    ): DragWatchEvent {
        if (!settingsEnabled) {
            clearWatchState() // lastTile は保持（設定 off で記録まで消さない・Swift と同じ）
            return DragWatchEvent.StoppedBySetting
        }
        val rec = lastTile ?: return DragWatchEvent.TargetReleased("タイル記録なし")
        if (!targetAlive) {
            forgetTile()
            return DragWatchEvent.TargetReleased("アプリ終了 pid=${rec.pid}")
        }
        // --- 同一性ゲート（正の CFEqual+枠連続 の対応・K/N はポインタ同一代替） ---
        val frame: AxRect?
        when (obs) {
            is DragObservation.FocusUnavailable -> return DragWatchEvent.SkippedFocusRead
            is DragObservation.Tracked -> {
                if (obs.handle != null) watchedHandle = obs.handle
                watchEstablished = true // watchWindow = fresh 相当
                frame = obs.frame
            }
            is DragObservation.DifferentWindow -> {
                if (watchEstablished) {
                    val f = obs.frame
                    val last = lastWatched
                    if (f == null || last == null || hypot(f.x - last.first, f.y - last.second) > IDENTITY_CONTINUITY) {
                        if (identitySkipLogsLeft > 0) identitySkipLogsLeft--
                        return DragWatchEvent.SkippedIdentity(identitySkipLogsLeft)
                    }
                    // 枠が連続（真裏に重なる窓・プロキシ入れ替わりで実は同一窓）→ 追跡を乗り換えて続行
                }
                if (obs.handle != null) watchedHandle = obs.handle
                watchEstablished = true
                frame = obs.frame
            }
        }
        if (frame == null) {
            forgetTile() // 追跡窓が読めない（クローズ等）— 静かに手放す
            return DragWatchEvent.TargetReleased("追跡窓が読めない（クローズ等）")
        }
        // --- 猶予窓（自己 setFrame 収束をドラッグ誤認しない。窓内は基準受け直しのみ・M17） ---
        val grace = graceUntilNanos
        if (grace != null) {
            if (nowNanos < grace) {
                lastWatched = frame.x to frame.y
                anchorOrigin = frame.x to frame.y
                landingSize = frame.width to frame.height
                return DragWatchEvent.BaselineSet("猶予窓")
            }
            graceUntilNanos = null // 窓明け初ティック: ここから判定、基準は収束後着地
        }
        val last = lastWatched
        val landed0 = landingSize
        if (last == null || landed0 == null) {
            // 初回ティック: 実着地を基準に採用（目標矩形とは比較しない・M9 改修 3 の教訓）
            lastWatched = frame.x to frame.y
            anchorOrigin = frame.x to frame.y
            landingSize = frame.width to frame.height
            return DragWatchEvent.BaselineSet("初回ティック")
        }
        lastWatched = frame.x to frame.y
        val movedNow = hypot(frame.x - last.first, frame.y - last.second) >= MOVE_EPS
        var justConfirmed = false
        if (!dragConfirmed) {
            // 未確定の間はドリフトを全部吸収: 静止なら位置基準、サイズは毎ティック実測で受け直す
            if (!movedNow) anchorOrigin = frame.x to frame.y
            landingSize = frame.width to frame.height
            val anchor = anchorOrigin
            if (anchor == null || hypot(frame.x - anchor.first, frame.y - anchor.second) <= CONFIRM_DISPLACEMENT) {
                val d = anchor?.let { hypot(frame.x - it.first, frame.y - it.second) ?: 0.0 } ?: 0.0
                return DragWatchEvent.Awaiting("未確定（変位 ${d.toInt()}pt ≤ ${CONFIRM_DISPLACEMENT.toInt()}）")
            }
            dragConfirmed = true // 着地済み大変位もドラッグ確定（連続移動は要求しない・実機報告踏承）
            justConfirmed = true
        }
        // --- 確定後のサイズ処理（正と同じ順: 浮元確認 → 着地サイズ照合 → live set → 据わり） ---
        val prevW = rec.frame.width
        val prevH = rec.frame.height
        if (abs(frame.width - prevW) <= SIZE_EPS && abs(frame.height - prevH) <= SIZE_EPS) {
            forgetTile() // 浮元サイズへの戻し完了 — 役目終了
            return DragWatchEvent.RestoreComplete
        }
        val landedNow = landingSize ?: landed0 // 確定後は着地サイズ凍結（未確定なら直上で更新済み）
        if (abs(frame.width - landedNow.first) > SIZE_EPS || abs(frame.height - landedNow.second) > SIZE_EPS) {
            forgetTile() // 手動リサイズ・ネイティブドラッグタイル — 対象外
            return DragWatchEvent.OutOfScope
        }
        var tried = false
        if (liveResizeTries < LIVE_RESIZE_TRIES) {
            liveResizeTries += 1 // set の実行自体は外側（実環境では [dragWatchTick]）。効かなければ次ティックで据わりフォールバックへ
            tried = true
        }
        if (movedNow) {
            dragSettleTicks = 0
            return if (tried) DragWatchEvent.LiveSizeSet(liveResizeTries, prevW, prevH, justConfirmed, 0)
            else DragWatchEvent.Awaiting("移動継続")
        }
        dragSettleTicks += 1
        if (dragSettleTicks < SETTLE_TICKS) {
            return if (tried) DragWatchEvent.LiveSizeSet(liveResizeTries, prevW, prevH, justConfirmed, dragSettleTicks)
            else DragWatchEvent.Awaiting("据わり $dragSettleTicks/$SETTLE_TICKS")
        }
        val target = AxRect(frame.x, frame.y, prevW, prevH) // 現在位置に浮元サイズを一括（ドロップ後の締め）
        forgetTile()
        return DragWatchEvent.FullRestore(target)
    }

    private fun elapsedNanos(): Long = timeBase.elapsedNow().inWholeNanoseconds

    /**
     * 実環境の 1 ティック（司会 Timer から叩く口）。gate 読み（設定/生存）→ app 要素持ち回りで
     * 焦点窓再取得 → 同一性観測 → [tickDragWatch] → set 系イベントの実行（AX 書き）。
     * NSApplication 起動 + GUI セッション前提（AX 読み）。権限なしは観測が読めず
     * [DragWatchEvent.SkippedFocusRead] が続き、状態は進まない（正の「権限なしは静かな no-op」同様）。
     */
    fun dragWatchTick(nowNanos: Long = elapsedNanos()): DragWatchEvent {
        if (!dragArmed) return DragWatchEvent.NotArmed
        val rec = lastTile ?: return tickDragWatch(DragObservation.FocusUnavailable, dragRestoreEnabled(), true, nowNanos)
        val settings = dragRestoreEnabled()
        val alive = BindAccessibility.isApplicationRunning(rec.pid)
        if (!settings || !alive) {
            return tickDragWatch(DragObservation.FocusUnavailable, settings, alive, nowNanos)
        }
        val app = watchedApp ?: BindAccessibility.appHandle(rec.pid)?.also { watchedApp = it }
            ?: return tickDragWatch(DragObservation.FocusUnavailable, true, true, nowNanos)
        val fresh = app.focusedWindowHandle()
            ?: return tickDragWatch(DragObservation.FocusUnavailable, true, true, nowNanos)
        val freshFrame = fresh.frame()
        val watched = watchedHandle
        val obs: DragObservation =
            if (watched == null || watched.sameWindowAs(fresh)) DragObservation.Tracked(freshFrame, fresh)
            else DragObservation.DifferentWindow(freshFrame, fresh)
        val ev = tickDragWatch(obs, settings, alive, nowNanos)
        when (ev) {
            // 書き込み先は「そのティックの窓」に寄ったハンドル（乗り換え後/forget 後も有効な参照で打つ）
            is DragWatchEvent.LiveSizeSet -> (freshHandleOf(obs) ?: watchedHandle)?.setSize(ev.width, ev.height)
            is DragWatchEvent.FullRestore -> {
                // 正は検証リトライ付き setFrame（=gen ゲート付き非同期連鎖）。K/N も同じ形:
                // 一発 set + 検証連鎖（同期 sleep 版を使うと 0.1s tick の .common 枠を塞ぐ・F2）。
                val h = freshHandleOf(obs) ?: watchedHandle
                if (h != null && h.writeFrameOnce(ev.target) is AxWriteResult.Ok) {
                    scheduleFrameVerify(setFrameGeneration, h, ev.target, attempt = 0)
                }
            }
            else -> Unit
        }
        return ev
    }

    private fun freshHandleOf(obs: DragObservation): AxWindowHandle? = when (obs) {
        is DragObservation.Tracked -> obs.handle
        is DragObservation.DifferentWindow -> obs.handle
        is DragObservation.FocusUnavailable -> null
    }

    // ---- 座標系（Swift TilingCenter の対応・Cocoa↔AX 反転は axVisibleFrameOfIndex の 1 箇所だけ） ----

    /** primary（メニューバー側）画面の高さ = Cocoa↔AX 反転の基準。 */
    private fun primaryHeight(): Double =
        screens().firstOrNull()?.frame?.useContents { size.height } ?: 0.0

    /** Cocoa 枠（左下原点）⇔ AX 枠（左上原点）の y 反転。**この 1 箇所**で反転式を書く。 */
    private fun flippedY(minX: Double, maxY: Double, width: Double, height: Double): AxRect =
        AxRect(minX, primaryHeight() - maxY, width, height)

    private fun screens(): List<NSScreen> = NSScreen.screens.filterIsInstance<NSScreen>()

    /** 画面 [index] の使用領域（メニューバー/Dock 補正済 NSScreen.visibleFrame）→ AX 空間。 */
    fun axVisibleFrameOfIndex(index: Int): AxRect {
        val s = screens().getOrElse(index) { screens().firstOrNull() }
            ?: return AxRect(0.0, 0.0, 1.0, 1.0)
        val vf = s.visibleFrame.useContents { RectRect(origin.x, origin.y + size.height, size.width, size.height) }
        return flippedY(vf.x, vf.maxYHint, vf.width, vf.height) // flippedY の maxY には cocoa 枠の上端(y+height) を渡す
    }

    private data class RectRect(val x: Double, val maxYHint: Double, val width: Double, val height: Double)

    /** ウィンドウ中心を含む画面 index（Cocoa 空間で判定）。どれも含まなければ 0（main）。 */
    private fun screenIndexContainingAx(frame: AxRect): Int? {
        val h = primaryHeight()
        val centerCocoaX = frame.x + frame.width / 2.0
        val centerCocoaY = h - (frame.y + frame.height / 2.0) // AX 中心 → Cocoa y
        val list = screens()
        return list.indexOfFirst { s ->
            s.frame.useContents {
                centerCocoaX >= origin.x && centerCocoaX <= origin.x + size.width &&
                    centerCocoaY >= origin.y && centerCocoaY <= origin.y + size.height
            }
        }.takeIf { it >= 0 }
    }

    /** AX 枠 → 使用領域内の規格化枠（AX も UnitRect も上起点 → 反転なし）。 */
    fun normalized(frame: AxRect, visible: AxRect): UnitRect = UnitRect(
        x = (frame.x - visible.x) / visible.width,
        y = (frame.y - visible.y) / visible.height,
        w = frame.width / visible.width,
        h = frame.height / visible.height,
    )

    /** 規格化枠 → AX 空間のターゲット矩形（そのまま AX に set できる）。 */
    fun rectFor(unit: UnitRect, visible: AxRect): AxRect = AxRect(
        x = visible.x + unit.x * visible.width,
        y = visible.y + unit.y * visible.height,
        width = unit.w * visible.width,
        height = unit.h * visible.height,
    )

    /** 記録の適用 origin に留まっているか（≤8pt・Swift parkedAt 対応・サイズは照合しない）。 */
    private fun parkedAt(record: TileRecord, frame: AxRect): Boolean =
        kotlin.math.abs(frame.x - rectFor(record.appliedTile.unit, axVisibleFrameOfIndex(record.screenIndex)).x) <= 8 &&
            kotlin.math.abs(frame.y - rectFor(record.appliedTile.unit, axVisibleFrameOfIndex(record.screenIndex)).y) <= 8

    /** 直前に同画面で適用した半分タイルの位置に留まっていればその歩目（M18 対応・簡略）。 */
    private fun anchoredHalfStep(index: Int, frame: AxRect, pid: Int): TileStep? {
        val rec = lastTile ?: return null
        if (rec.pid != pid || rec.screenIndex != index || !rec.appliedTile.isHalf) return null
        return if (parkedAt(rec, frame)) TileStep(index, rec.appliedTile) else null
    }

    companion object {
        const val ID = "window-tiling"
        const val DISPLAY_NAME = "ウィンドウタイル"

        // ---- ドラッグ監視の閾値（正 Sources/TilingCenter.swift の実測なき既定値を同値で踏承・
        //      AGENTS「散在リテラルにせず既定値に集める」によりここで命名定数化） ----
        /** 猶予窓 0.3s（自己 setFrame 収束をドラッグ誤認しない・M17）。ナノ秒。 */
        const val GRACE_NS = 300_000_000L
        /** 移動と見なす最小変位 2pt（これ未満は静止扱い）。 */
        const val MOVE_EPS = 2.0
        /** ドラッグ確定の静止基準からの累計変位 >24pt。 */
        const val CONFIRM_DISPLACEMENT = 24.0
        /** サイズ照合の許容 4pt（浮元サイズ確認・着地サイズ照合）。 */
        const val SIZE_EPS = 4.0
        /** 焦点窓入れ替わり時に「実は同一窓」と乗り換える枠連続 4pt。 */
        const val IDENTITY_CONTINUITY = 4.0
        /** 据わり（ドロップ）判定の連続静止ティック数（0.1s×4≈0.4s）。 */
        const val SETTLE_TICKS = 4
        /** ドラッグ中の live サイズ set 再試行上限（超過は据わりフォールバックに任せる）。 */
        const val LIVE_RESIZE_TRIES = 3
        /** 「焦点窓が別」見送りログの残り回数（毎ティック流し防止）。 */
        const val IDENTITY_SKIP_LOGS = 3
        /** 司会 Timer の推奨間隔 0.1s（正「ドラッグ中の即時復帰を見るので 0.1s」）。 */
        const val DRAG_WATCH_TICK_SEC = 0.1

        // ---- 読み戻し検証連鎖の閾値（F2・正 setFrame の asyncAfter(0.05)/attempt<3 と同値） ----
        /** 検証予定の間隔 0.05s（正 `asyncAfter(deadline: .now() + 0.05)`）。秒。 */
        const val FRAME_RETRY_DELAY_SEC = 0.05
        /** 再適用上限 3 回（正 `guard attempt < 3 else { return }`）。 */
        const val FRAME_MAX_ATTEMPTS = 3
        /** 実行時ログの接頭語（selftest と同一 prefix で grep できるように）。 */
        const val RUNTIME_LOG_TAG = "shell-system-tile:"

        // carbon の定数（keyCode/modifiers 空間）。shell から platform.carbon は透過せず bind 経由で
        // 同じ数値を使うため、実値をここで固定（kVK_LeftArrow=123/Right=124/Up=126/Down=125、
        // cmdKey=256/shiftKey=512/optionKey=2048/controlKey=4096 — Carbon Events.h 実測値）。
        private const val KVkLeft = 123
        private const val KVkRight = 124
        private const val KVkUp = 126
        private const val CARBON_CMD = 256
        private const val CARBON_CTRL = 4096
        private const val CARBON_SHIFT = 512

        /**
         * 結線前自己検証。Swift と同じ入力で「同じ目標 frame」が出るか golden（実画面値で計算）+
         * 巡回一致 + own-pid AX read 疎通 + リーク検査。
         *
         * **書き込み実測はここでは行わない**: 自プロセスへの AX write（自己照射）は 27.3 実測で
         * trap するため（P1-REPORT P2-R2 §D）、read→compute→write→restore の実往復は
         * `bindTilingDemo`（対別プロセス・的=bindTilingTarget）が担う。そちらの到達点も
         * 「計算一致 golden」も本 selftest で緑を確認してから本番結線する。
         * 返り値: 0=GREEN / 1=RED。
         */
        @OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
        fun selftest(): Int {
            println("shell-system-tile: module id=$ID displayName=$DISPLAY_NAME")
            val mod = TilingModule()
            // golden: ⌘→（RIGHT_HALF）で「現在 frame の画面右半分」が Swift 計算と一致するか。
            // 画面実測値から計算（unit 0.5,0,0.5,1 → target は画面右半）。
            val vis0 = mod.axVisibleFrameOfIndex(0)
            println("shell-system-tile: screen0 axVisible=${vis0}")
            val targetRight = mod.rectFor(Tile.RIGHT_HALF.unit, vis0)
            val expectX = vis0.x + vis0.width / 2.0
            val goldenRightHalf = kotlin.math.abs(targetRight.x - expectX) <= 1.0 &&
                kotlin.math.abs(targetRight.width - vis0.width / 2.0) <= 1.0 &&
                kotlin.math.abs(targetRight.y - vis0.y) <= 1.0 &&
                kotlin.math.abs(targetRight.height - vis0.height) <= 1.0
            println("shell-system-tile: golden RIGHT_HALF target=$targetRight expectX=$expectX -> ${if (goldenRightHalf) "OK" else "NG"}")
            // 巡回一致 golden（1 画面）: 左半の窓で ⌘→（+1）は同一画面右半。
            val cycle = Tiling.nextHalfCycleStep(0, mod.normalized(mod.rectFor(Tile.LEFT_HALF.unit, vis0), vis0), 1, 1)
            val cycleOk = cycle?.tile == Tile.RIGHT_HALF && cycle.screenIndex == 0
            println("shell-system-tile: golden cycle(left,+1)=${cycle?.tile}#${cycle?.screenIndex} -> ${if (cycleOk) "OK" else "NG"}")

            // own-pid の AX read 実測（参考情報・**write はしない**）。
            // 27.3 実測: 自プロセスへの AX write（自己照射）は AXUIElementSetAttributeValue 内で
            // クラッシュ/不安定（bind-tile 実測・P1-REPORT P2-R2 §D）。書き込み実測は
            // bindTilingDemo が**対別プロセス**（bindTilingTarget の窓）で行う。
            val ownPid = platform.posix.getpid()
            val handle = BindAccessibility.focusedWindowHandle(ownPid)
            val ownRead = handle?.frame()
            println("shell-system-tile: own-pid read=${if (ownRead != null) "OK $ownRead" else "null status=${BindAccessibility.lastReadStatus()}（権限なし/自窓なし・想定内）"}")
            println("shell-system-tile: own-pid write は行わない（自己照射は 27.3 で trap 実測・実測は bindTilingDemo 対別プロセス側）")
            val writeOk = true // 計算一致と read 経路が生きていることまでが selftest の責任範囲

            // リーク検査: handle.frame()/setFrame 相当の AXValue 生成を 200 回（AXValue/AXValueRef 解放）。
            val before200: Long
            repeat(50) { BindAccessibility.focusedWindowHandle(ownPid)?.frame() }
            GC.collect(); before200 = residentSize()
            repeat(200) { BindAccessibility.focusedWindowHandle(ownPid)?.frame() }
            GC.collect()
            val after200 = residentSize()
            val leakOk = after200 - before200 < 4L * 1024 * 1024
            println("shell-system-tile: leak loops=200 resident $before200 -> $after200 diffKB=${(after200 - before200) / 1024} leak=${if (leakOk) "PASS" else "REVIEW"}")

            val dragGolden = dragWatchGolden()
            val chainGolden = chainVerifyGolden()
            val ok = goldenRightHalf && cycleOk && leakOk && writeOk && dragGolden && chainGolden
            println("shell-system-tile: ${if (ok) "tiling-module: GREEN" else "tiling-module: RED"}" +
                "（golden+巡回一致+リーク+ドラッグ遷移+検証連鎖。write→restore 実測は bindTilingDemo 対別プロセス側）")
            return if (ok) 0 else 1
        }

        /**
         * ドラッグ監視 state machine golden（P2-R4・**偽観測注入の決定的検査**・headless で動く）。
         * 正 watchDrag() の遷移表を、枠シーケンス＋ゲート値の注入で全分岐確認する
         * （AX も設定も NSScreen も呼ばない — [tickDragWatch] が純粋寄りだから可能）。
         */
        private fun dragWatchGolden(): Boolean {
            var ok = true
            fun check(name: String, cond: Boolean, detail: String = "") {
                println("shell-system-tile: drag-$name -> ${if (cond) "OK" else "NG"}${if (detail.isEmpty()) "" else "（$detail）"}")
                if (!cond) ok = false
            }
            val tileFrame = AxRect(960.0, 30.0, 960.0, 1020.0) // タイル着地枠（右半の例・AX 空間）
            val prevFrame = AxRect(100.0, 100.0, 900.0, 700.0) // 浮元（タイル前）
            val t0 = 1_000_000_000L
            fun t(ms: Long) = t0 + ms * 1_000_000L // 100ms ティックの擬似時計
            fun seeded(on: Boolean): TilingModule {
                val m = TilingModule(dragRestoreEnabled = { on })
                m.lastTile = TileRecord(4242, prevFrame, Tile.RIGHT_HALF, 0) // companion なので private に直接触れてよい
                return m
            }

            // W1 設定 off: アームしない／走行中でもティック内で停止（lastTile は保持）
            val m1 = seeded(false)
            check("W1a 設定off アームしない", m1.armDragWatch(t(0)) is DragArm.DisabledBySetting && !m1.isDragWatchArmed())
            val e1 = m1.tickDragWatch(DragObservation.Tracked(tileFrame, null), settingsEnabled = false, targetAlive = true, nowNanos = t(100))
            check("W1b 設定off ティック内停止・lastTile 保持", e1 is DragWatchEvent.StoppedBySetting && m1.lastTileFrame() != null)

            // W2-W5 本経路（猶予窓→初回→クリック揺れ不発→確定→live set×3→据わり FullRestore）
            val m2 = seeded(true)
            check("W2a アーム", m2.armDragWatch(t(0)) is DragArm.Armed && m2.isDragWatchArmed())
            val e2 = m2.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(100))
            check("W2b 猶予窓は基準受けのみ（書き込みなし）", e2 is DragWatchEvent.BaselineSet && e2.why == "猶予窓", "$e2")
            val e3a = m2.tickDragWatch(DragObservation.FocusUnavailable, true, true, t(400))
            val e3b = m2.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(500))
            check("W3a 焦点窓読めず見送り", e3a is DragWatchEvent.SkippedFocusRead)
            check("W3b 猶予窓明けのティックは判定へ進む（窓内で基準済みのため初回ではない・正と同じ）",
                e3b is DragWatchEvent.Awaiting, "$e3b")
            val m2b = seeded(true) // 初回ティックの基準受け（猶予窓をサンプルせずに明ける経路）は別モジュールで検証
            m2b.armDragWatch(t(0))
            m2b.tickDragWatch(DragObservation.FocusUnavailable, true, true, t(400))
            val e3c = m2b.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(500))
            check("W3c 初回ティックは実着地基準", e3c is DragWatchEvent.BaselineSet && e3c.why == "初回ティック", "$e3c")
            val e4a = m2.tickDragWatch(DragObservation.Tracked(AxRect(965.0, 34.0, 960.0, 1020.0), null), true, true, t(600))
            val e4b = m2.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(700))
            check("W4 クリック揺れ（≤10pt）不発・サイズ無触", e4a is DragWatchEvent.Awaiting && e4b is DragWatchEvent.Awaiting)
            val dragged = AxRect(1200.0, 300.0, 960.0, 1020.0)
            val e5a = m2.tickDragWatch(DragObservation.Tracked(dragged, null), true, true, t(800))
            check("W5a 変位>24pt で確定しサイズ即 set（位置は触らない）",
                e5a is DragWatchEvent.LiveSizeSet && e5a.justConfirmed && e5a.tryNo == 1 && e5a.width == 900.0 && e5a.height == 700.0, "$e5a")
            val e5b = m2.tickDragWatch(DragObservation.Tracked(dragged, null), true, true, t(900))
            val e5c = m2.tickDragWatch(DragObservation.Tracked(dragged, null), true, true, t(1000))
            check("W5b 効かなければ再試行（2〜3 回目・据わりカウントも同時進行）",
                e5b is DragWatchEvent.LiveSizeSet && e5b.tryNo == 2 && e5b.settleTicks == 1 &&
                    e5c is DragWatchEvent.LiveSizeSet && e5c.tryNo == 3 && e5c.settleTicks == 2, "$e5b / $e5c")
            val e5d = m2.tickDragWatch(DragObservation.Tracked(dragged, null), true, true, t(1100))
            val e5e = m2.tickDragWatch(DragObservation.Tracked(dragged, null), true, true, t(1200))
            check("W5c 上限後は据わり待ち→4tick 静止で位置+サイズ一括フル復元→追跡解除",
                e5d is DragWatchEvent.Awaiting && e5e is DragWatchEvent.FullRestore &&
                    e5e.target == AxRect(1200.0, 300.0, 900.0, 700.0) &&
                    !m2.isDragWatchArmed() && m2.lastTileFrame() == null, "$e5d / $e5e")

            // W6 live set が効く経路: 次ティックで浮元サイズ確認 → 復帰完了
            val m3 = seeded(true)
            m3.armDragWatch(t(0))
            m3.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(100))
            m3.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(500))
            m3.tickDragWatch(DragObservation.Tracked(AxRect(1300.0, 400.0, 960.0, 1020.0), null), true, true, t(600))
            val e6 = m3.tickDragWatch(DragObservation.Tracked(AxRect(1300.0, 400.0, 900.0, 700.0), null), true, true, t(700))
            check("W6 サイズ戻し実効→浮元確認で復帰完了・追跡解除", e6 is DragWatchEvent.RestoreComplete && m3.lastTileFrame() == null, "$e6")

            // W7 手動リサイズ（着地サイズから >4pt 乖離）は対象外
            val m4 = seeded(true)
            m4.armDragWatch(t(0))
            m4.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(100))
            m4.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(500))
            m4.tickDragWatch(DragObservation.Tracked(AxRect(1300.0, 400.0, 960.0, 1020.0), null), true, true, t(600))
            val e7 = m4.tickDragWatch(DragObservation.Tracked(AxRect(1300.0, 400.0, 800.0, 600.0), null), true, true, t(700))
            check("W7 手動リサイズ/ネイティブタイルは対象外で追跡解除", e7 is DragWatchEvent.OutOfScope && m4.lastTileFrame() == null, "$e7")

            // W8 同一性ゲート: 枠連続 ≤4pt は乗り換え続行／幽霊枠は判定に入れない
            val m5 = seeded(true)
            m5.armDragWatch(t(0))
            m5.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(100))
            m5.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(500))
            val e8a = m5.tickDragWatch(DragObservation.DifferentWindow(AxRect(962.0, 31.0, 960.0, 1020.0), null), true, true, t(600))
            check("W8a 枠連続 2pt→乗り換えて続行（幽霊見送りではない）", e8a is DragWatchEvent.Awaiting, "$e8a")
            val ghost = AxRect(50.0, 50.0, 400.0, 300.0)
            val e8b = m5.tickDragWatch(DragObservation.DifferentWindow(ghost, null), true, true, t(700))
            val e8c = m5.tickDragWatch(DragObservation.DifferentWindow(ghost, null), true, true, t(800))
            val e8d = m5.tickDragWatch(DragObservation.DifferentWindow(ghost, null), true, true, t(900))
            val e8e = m5.tickDragWatch(DragObservation.DifferentWindow(ghost, null), true, true, t(1000))
            check("W8b 幽霊枠は SkippedIdentity（ログ 3→2→1→0・判定不発）",
                e8b is DragWatchEvent.SkippedIdentity && e8b.remainingLogs == 2 &&
                    (e8c as? DragWatchEvent.SkippedIdentity)?.remainingLogs == 1 &&
                    (e8d as? DragWatchEvent.SkippedIdentity)?.remainingLogs == 0 &&
                    (e8e as? DragWatchEvent.SkippedIdentity)?.remainingLogs == 0, "$e8b/$e8c/$e8d/$e8e")
            check("W8c 幽霊枠続行でも確定しない（lastTile 生存）", m5.lastTileFrame() != null && m5.isDragWatchArmed())

            // W9 アプリ終了 / W10 追跡窓クローズ → TargetReleased（記録も含めて手放し）
            val m6 = seeded(true)
            m6.armDragWatch(t(0))
            m6.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(100))
            val e9 = m6.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, false, t(600))
            check("W9 アプリ終了→TargetReleased・記録も消す", e9 is DragWatchEvent.TargetReleased && m6.lastTileFrame() == null, "$e9")
            val m7 = seeded(true)
            m7.armDragWatch(t(0))
            m7.tickDragWatch(DragObservation.Tracked(tileFrame, null), true, true, t(100))
            val e10 = m7.tickDragWatch(DragObservation.Tracked(null, null), true, true, t(600))
            check("W10 追跡窓が読めない（クローズ等）→TargetReleased", e10 is DragWatchEvent.TargetReleased && m7.lastTileFrame() == null, "$e10")

            return ok
        }

        /**
         * 読み戻し検証連鎖 golden（F2・正 setFrame 連鎖の純判定 [frameVerifyDecision] を
         * **偽枠注入で決定的に検証**・AX/Timer なしで動く）。連打時の「最新のみ反映・
         * 古い連鎖は書かない」は C3（gen ズレ→Abandoned）が担う。
         */
        private fun chainVerifyGolden(): Boolean {
            var ok = true
            fun check(name: String, cond: Boolean, detail: String = "") {
                println("shell-system-tile: chain-$name -> ${if (cond) "OK" else "NG"}${if (detail.isEmpty()) "" else "（$detail）"}")
                if (!cond) ok = false
            }
            val m = TilingModule()
            val target = AxRect(960.0, 30.0, 960.0, 1020.0)
            val landedOk = AxRect(960.5, 30.5, 960.5, 1020.0)  // ≤1pt 内
            val landedEdge = AxRect(961.0, 30.0, 960.0, 1020.0) // ちょうど 1pt（収束側）
            val landedOff = AxRect(962.0, 30.0, 960.0, 1020.0)  // 2pt ズレ
            check("C1 ズレ 2pt・attempt0 → ReSet(1)（正「読戻し≠→再適用」）",
                m.frameVerifyDecision(1, 1, landedOff, target, 0) == FrameVerifyAction.ReSet(1))
            check("C2 収束（≤1pt）→ Converged",
                m.frameVerifyDecision(1, 1, landedOk, target, 1) == FrameVerifyAction.Converged)
            check("C2b 境界ちょうど 1pt は収束側（正 ≤1 と同条件）",
                m.frameVerifyDecision(1, 1, landedEdge, target, 0) == FrameVerifyAction.Converged)
            check("C3 連打で gen ズレ → Abandoned（古い連鎖は**書かず**に消える＝最新のみ反映）",
                m.frameVerifyDecision(1, 2, landedOff, target, 0) == FrameVerifyAction.Abandoned)
            check("C4 試行尽き（attempt=3）でまだズレ → GaveUp（正 attempt<3 gate 相当）",
                m.frameVerifyDecision(1, 1, landedOff, target, 3) == FrameVerifyAction.GaveUp)
            check("C5 読み取り不可（窓クローズ等）→ FrameUnreadable（正 guard let 相当）",
                m.frameVerifyDecision(1, 1, null, target, 0) == FrameVerifyAction.FrameUnreadable)
            // 連打シミュレーション: apply×3 相当の gen を進め、古い連鎖（gen=1/2）の最終判定が
            // すべて Abandoned になること＝「滞留连锁が後から窓へ書く」現象の不在を保証
            val m2 = TilingModule()
            m2.setFrameGeneration += 3
            val stale1 = m2.frameVerifyDecision(1, m2.setFrameGeneration, landedOff, target, 0)
            val stale2 = m2.frameVerifyDecision(2, m2.setFrameGeneration, landedOff, target, 1)
            val latest = m2.frameVerifyDecision(3, m2.setFrameGeneration, landedOff, target, 0)
            check("C6 連打後: 古い連鎖 gen=1/2 は Abandoned・最新 gen=3 のみ ReSet（最新反映・古い破棄）",
                stale1 == FrameVerifyAction.Abandoned && stale2 == FrameVerifyAction.Abandoned &&
                    latest == FrameVerifyAction.ReSet(1), "$stale1/$stale2/$latest")

            return ok
        }

        fun selftestExit(): Unit = exitProcess(selftest())

        @OptIn(ExperimentalForeignApi::class)
        private fun residentSize(): Long = memScoped {
            val info = alloc<proc_taskinfo>()
            val rc = proc_pidinfo(getpid(), PROC_PIDTASKINFO, 0uL, info.ptr, sizeOf<proc_taskinfo>().toInt())
            if (rc <= 0) -1L else info.pti_resident_size.toLong()
        }
    }
}
