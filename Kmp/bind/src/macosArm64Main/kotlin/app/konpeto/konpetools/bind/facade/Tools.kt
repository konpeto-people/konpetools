@file:OptIn(ExperimentalForeignApi::class) // cinterop 使用多数（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.fgets
import platform.posix.pclose
import platform.posix.popen

/// ツール実行結果。exitCode はシェル終了ステータス復号後（WEXITSTATUS 相当）。
/// 信号死は負値（-signal）で返す（0 は成功专用）。
data class ToolRun(val exitCode: Int, val output: String) {
    val ok: Boolean get() = exitCode == 0
}

/// シェル単一引数のクォート（`'…'\''…'` 方式。Swift の「クォート含むパスは拒否」より強い escapes 版）。
private fun shellQuote(arg: String): String = "'" + arg.replace("'", "'\\''") + "'"

/// macOS ネイティブ CLI ツールを 1 回実行して stdout+stderr を集める（Swift `Updater.runTool` の対応物、
/// ただし `Process` が K/N の Foundation klib で使えないため **popen/pclose** で同等を実現）。
///
/// - stdout と stderr は 1 本に統合（Swift と同じ「stdout+stderr を返す」）。
/// - `codesign -dvv` のように **stderr へ出す**ツールも拾える（内部で `2>&1`）。
/// - タイムアウトは無し（Swift runTool の `waitUntilExit` と同じ待ち方）。ネット系は
///   `curl --max-time` 側で効かせる（BindUpdate.fetchRelease/downloadTo がやっている）。
/// - 閉じパイプ等で pclose が errno 性の変化を返す edge はないものとする（自前起動のみ）。
internal fun runToolImpl(executable: String, arguments: List<String>): ToolRun {
    val cmd = (listOf(executable) + arguments).joinToString(" ") { shellQuote(it) } + " 2>&1"
    val pipe = popen(cmd, "r") ?: return ToolRun(-1, "popen 失敗（fork/exec 不可?）: $cmd")
    val sb = StringBuilder()
    memScoped {
        val buf = allocArray<kotlinx.cinterop.ByteVar>(4096)
        while (fgets(buf, 4096, pipe) != null) {
            sb.append(buf.toKString())
        }
    }
    val raw = pclose(pipe) // pclose がストリームを閉じる（fclose 不要・二重クローズ回避）
    val code = if (raw and 0x7f == 0) (raw shr 8) and 0xff else -(raw and 0x7f)
    return ToolRun(code, sb.toString())
}
