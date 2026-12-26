// :shell 結合本体の入口（所有: 司会・P2）。
// P2 の結線順は現行 Swift 版の機能依存と同じ（plan-kotlin-native-migration P2）:
//   クリップボード記録 → ホットキー → 履歴パネル+⌘V → タイル → バッテリー → 設定
//   → LaunchAgent/Updater → プレゼンサーバ
// 3 体の参加はパッケージ単位 path 排他（shell/build.gradle.kts のコメント参照）。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.shell.presentation.PresentationServe
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy

/// `NSApplication.delegate` は参照を保持しないと K/N GC に拾われるためトップレベルで保持する
/// （bind HotKeyDemo で実測済みの教訓）。
private var delegateHolder: ShellApplication? = null

/// tty でない起動（`open` / launchd）のときだけ stdout をログファイルに差し替える。
/// 端末実行（isatty）は何もしないので開発中の `println` はそのままコンソールに出る。
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
private fun redirectStdoutToLogFileUnlessTty() {
    if (platform.posix.isatty(1) != 0) return // 端末（tty）なら何もしない
    if (stdoutIsPipe()) return // パイプ（Bun/検査台が読んでいる）もそのまま（§下注記）
    val home = platform.posix.getenv("HOME")?.toKString() ?: return
    val dir = "$home/Library/Logs/KonpeShell"
    // 0x1C0 = 0o700（self のみ rwx）。ACCESS_DEFAULT は platform.posix に無い（kb-kotlin-native §7）
    platform.posix.mkdir(dir, 0x1C0u)
    platform.posix.freopen("$dir/konpeShell.log", "a", platform.posix.stdout)
}

/// stdout を**行バッファ**に切り替える（pipe 時の C stdio full buffering 対策・実測陷阱）。
/// 何もしないと pipe 相手は 4〜8KB 埋まる/プロセス終了するまで 1 文字も出ず、
/// check-start.ts の banner 検査が「stdout 空」で全滅した（Swift の print は
/// FileHandle 直書きでこれが起きない）。tty は元来行単位なので挙動不変、
/// ログ freopen 後も行単位は運用上問題なし（ログは逐順に欲しい性分）。
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
private fun stdoutLineBuffered() {
    // _IOLBF=行単位 flush。buf=null で libc 既定サイズに任せる（size=0）
    platform.posix.setvbuf(platform.posix.stdout, null, platform.posix._IOLBF, 0uL.convert())
}

/// stdout がパイプ系（FIFO **または socketpair**）かどうか（S_ISFIFO/S_ISSOCK マクロは klib に
/// 生成されないため S_IFMT マスクで自己実装）。意図: `open`/launchd 起動（stdout=/dev/null 等）は
/// ログへ逃がすが、**検査台が stdout を明示的に取っている場合は stdout を返す**。
/// 実測陷阱: Bun.spawn の stdout:"pipe" は POSIX パイプでなく **socketpair**（S_IFSOCK）を渡す
/// — FIFO だけ見ると check-start の banner が全滅した（0 バイト、ログ行きのまま）。
/// 亲が `> file` にしたときは従来どおりログ freopen（自分の運用で確立済みなので変えない）。
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
private fun stdoutIsPipe(): Boolean = memScoped {
    val st = alloc<platform.posix.stat>()
    if (platform.posix.fstat(1, st.ptr) != 0) return@memScoped false
    val S_IFMT = platform.posix.S_IFMT.toInt()
    val S_IFIFO = platform.posix.S_IFIFO.toInt()
    val S_IFSOCK = platform.posix.S_IFSOCK.toInt()
    when (st.st_mode.toInt() and S_IFMT) {
        S_IFIFO, S_IFSOCK -> true
        else -> false
    }
}

/// konpeShell 入口。モードは 4 つ:
/// - `--lt-serve` … プレゼンサーバ専走（exitProcess で終わるため返らない）
/// - `--gui-selftest` … 常駐結線を自己検査して 2.5s 後に自動終了（司会 HEADLESS 検証口）
/// - `--clip-selftest` … クリップ記録ループ自走検査（/tmp の使い捨て store。
///   **`open` 起動必須** — 開発シェルは GUI のペーストボードセッションに繋がらないため）
/// - 既定 … 常駐（菜单栏に常時表示・NSApp.run() で待つ）
fun main(args: Array<String>) {
    // `open` 起動（launchd 親）で stdout が/dev/null 行きになるため、tty でないときだけ
    // ログファイルを stdout に差し替える（konpeShell.log。端末実行は従来どおりコンソールへ）。
    // 開発シェルは GUI のペーストボードセッションに繋がらないため、クリップ検査は
    // .app 化して `open` 起動で行うこと（bundling の教訓は AX デモと同じ・kb-kotlin-native §7）。
    redirectStdoutToLogFileUnlessTty()
    stdoutLineBuffered() // pipe 検査（check-start）が banner を逐次読めるように（§上の注記）

    if ("--lt-serve" in args) {
        PresentationServe.run(args.toList()) // Nothing を返す（exitProcess で終わる）
    }

    // 常駐 GUI 経路。sharedApplication 初アクセスで WindowServer とセッション接続が確立する
    // （ホットキー投递・StatusItem のboth 前提 — kb-kotlin-native §7）。
    val app = NSApplication.sharedApplication
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    val selftest = "--gui-selftest" in args
    val clipSelftest = "--clip-selftest" in args
    val delegate = ShellApplication(guiSelfTest = selftest, clipSelfTest = clipSelftest)
    delegateHolder = delegate
    app.setDelegate(delegate)

    println("konpe-shell: NSApplication starting (Accessory${if (selftest) "・gui-selftest" else if (clipSelftest) "・clip-selftest" else ""})")
    app.run() // applicationDidFinishLaunching で結線。終了はメニュー/selftest の terminate 1 経路
    println("konpe-shell: exited cleanly")
}
