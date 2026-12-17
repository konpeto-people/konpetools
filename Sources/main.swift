import AppKit

/// アプリのエントリポイント。storyboard 無しで NSApplication を手動起動する。
/// （LSUIElement アプリ。Dock には出ずメニューバー常駐になる）
let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.run()
