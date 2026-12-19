import AppKit
import ApplicationServices
import KonpeToolsCore

/// ウィンドウタイルセンター（M5・D-8）。frontmost アプリのフォーカスウィンドウを
/// AX position/size で動かす。権限は⌘V 送出と同一のアクセシビリティ 1 個（新規 0）。
///
/// 矩形表・循環順序・照合は Core の `Tiling`（純関数）。ここは AX と画面座標の
/// グルーだけ持つ。ホットキー既定は ⌃⌥ 系で AppDelegate が `HotKeyCenter` に登録する
/// （⌘⌥ 矢印は Finder の戻る/進むと衝突するため。doc/plan-m5-window-tiling.md）。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class TilingCenter: Utility, @unchecked Sendable {
    let id = "window-tiling"
    let displayName = "ウィンドウタイル"

    /// 最大化を解いたときに戻す枠。**1 枠だけ**持つ（別ウィンドウを最大化すると上書き。
    /// 甜品として被害が小さいので許容 — plan のリスク欄）。
    private var preMaximizeFrame: CGRect?

    /// 左右列の循環を 1 歩進める（⌃⌥←/→）。
    func cycle(_ cycle: [Tile]) {
        guard let current = currentContext() else { return }
        let tile = Tiling.next(in: cycle, window: current.normalized)
        apply(rect(for: tile.unit, in: current.screen), to: current.window)
    }

    /// 最大化 ↔ 復元（⌃⌥↑）。最大化中に再押下なら直前の枠へ戻す。
    func toggleMaximize() {
        guard let current = currentContext() else { return }
        if Tiling.isMaximized(current.normalized), let back = preMaximizeFrame {
            preMaximizeFrame = nil
            apply(back, to: current.window)
        } else {
            preMaximizeFrame = current.frame
            apply(rect(for: Tile.maximized.unit, in: current.screen), to: current.window)
        }
    }

    /// 次の / 前のディスプレイへ送信（⌃⌥⇧←/→）。使用領域内の相対位置・サイズはそのまま。
    /// 画面は周回（末尾の次は先頭）。1 画面しかなければ no-op。
    func sendToDisplay(offset: Int) {
        guard let current = currentContext() else { return }
        let screens = NSScreen.screens
        guard screens.count > 1, let now = screens.firstIndex(of: current.screen) else { return }
        let destination = screens[(now + offset + screens.count) % screens.count]
        apply(rect(for: current.normalized, in: destination), to: current.window)
    }

    // MARK: - 現ウィンドウ収集と座標変換

    /// フォーカスウィンドウの実枠と画面。取得失敗・フルスクリーン（別 Space で AX 移動不可）は nil。
    /// nil のとき誘導ダイアログ等は出さない — 静かな no-op（権限導線はメニューの「貼付権限」が兼ねる）。
    private func currentContext()
        -> (window: AXUIElement, frame: CGRect, screen: NSScreen, normalized: UnitRect)? {
        guard let app = NSWorkspace.shared.frontmostApplication else { return nil }
        let appElement = AXUIElementCreateApplication(app.processIdentifier)
        guard let window = focusedWindow(of: appElement), !isFullScreen(window),
              let position = copyPoint(window, kAXPositionAttribute),
              let size = copySize(window, kAXSizeAttribute) else {
            return nil
        }
        let frame = CGRect(origin: position, size: size)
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

    /// ネイティブのフルスクリーン（別 Space）は AX 移動不可。触らずに引く（feasibility の落とし穴）。
    /// `kAXFullScreenAttribute` は Swift にエクスポートされていないため属性名リテラルで読む（AX のwire名）。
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
    private func apply(_ frame: CGRect, to window: AXUIElement) {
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
