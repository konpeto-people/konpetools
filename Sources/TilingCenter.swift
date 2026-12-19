import AppKit
import ApplicationServices
import KonpeToolsCore

/// ウィンドウタイルセンター（M5・D-8/D-13）。frontmost アプリのフォーカスウィンドウを
/// AX position/size で動かす。権限は⌘V 送出と同一のアクセシビリティ 1 個（新規 0）。
///
/// 矩形表・照合は Core の `Tiling`（純関数）。ここは AX と座標系と「直前タイル記録」のグルー。
/// キー配線（⌘ 矢印直取り・ユーザー指定 2026-12-19）は AppDelegate が `HotKeyCenter` に登録する。
///
/// **座標系の約束（実測で踏んだ落とし穴・doc/kb-window-tiling.md）**:
/// AX の position/size は「左上原点・y 下向き」のグローバル座標。NSScreen の frame/visibleFrame は
/// 「左下原点」。ここを混ぜると上下反転した。内部は AX 空間（左上原点）で統一し、
/// NSScreen から受けるときだけ `axVisibleFrame` で反転する。Core の `UnitRect`（y=上起点）と
/// 同じ向きなので規格化・逆変換は素直に書ける。
///
/// 付録機能: タイル済みウィンドウを**ドラッグし始めた瞬間から、サイズがタイル前のサイズへ
/// 戻る**（ユーザー要望 2026-12-19・即時復帰版）。タイル実行時に 1 枠だけ「タイル前の枠」を覚え、
/// 動かされた検出のたびにサイズだけ set する（位置はドラッグ側に譲る）。
/// ドラッグ中の set を無視するアプリには、据わった時点（ドロップ）のフル復元でフォールバック。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class TilingCenter: Utility, @unchecked Sendable {
    let id = "window-tiling"
    let displayName = "ウィンドウタイル"

    /// 直近タイルしたウィンドウの記録。**1 枠だけ**（別ウィンドウをタイルすると上書き。
    /// 甜品として被害が小さいので許容 — plan のリスク欄）。枠は AX 空間（左上原点）。
    private struct TileRecord {
        /// タイルしたアプリの pid（ウォッチ対象の特定に使う）。
        let pid: pid_t
        /// 適用したタイル枠（AX 空間）。ドラッグ検出の基準位置。
        let tileRect: CGRect
        /// タイル前のウィンドウ枠（AX 空間）。⌘↑ 復元とドラッグ時サイズ戻しの復元元。
        let prevFrame: CGRect
    }
    private var lastTile: TileRecord?

    /// タイル記録がある間だけ回すドラッグ監視ポーリング（通常は停止 = 常駐コストなし）。
    private var dragWatchTimer: Timer?
    /// ドラッグ終了判定用（直近ティックの位置）。
    private var lastWatchedOrigin: CGPoint?
    /// 「位置が据わった」連続ティック数。フォールバック（ドロップ時フル復元）の発火判定に使う。
    private var dragSettleTicks = 0
    /// ドラッグ中に試したサイズ set の回数。アプリがドラッグ中の AX set を無視することがあり、
    /// 効かなければ次のティックで再試行（上限超過後は据わりフォールバックに任せる）。
    private var liveResizeTries = 0

    /// 指定タイルをフォーカスウィンドウへ適用する（⌘←/→・4 隅系）。位置・サイズの一括適用。
    /// 半分タイルは**画面間巡回の入口**（ユーザー指定 2026-12-19・plan-tiling-half-cycle）:
    /// 現在位置が巡回表（メイン右→サブの左/右→メイン左）の歩目なら、押した方向の
    /// 次/前歩目（画面を跨ぎ得る）へ進み、表の外（浮遊・4 分割・最大化）なら従来どおり
    /// 今いる画面の該当半分に適用する。4 分割・最大化はこの分岐に入らない。
    func apply(_ tile: Tile) {
        guard let app = NSWorkspace.shared.frontmostApplication,
              let current = currentContext() else { return }
        // まだ浮いている窓なら「浮元」をここに記録。既にタイル中の窓の貼り直しなら
        // 本物の浮元（前回の prevFrame）を守って上書きしない。
        var prev = current.frame
        if Tiling.isTiled(current.normalized), let last = lastTile, last.pid == app.processIdentifier {
            prev = last.prevFrame
        }
        // 巡回の目的地（画面・半分）。表の外なら「今いる画面・押された半分」のまま。
        var destination = current.screen
        var unit = tile.unit
        if tile == .leftHalf || tile == .rightHalf,
           let index = NSScreen.screens.firstIndex(of: current.screen),
           let step = Tiling.nextHalfCycleStep(
               screenIndex: index, rect: current.normalized,
               screenCount: NSScreen.screens.count,
               direction: tile == .rightHalf ? 1 : -1
           ) {
            destination = NSScreen.screens[step.screenIndex]
            unit = step.tile.unit
        }
        let frame = rect(for: unit, in: axVisibleFrame(of: destination))
        setFrame(frame, to: current.window)
        lastTile = TileRecord(pid: app.processIdentifier, tileRect: frame, prevFrame: prev)
        startDragWatchIfNeeded()
    }

    /// 最大化 ↔ 復元（⌘↑）。最大化中に再押下ならタイル前の枠（位置・サイズ）へ戻す。
    func toggleMaximize() {
        guard let current = currentContext() else { return }
        if Tiling.isMaximized(current.normalized), let last = lastTile {
            lastTile = nil
            setFrame(last.prevFrame, to: current.window)
            return
        }
        apply(.maximized)
    }

    /// 次の / 前のディスプレイへ送信（⌃⌥⇧←/→）。使用領域内の相対位置・サイズはそのまま。
    /// 画面は周回（末尾の次は先頭）。1 画面しかなければ no-op。
    func sendToDisplay(offset: Int) {
        guard let current = currentContext() else { return }
        let screens = NSScreen.screens
        guard screens.count > 1, let now = screens.firstIndex(of: current.screen) else { return }
        let destination = screens[(now + offset + screens.count) % screens.count]
        setFrame(rect(for: current.normalized, in: axVisibleFrame(of: destination)), to: current.window)
    }

    // MARK: - ドラッグ監視（タイル済み窓をドラッグしたらタイル前のサイズへ）

    private func startDragWatchIfNeeded() {
        guard dragWatchTimer == nil else { return }
        lastWatchedOrigin = nil
        dragSettleTicks = 0
        liveResizeTries = 0
        // ドラッグ中の即時復帰を見るので 0.1s。タイル記録が無い間は動かないので常駐コストは 0。
        let timer = Timer(timeInterval: 0.1, repeats: true) { [weak self] _ in self?.watchDrag() }
        RunLoop.main.add(timer, forMode: .common)
        dragWatchTimer = timer
    }

    /// ドラッグ監視。「タイル済み窓が位置だけ動かされた」ら**ドラッグ中に**サイズだけ浮元へ戻す。
    /// 位置はドラッグの持ち主（WindowServer/アプリ）に譲るのでサイズのみ set する。
    /// アプリがドラッグ中の AX set を無視することがあるので、効かなければ再試行し、
    /// それでも残ったまま位置が据わったら（ドロップ）位置・サイズ一括のフル復元で締める。
    private func watchDrag() {
        guard let tile = lastTile,
              let app = NSRunningApplication(processIdentifier: tile.pid),
              !app.isTerminated else {
            forgetTile()
            return
        }
        let appElement = AXUIElementCreateApplication(tile.pid)
        guard let window = focusedWindow(of: appElement), let frame = frame(of: window) else {
            forgetTile()
            return
        }
        let tileSized = abs(frame.width - tile.tileRect.width) <= 4 && abs(frame.height - tile.tileRect.height) <= 4
        let floatSized = abs(frame.width - tile.prevFrame.width) <= 4 && abs(frame.height - tile.prevFrame.height) <= 4

        if liveResizeTries > 0 {
            if floatSized {
                forgetTile()  // ドラッグ中に戻し成功 — 役目終了
                return
            }
            if !tileSized {
                forgetTile()  // 手動リサイズ・ネイティブ ドラッグタイル — 対象外
                return
            }
            // まだタイルサイズのままなら set が無視された → 下で再試行する。
        } else if !tileSized {
            forgetTile()  // ドラッグ前にサイズが変わった — 対象外
            return
        }

        let moved = abs(frame.minX - tile.tileRect.minX) > 4 || abs(frame.minY - tile.tileRect.minY) > 4
        guard moved else {
            lastWatchedOrigin = nil
            dragSettleTicks = 0
            return
        }
        // 動かされた → 左上を掴んだまま（= 現在位置で）サイズだけ即浮元へ。位置には触らない。
        if liveResizeTries < 3 {
            setSizeOnly(tile.prevFrame.size, to: window)
            liveResizeTries += 1
        }
        // フォールバック: 位置が据わる（≈0.4s 静止）まで残り、それでもタイルサイズのままなら
        // ドロップ後のフル復元（位置+サイズ一括・検証リトライ付き）で仕留める。
        if let last = lastWatchedOrigin, hypot(last.x - frame.minX, last.y - frame.minY) < 1 {
            dragSettleTicks += 1
        } else {
            dragSettleTicks = 0
        }
        lastWatchedOrigin = frame.origin
        guard dragSettleTicks >= 4 else { return }
        let target = CGRect(
            x: frame.minX, y: frame.minY,
            width: tile.prevFrame.width, height: tile.prevFrame.height
        )
        setFrame(target, to: window)
        forgetTile()
    }

    /// サイズだけ AX set。ドラッグ中は位置の主導権がドラッグ側にあるので位置を触らない場面用
    /// 兼、`setFrame` 内の size set 共通部（`AXValueCreate(.cgSize)` → set）。
    private func setSizeOnly(_ size: CGSize, to window: AXUIElement) {
        var size = size
        if let sizeValue = AXValueCreate(.cgSize, &size) {
            AXUIElementSetAttributeValue(window, kAXSizeAttribute as CFString, sizeValue)
        }
    }

    private func forgetTile() {
        dragWatchTimer?.invalidate()
        dragWatchTimer = nil
        lastWatchedOrigin = nil
        dragSettleTicks = 0
        liveResizeTries = 0
        lastTile = nil
    }

    // MARK: - 現ウィンドウ収集と座標変換

    /// フォーカスウィンドウの実枠（AX 空間）・画面・規格化枠。
    /// 取得失敗・フルスクリーン（別 Space で AX 移動不可）は nil。
    /// nil のとき誘導ダイアログ等は出さない — 静かな no-op（権限導線はメニューの「貼付権限」が兼ねる）。
    private func currentContext()
        -> (window: AXUIElement, frame: CGRect, screen: NSScreen, normalized: UnitRect)? {
        guard let app = NSWorkspace.shared.frontmostApplication else { return nil }
        let appElement = AXUIElementCreateApplication(app.processIdentifier)
        guard let window = focusedWindow(of: appElement), !isFullScreen(window),
              let frame = frame(of: window) else {
            return nil
        }
        // 画面選択だけ Cocoa 空間でやる（NSScreen.frame は左下原点なので AX 枠を変換して当てる）。
        let screen = screen(containing: cocoaFrame(fromAX: frame))
        let visible = axVisibleFrame(of: screen)
        return (window, frame, screen, normalized(frame, within: visible))
    }

    /// focused window。取れないとき（シートフォーカス等のごく少数）は windows 先頭で代用。
    private func focusedWindow(of appElement: AXUIElement) -> AXUIElement? {
        var value: CFTypeRef?
        if AXUIElementCopyAttributeValue(appElement, kAXFocusedWindowAttribute as CFString, &value) == .success,
           let candidate = value, CFGetTypeID(candidate) == AXUIElementGetTypeID() {
            return (candidate as! AXUIElement)
        }
        var windows: CFTypeRef?
        if AXUIElementCopyAttributeValue(appElement, kAXWindowsAttribute as CFString, &windows) == .success,
           let array = windows as? [AXUIElement], let first = array.first {
            return first
        }
        return nil
    }

    /// ウィンドウの現在枠（AX 空間 = グローバル左上原点）。読み失敗は nil。
    private func frame(of window: AXUIElement) -> CGRect? {
        guard let position = copyPoint(window, kAXPositionAttribute),
              let size = copySize(window, kAXSizeAttribute) else { return nil }
        return CGRect(origin: position, size: size)
    }

    /// ネイティブのフルスクリーン（別 Space）は AX 移動不可。触らずに引く（feasibility の落とし穴）。
    /// `kAXFullScreenAttribute` は Swift にエクスポートされていないため属性名リテラルで読む（AX の wire 名）。
    private func isFullScreen(_ window: AXUIElement) -> Bool {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(window, "AXFullScreen" as CFString, &value) == .success else {
            return false
        }
        return (value as? Bool) == true
    }

    /// AX の CGPoint 属性を読む（読み失敗は nil）。
    private func copyPoint(_ element: AXUIElement, _ attribute: String) -> CGPoint? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &value) == .success,
              let axValue = value, CFGetTypeID(axValue) == AXValueGetTypeID() else {
            return nil
        }
        var point = CGPoint.zero
        guard AXValueGetValue((axValue as! AXValue), .cgPoint, &point) else { return nil }
        return point
    }

    /// AX の CGSize 属性を読む（読み失敗は nil）。
    private func copySize(_ element: AXUIElement, _ attribute: String) -> CGSize? {
        var value: CFTypeRef?
        guard AXUIElementCopyAttributeValue(element, attribute as CFString, &value) == .success,
              let axValue = value, CFGetTypeID(axValue) == AXValueGetTypeID() else {
            return nil
        }
        var size = CGSize.zero
        guard AXValueGetValue((axValue as! AXValue), .cgSize, &size) else { return nil }
        return size
    }

    /// メイン画面（メニューバー側 = screens[0]）の高さ。Cocoa↔AX の上下反転換算に使う。
    private var primaryHeight: CGFloat { NSScreen.screens.first?.frame.height ?? 0 }

    /// Cocoa（左下原点）⇔ AX（左上原点）の y 反転。**両方向で同一の式**
    /// （`primaryHeight - maxY`）。反転を忘れると上下反転バグになる（実測・kb-window-tiling）。
    /// この 1 箇所以外で反転式を書かない。
    private func flippedY(_ frame: CGRect) -> CGRect {
        CGRect(x: frame.minX, y: primaryHeight - frame.maxY, width: frame.width, height: frame.height)
    }

    /// AX 空間の枠 → Cocoa 空間の枠（画面選択のための変換。y 反転）。
    private func cocoaFrame(fromAX frame: CGRect) -> CGRect {
        flippedY(frame)
    }

    /// NSScreen の使用領域（Cocoa・メニューバー/Dock 補正済）→ AX 空間の使用領域。
    /// ここを反転し忘れると「全ショートカットで上下に空間が空く」上下反転バグになる（実測）。
    private func axVisibleFrame(of screen: NSScreen) -> CGRect {
        flippedY(screen.visibleFrame)
    }

    /// ウィンドウ中心を含む画面（Cocoa 空間で判定）。どれも含まなければ main。
    private func screen(containing frame: CGRect) -> NSScreen {
        let center = CGPoint(x: frame.midX, y: frame.midY)
        return NSScreen.screens.first { $0.frame.contains(center) } ?? NSScreen.main ?? NSScreen.screens[0]
    }

    /// AX 空間の枠 → 使用領域内の規格化枠。AX も UnitRect も上起点なので反転なしで素直に書ける。
    private func normalized(_ frame: CGRect, within visible: CGRect) -> UnitRect {
        UnitRect(
            x: (frame.minX - visible.minX) / visible.width,
            y: (frame.minY - visible.minY) / visible.height,
            w: frame.width / visible.width,
            h: frame.height / visible.height
        )
    }

    /// 規格化枠 → AX 空間のターゲット矩形（そのまま AX に set できる）。
    private func rect(for unit: UnitRect, in visible: CGRect) -> CGRect {
        CGRect(
            x: visible.minX + unit.x * visible.width,
            y: visible.minY + unit.y * visible.height,
            width: unit.w * visible.width,
            height: unit.h * visible.height
        )
    }

    /// AX set。**位置→サイズの順**にする（サイズを先にすると「今いる位置から画面に収まる」よう
    /// リサイズが clamp され、縦が足りない枠で確定することがある。実測: 半分タイルが 2 回押しに
    /// なる症状）。セット後 50ms で読み戻し、1pt 以上ズレていれば再適用（最大 3 回）。
    /// 一括 set がまれに効き切る前に終わる（実測: 最大化で左に余白）の対策。
    /// 最小サイズ制約のあるウィンドウは相手側で clamp され、リトライも同じ結果になる（仕様）。
    private func setFrame(_ frame: CGRect, to window: AXUIElement, attempt: Int = 0) {
        var origin = frame.origin
        if let positionValue = AXValueCreate(.cgPoint, &origin) {
            AXUIElementSetAttributeValue(window, kAXPositionAttribute as CFString, positionValue)
        }
        setSizeOnly(frame.size, to: window)  // size set はドラッグ時戻しと共通（位置→サイズの順は維持）
        guard attempt < 3 else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.05) { [weak self] in
            guard let now = self?.frame(of: window) else { return }
            if abs(now.minX - frame.minX) > 1 || abs(now.minY - frame.minY) > 1
                || abs(now.width - frame.width) > 1 || abs(now.height - frame.height) > 1 {
                self?.setFrame(frame, to: window, attempt: attempt + 1)
            }
        }
    }
}
