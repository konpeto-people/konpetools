@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getenv
import platform.posix.getpid

/// デモ共通ログ。stdout とファイルの両方へ書く。
///
/// `.app` を `open` 起動すると stdout は捨てられるため、ファイル側
/// （既定 `~/Library/Logs/KonpeUiDemo/demo.log`、env `KONPE_UI_DEMO_LOG` で上書き）
/// を正として、開発シェルから生存・終了の検証に使う（P1-C 検証手順）。
///
/// 追記は `fopen(path, "a")` + `fputs` の 1 行 1 開閉。常駐アプリがログファイルの
/// ハンドルを握り続けると検証用の削除（`rm`）が効かなくなり、次の行が消えるため
/// 意図的に毎回開閉している（デモ精度で十分・本番では DiagLog 相当に置換予定）。
internal object DemoLog {

    private val path: String = getenv("KONPE_UI_DEMO_LOG")?.toKString()
        ?: ((NSHomeDirectory() ?: "/tmp") + "/Library/Logs/KonpeUiDemo/demo.log")

    init {
        // 親ディレクトリを作る（K/N 側の java.io 系は使わず Foundation に寄せる）
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(
                path = parent,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
        }
    }

    /// 1 行追記。`NSDate()` は Foundation のローカル日時表現（デモ精度で十分）。
    @OptIn(ExperimentalForeignApi::class)
    fun line(message: String) {
        val text = "${NSDate()} [pid=${getpid()}] $message\n"
        print(text)
        val handle = fopen(path, "a") ?: return
        fputs(text, handle)
        fclose(handle)
    }

    /// 検証用にログファイルパスを返す（自己テスト起動時に印字する）。
    fun path(): String = path
}
