import AppKit
import ApplicationServices
import KonpeToolsCore

/// ウィンドウタイルセンター（M5・D-8/D-13）。frontmost アプリのフォーカスウィンドウを
/// AX position/size で動かす。権限は⌘V 送出と同一のアクセシビリティ 1 個（新規 0）。
///
/// 矩形表・照合は Core の `Tiling`（純関数）。ここは AX と画面座標と「直前タイル記録」のグルー。
/// キー配線（⌘ 矢印直取り・ユーザー指定 2026-12-19）は AppDelegate が `HotKeyCenter` に登録する。
///
/// 付録機能: タイル済みウィンドウを**ドラッグで動かすと、置いた位置でタイル前のサイズに戻す**
/// （ユーザー要望 2026-12-19）。タイル実行時に 1 枠だけ「タイル前の枠」を覚え、
/// 位置だけ動いてサイズがタイルのままの状態が安定したところでサイズだけ戻す。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class TilingCenter: Utility, @unchecked Sendable {
    let id = "window-tiling"
    let displayName = "ウィンドウタイル"

    /// 直近タイルしたウィンドウの記録。**1 枠だけ**（別ウィンドウをタイルすると上書き。
    /// 甜品として被害が小さいので許容 — plan のリスク欄）。
    private struct TileRecord {
        /// タイルしたアプリの pid（ウォッチ対象の特定に使う）。
        let pid: pid_t
        /// 適用したタイル枠（Cocoa 全画面座標）。ドラッグ検出の基準位置。
        let tileRect: CGRect
        /// タイル前のウィンドウ枠（⌘↑ 復元とドラッグ時サイズ戻しの復元元）。
        let prevFrame: CGRect
    }
    private var lastTile: TileRecord?

    /// タイル記録がある間だけ回すドラッグ監視ポーリング（通常は停止 = 常駐コストなし）。
    private var dragWatchTimer: Timer?
    /// ドラッグ終了判定用（2 連続ティックで位置が変わらなければ「置いた」とみなす）。
    private var lastWatchedOrigin: CGPoint?

    /// 指定タイルをフォーカスウィンドウへ適用する（⌘←/→・4 隅系）。
    func apply(_ tile: Tile) {
        guard let app = NSWorkspace.shared.frontmostApplication,
              let current = currentContext() else { return }
        // まだ浮いている窓なら「浮元」をここに記録。既にタイル中の窓の貼り直しなら
        // 本物の浮元（前回の prevFrame）を守って上書きしない。
        var prev = current.frame
        if Tiling.isTiled(current.normalized), let last = lastTile, last.pid == app.processIdentifier {
            prev = last.prevFrame
        }
        let frame = rect(for: tile.unit, in: current.screen)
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
        setFrame(rect(for: current.normalized, in: destination), to: current.window)
    }

    // MARK: - ドラッグ監視（タイル済み窓をドラッグしたらタイル前のサイズへ）

    private func startDragWatchIfNeeded() {
        guard dragWatchTimer == nil else { return }
        lastWatchedOrigin = nil
        // 0.2s は「ドラッグ中か」の判別用。タイル記録が無い間は動かないので常駐コストは 0。
        let timer = Timer(timeInterval: 0.2, repeats: true) { [weak self] _ in self?.watchDrag() }
        RunLoop.main.add(timer, forMode: .common)
        dragWatchTimer = timer
    }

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
        // サイズが変わっていたら手動リサイズかネイティブのドラッグタイル — 対象外として手放す。
        if abs(frame.width - tile.tileRect.width) > 4 || abs(frame.height - tile.tileRect.height) > 4 {
            forgetTile()
            return
        }
        let moved = abs(frame.minX - tile.tileRect.minX) > 4 || abs(frame.minY - tile.tileRect.minY) > 4
        guard moved else {
            lastWatchedOrigin = nil
            return
        }
        // 動いた → ドラッグ終了（位置が据わった）を待って、位置はそのままでサイズだけ浮元へ。
        if let last = lastWatchedOrigin, hypot(last.x - frame.minX, last.y - frame.minY) < 1 {
            let size = tile.prevFrame.size
            // 左上を掴んだまま縮む、という見え方に寄せる（Cocoa の左下原点だと上に跳ねて見える）。
            let target = CGRect(x: frame.minX, y: frame.maxY - size.height, width: size.width, height: size.height)
            setFrame(target, to: window)
            forgetTile()
        } else {
            lastWatchedOrigin = frame.origin
        }
    }

    private func forgetTile() {
        dragWatchTimer?.invalidate()
        dragWatchTimer = nil
        lastWatchedOrigin = nil
        lastTile = nil
    }

    // MARK: - 現ウィンドウ収集と座標変換

    /// フォーカスウィンドウの実枠と画面。取得失敗・フルスクリーン（別 Space で AX 移動不可）は nil。
    /// nil のとき誘導ダイアログ等は出さない — 静かな no-op（権限導線はメニューの「貼付権限」が兼ねる）。
    private func currentContext()
        -> (window: AXUIElement, frame: CGRect, screen: NSScreen, normalized: UnitRect)? {
        guard let app = NSWorkspace.shared.frontmostApplication else { return nil }
        let appElement = AXUIElementCreateApplication(app.processIdentifier)
        guard let window = focusedWindow(of: appElement), !isFullScreen(window),
              let frame = frame(of: window) else {
            return nil
        }
        let screen = screen(containing: frame)
        return (window, frame, screen, normalized(frame, in: screen))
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

    /// ウィンドウの現在枠（Cocoa 全画面座標）。読み失敗は nil。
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

    /// ウィンドウ中心を含む画面。どれも含まなければ main（単画面なら当然そちら）。
    private func screen(containing frame: CGRect) -> NSScreen {
        let center = CGPoint(x: frame.midX, y: frame.midY)
        return NSScreen.screens.first { $0.frame.contains(center) } ?? NSScreen.main ?? NSScreen.screens[0]
    }

    /// ウィンドウ枠（Cocoa 全画面座標）→ 画面使用領域内の規格化枠（y=上起点）。
    private func normalized(_ frame: CGRect, in screen: NSScreen) -> UnitRect {
        let vf = screen.visibleFrame
        return UnitRect(
            x: (frame.minX - vf.minX) / vf.width,
            y: (vf.maxY - frame.maxY) / vf.height,
            w: frame.width / vf.width,
            h: frame.height / vf.height
        )
    }

    /// 規格化枠 → 画面使用領域上の Cocoa 矩形（左下原点）。
    private func rect(for unit: UnitRect, in screen: NSScreen) -> CGRect {
        let vf = screen.visibleFrame
        return CGRect(
            x: vf.minX + unit.x * vf.width,
            y: vf.maxY - (unit.y + unit.h) * vf.height,
            width: unit.w * vf.width,
            height: unit.h * vf.height
        )
    }

    /// サイズ→位置の順で AX set。最小サイズ制約のあるウィンドウは相手側で clamp される
    /// （指定と違う枠になることがある — plan のリスク欄）。
    private func setFrame(_ frame: CGRect, to window: AXUIElement) {
        var size = frame.size
        var origin = frame.origin
        if let sizeValue = AXValueCreate(.cgSize, &size) {
            AXUIElementSetAttributeValue(window, kAXSizeAttribute as CFString, sizeValue)
        }
        if let positionValue = AXValueCreate(.cgPoint, &origin) {
            AXUIElementSetAttributeValue(window, kAXPositionAttribute as CFString, positionValue)
        }
    }
}
