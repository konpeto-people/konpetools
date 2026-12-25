@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy

/// P1-C デモアプのエントリポイント（plan-kotlin-native-migration P1-C）。
///
/// Swift の @main AppDelegate と違い、K/N は main() で `NSApplication.sharedApplication` を
/// 自分で握って `run()` する。delegate は strong な局部変数で保持する
/// （NSApp.delegate は ObjC 側が assign で持つだけなので、Kotlin 側で持たないと解放される）。
///
/// 起動モード:
/// - 既定: GUI 常駐（LSUIElement 相当。`NSApplicationActivationPolicyAccessory`）
/// - `--selftest`: メニュー target-action / データソースの自己検証だけ走らせて終了
///   （window server を触らない箇所のみ・開発シェルから実行できる）
/// - `--gui-selftest`: GUI セッションで起動し、設定窓・履歴窓を実際に開いて
///   ログに成否を出してから sentinel 終了を待つ（`open --args --gui-selftest`）
/// `--gui-selftest` の受け渡し（main → delegate）。開発シェルから GUI 実検証を
/// 自動化するためのデモ専用フラグ（本番では不要）。
internal var guiSelfTest: Boolean = false

fun main(args: Array<String>) {
    if (args.contains("--selftest")) {
        val passed = runSelfTest()
        // ここは NSApp.run() を通らないので exitProcess で直接落ちる（終了コードで合否を出す）
        kotlin.system.exitProcess(if (passed) 0 else 1)
    }
    guiSelfTest = args.contains("--gui-selftest")

    val app = NSApplication.sharedApplication
    // Dock に出ない常駐種別（この platform バインディングでは定数が型付きクラスのスコープに出る）
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    val delegate = DemoDelegate() // ← strong 保持（上記コメント）
    app.delegate = delegate
    DemoLog.line("main: NSApp.run() へ（Ctrl+C では消えず、メニュー終了/sentinel で終わる）")
    app.run()
}
