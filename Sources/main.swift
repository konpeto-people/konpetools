import AppKit

/// `--lt-serve` はヘッドレスサーバモード（P-C）。メニューバー UI を立てず FOREGROUND で待つ。
/// ブラックボックス検査（scripts/lt-check）とデバッグ用の入口。
if CommandLine.arguments.contains("--lt-serve") {
    PresentationServe.run() // 返らない
}

/// アプリのエントリポイント。storyboard 無しで NSApplication を手動起動する。
/// （LSUIElement アプリ。Dock には出ずメニューバー常駐になる）
let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.run()
