// :shell 結合本体の入口（所有: 司会・P2）。
// P2 の結線順は現行 Swift 版の機能依存と同じ（plan-kotlin-native-migration P2）:
//   クリップボード記録 → ホットキー → 履歴パネル+⌘V → タイル → バッテリー → 設定
//   → LaunchAgent/Updater → プレゼンサーバ
// 3 体の参加はパッケージ単位 path 排他（shell/build.gradle.kts のコメント参照）。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.shell.presentation.PresentationServe
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy

/// `NSApplication.delegate` は参照を保持しないと K/N GC に拾われるためトップレベルで保持する
/// （bind HotKeyDemo で実測済みの教訓）。
private var delegateHolder: ShellApplication? = null

/// konpeShell 入口。モードは 3 つ:
/// - `--lt-serve` … プレゼンサーバ専走（exitProcess で終わるため返らない）
/// - `--gui-selftest` … 常駐結線を自己検査して 2.5s 後に自動終了（司会 HEADLESS 検証口）
/// - 既定 … 常駐（菜单栏に常時表示・NSApp.run() で待つ）
fun main(args: Array<String>) {
    if ("--lt-serve" in args) {
        PresentationServe.run(args.toList()) // Nothing を返す（exitProcess で終わる）
    }

    // 常駐 GUI 経路。sharedApplication 初アクセスで WindowServer とセッション接続が確立する
    // （ホットキー投递・StatusItem のboth 前提 — kb-kotlin-native §7）。
    val app = NSApplication.sharedApplication
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    val selftest = "--gui-selftest" in args
    val delegate = ShellApplication(guiSelfTest = selftest)
    delegateHolder = delegate
    app.setDelegate(delegate)

    println("konpe-shell: NSApplication starting (Accessory${if (selftest) "・gui-selftest" else ""})")
    app.run() // applicationDidFinishLaunching で結線。終了はメニュー/selftest の terminate 1 経路
    println("konpe-shell: exited cleanly")
}
