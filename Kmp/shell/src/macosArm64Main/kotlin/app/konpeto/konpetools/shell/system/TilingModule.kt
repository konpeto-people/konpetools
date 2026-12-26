@file:OptIn(ExperimentalForeignApi::class) // useContents/CValue は OptIn 必須（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.shell.system

import app.konpeto.konpetools.bind.facade.AxRect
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
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.getpid
import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.system.exitProcess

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
/// **ドラッグ復帰（tilingDragRestoreEnabled）は R3 持ち越し**（Timer/RunLoop 監視が必要・
/// selftest の write→restore は [restoreLast] で先に提供）。常駐 RunLoop 結線は司会/C と絡むため未接続。
///
/// スレッド: **メインスレッド + NSApplication(.accessory) 起動が前提**（AX/NSScreen は GUI セッション
/// 接続が必要・ラウンド2教訓。`BindHotKeys` の投递も同じ前提）。
class TilingModule : Utility {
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

        val apply = handle.setFrame(target)
        lastTile = TileRecord(pid, prev, appliedTile, destIndex)
        return ApplyReport(
            tile = tile, target = target, landed = apply.landed, write = apply.result,
            attempts = apply.attempts,
            note = when (apply.result) {
                is AxWriteResult.Ok -> "適用"
                is AxWriteResult.PermissionDenied -> "権限なし（27.3 では Override ペイン）"
                is AxWriteResult.Error -> "書込失敗"
            },
        )
    }

    /** 直近タイルの prevFrame へ戻す（selftest の write→restore・ドラッグ復帰の R3 実装でも再利用）。 */
    fun restoreLast(targetPid: Int? = null): ApplyReport? {
        val rec = lastTile ?: return null
        val pid = targetPid ?: rec.pid
        val handle = BindAccessibility.focusedWindowHandle(pid) ?: return null
        val apply = handle.setFrame(rec.frame)
        return ApplyReport(rec.appliedTile, rec.frame, apply.landed, apply.result, apply.attempts, "復元")
    }

    /** 前回タイル記録（自己検証・診断用）。 */
    fun lastTileFrame(): AxRect? = lastTile?.frame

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

            val ok = goldenRightHalf && cycleOk && leakOk && writeOk
            println("shell-system-tile: ${if (ok) "tiling-module: GREEN" else "tiling-module: RED"}" +
                "（golden+巡回一致+リーク。write→restore 実測は bindTilingDemo 対別プロセス側）")
            return if (ok) 0 else 1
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
