@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.core.api

// [presentationRun] の実穴（D-7 の OS プリミティブ穴・HttpServerEngine と同じソースセット）。
// Swift の Foundation Process 相当を fork/exec + pipe + poll で自前実装する。Swift が Foundation
// Process で踏んだ「readDataToEndOfFile を先に呼ぶとハング」を構造的に避けるため、
// **読み取りは生存中から poll で並行に進める**（Swift は終了後に読む設計。出力が pipe を満たして
// 子ブロック→亲も待ちブロック、のデッドロック余地をなくす強化になっている）。
//
// fork 後の子プロセスは async-signal-safe な呼び出しだけ（dup2/close/execv/_exit）。
// argv は fork **前**に親側のアロケータで確保しておく（子は malloc を触らない）。
// execv は environ（fork でコピーされた親 env）を継承する — 検査が渡す
// FAKE_TAILSCALE_LOG / FAKE_OPEN_LOG はこれで偽スクリプトへ届く。

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.cstr
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.POLLIN
import platform.posix.SIGKILL
import platform.posix.SIGTERM
import platform.posix.S_IFREG
import platform.posix.WNOHANG
import platform.posix.X_OK
import platform.posix.__error
import platform.posix._exit
import platform.posix.access
import platform.posix.close
import platform.posix.dup2
import platform.posix.execv
import platform.posix.fork
import platform.posix.getenv
import platform.posix.kill
import platform.posix.pipe
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.read
import platform.posix.stat
import platform.posix.strerror
import platform.posix.waitpid
import kotlin.time.TimeSource

private const val DRAIN_BUF = 4096

public actual fun presentationRun(cmd: List<String>, timeoutMs: Long): PresentationCmdResult {
    if (cmd.isEmpty()) return PresentationCmdResult(-1, "empty command")
    val name = cmd[0]
    val pathEnv = getenv("PATH")?.toKString() ?: ""
    // 親 env の PATH をそのまま見る（検査の偽バイナリ差し替えが効く）。最小 PATH のときだけ homebrew 等を追記
    val exe = presentationWhich(name, pathEnv, ::isExecutableFile)
        ?: return PresentationCmdResult(-1, "ENOENT: $name")

    return memScoped {
        val pipefds = allocArray<IntVar>(2)
        if (pipe(pipefds) != 0) {
            return@memScoped PresentationCmdResult(-1, "pipe(): ${errnoText()}")
        }
        val readFd = pipefds[0]
        val writeFd = pipefds[1]

        // argv は fork 前に確保（子は execv までメモリ確保をしない）。終端は NULL。
        // `.cstr.ptr` は MemScope のアリーナに書く（ブロック末尾まで生存＝子と execv に十分）
        val argv = allocArray<CPointerVar<ByteVar>>(cmd.size + 1)
        argv[0] = exe.cstr.ptr
        for (i in 1 until cmd.size) argv[i] = cmd[i].cstr.ptr
        argv[cmd.size] = null

        val pid = fork()
        if (pid < 0) {
            close(readFd)
            close(writeFd)
            return@memScoped PresentationCmdResult(-1, "fork(): ${errnoText()}")
        }
        if (pid == 0) {
            // 子: stdout/stderr を同じパイプへ（Swift は 1 本の Pipe に両方入れていた）。
            // execv 失敗（実行中に消えた等）は _exit(127) — シェルの「実行不能」慣習値
            dup2(writeFd, 1)
            dup2(writeFd, 2)
            close(readFd)
            close(writeFd)
            execv(exe, argv)
            _exit(127)
        }
        close(writeFd) // 親の書き手は閉じる — パイプの書き手は子だけにして EOF を成立させる

        val start = TimeSource.Monotonic.markNow()
        val chunks = mutableListOf<ByteArray>()
        val pfd = alloc<pollfd>()
        val stp = alloc<IntVar>()
        val buf = allocArray<ByteVar>(DRAIN_BUF)
        var eof = false
        var reaped = false
        var status = 0
        var timedOut = false
        var hardKilled = false
        while (true) {
            if (!reaped && waitpid(pid, stp.ptr, WNOHANG) == pid) {
                reaped = true
                status = stp.value
            }
            if (!eof) {
                pfd.fd = readFd
                pfd.events = POLLIN.toShort()
                pfd.revents = 0
                if (poll(pfd.ptr, 1.convert(), 50) > 0 && (pfd.revents.toInt() and POLLIN.toInt()) != 0) {
                    // 排出できるだけ読む（出力が pipe size を超えて子が止まるのを防ぐ）
                    while (!eof) {
                        val n = read(readFd, buf, DRAIN_BUF.convert())
                        if (n == 0L) {
                            eof = true
                        } else if (n < 0) {
                            break // EAGAIN/EINTR — 次の poll に譲る
                        } else {
                            val len = n.toInt()
                            val piece = ByteArray(len)
                            for (i in 0 until len) piece[i] = buf[i]
                            chunks.add(piece)
                            if (len < DRAIN_BUF) break
                        }
                    }
                }
            }
            val elapsed = start.elapsedNow().inWholeMilliseconds
            if (!timedOut && elapsed >= timeoutMs) {
                timedOut = true
                kill(pid, SIGTERM) // Swift の terminate() 相当
            }
            if (timedOut && !hardKilled && elapsed >= timeoutMs + PRESENTATION_CMD_GRACE_MS) {
                hardKilled = true
                kill(pid, SIGKILL) // 最後の手（Darwin kill）
            }
            if (eof && reaped) break
            // 子が死んだのに EOF が来ない（孫がパイプを書き手中に持つ）は 1 秒で打ち切る
            // （Swift は readDataToEndOfFile で無限待ちになり得る箇所 — こちらは厳密に強い）
            if (reaped && timedOut && elapsed >= timeoutMs + PRESENTATION_CMD_GRACE_MS + 1_000) break
        }
        if (!reaped) {
            kill(pid, SIGKILL)
            waitpid(pid, stp.ptr, 0)
            status = stp.value
        }
        close(readFd)

        val total = chunks.sumOf { it.size }
        val merged = ByteArray(total)
        var off = 0
        for (chunk in chunks) {
            chunk.copyInto(merged, off)
            off += chunk.size
        }
        val text = merged.decodeToString().trim()
        if (timedOut) {
            return@memScoped PresentationCmdResult(-2, presentationTimeoutOutText(text, timeoutMs))
        }
        PresentationCmdResult(decodeWaitStatus(status), text)
    }
}

/**
 * waitpid の status を終了コードへ（WIFEXITED/WEXITSTATUS は sys/wait.h のマクロで
 * platform klib に生成されないため macOS ABI のビット形を直接使う・値は ABI 固定）。
 * シグナル死は 128+signum（シェルの慣習と同じ形に寄せる）。
 */
private fun decodeWaitStatus(status: Int): Int =
    if ((status and 0x7f) == 0) (status shr 8) and 0xff else 128 + (status and 0x7f)

/** access(X_OK) + 通常ファイル判定（Swift の FileManager.isExecutableFile と同じ意味。ディレクトリは false）。 */
private fun isExecutableFile(path: String): Boolean {
    if (access(path, X_OK) != 0) return false
    return memScoped {
        val st = alloc<stat>()
        stat(path, st.ptr) == 0 && (st.st_mode.toInt() and S_IFREG) == S_IFREG
    }
}

private fun errnoText(): String {
    val e = __error()?.pointed?.value ?: 0
    return strerror(e)?.toKString() ?: "errno $e"
}
