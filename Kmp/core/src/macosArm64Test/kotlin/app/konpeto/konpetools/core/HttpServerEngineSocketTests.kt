package app.konpeto.konpetools.core

import app.konpeto.konpetools.core.api.HttpListenException
import app.konpeto.konpetools.core.api.HttpServerEngine
import app.konpeto.konpetools.core.api.PresentationApi
import app.konpeto.konpetools.core.api.PresentationHTTP
import app.konpeto.konpetools.core.api.PresentationHTTPReply
import app.konpeto.konpetools.core.api.PresentationReplyBody
import app.konpeto.konpetools.core.api.PresentationStaticProvider
import app.konpeto.konpetools.core.api.htonsPort
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.posix.AF_INET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.close
import platform.posix.connect
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.timeval
import platform.posix.usleep
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `HttpServerEngine` の実ソケット loopback 検査（macOS 側テスト・P2-A R1）。
 * listen → connect を同じプロセスでやる（check-start の「bind 失敗は同期 throw」を
 * NWListener ではなく BSD socket で実証する場所）。client 側に RCVTIMEO を張って
 * 失敗時にテストがハングしないようにする。
 */
@OptIn(ExperimentalForeignApi::class)
class HttpServerEngineSocketTests {
    private class FakeStatics : PresentationStaticProvider {
        override fun indexPage(): PresentationHTTPReply = reply(200, "INDEX")
        override fun asset(parts: List<String>): PresentationHTTPReply = reply(200, "ASSET")
        private fun reply(status: Int, body: String) = PresentationHTTPReply(
            status, listOf("content-type" to "text/plain"), PresentationReplyBody.Bytes(body.encodeToByteArray()),
        )
    }

    /** golden 状態の API を結線したエンジン（port 0 = OS が空きポートを選ぶ）。 */
    private fun wiredEngine(): Pair<HttpServerEngine, PresentationApi> {
        val state = ltGoldenState()
        val api = PresentationApi(state, port = 8791, statics = FakeStatics())
        val engine = HttpServerEngine(0)
        engine.requestHandler = { api.route(it) }
        return engine to api
    }

    // --- loopback クライアント小道具 ------------------------------------------

    private fun connectLocal(port: Int): Int {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        check(fd >= 0) { "client socket 作成失敗" }
        memScoped {
            val tv = alloc<timeval>()
            tv.tv_sec = 4.convert() // テストが詰まっても 4 秒で返す（CI ハング防止）
            tv.tv_usec = 0.convert()
            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
            val addr = alloc<sockaddr_in>()
            addr.sin_len = sizeOf<sockaddr_in>().toUByte()
            addr.sin_family = AF_INET.toUByte()
            addr.sin_port = htonsPort(port.toUShort())
            // 127.0.0.1 のネットワークオーダ byte 列は [7F,00,00,01]。
            // LE マシンでその byte 列になる UInt は 0x0100007F（127u だと [7F,00,00,00]=127.0.0.0 になる）
            addr.sin_addr.s_addr = 0x0100007Fu
            val rc = connect(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert())
            if (rc != 0) {
                // 診断: errno を添えて出す（ECONNREFUSED=無 listen / EADDRNOTAVAIL=アドレス組み立て誤り）
                val diag = "connect :$port 失敗 — ${app.konpeto.konpetools.core.api.errnoMessage()}"
                close(fd)
                error(diag)
            }
        }
        return fd
    }

    private fun sendAllLocal(fd: Int, text: String) {
        val data = text.encodeToByteArray()
        var off = 0
        while (off < data.size) {
            val n = data.usePinned { send(fd, it.addressOf(off), (data.size - off).convert(), 0) }.convert<Int>()
            check(n > 0) { "client send 失敗（$n）" }
            off += n
        }
    }

    /** EOF（connection: close の書き切り）まで読む。タイムアウトで 0 以下ならそこで打ち切り。 */
    private fun recvUntilEof(fd: Int): ByteArray {
        var out = ByteArray(0)
        val chunk = ByteArray(8 * 1024)
        while (true) {
            val n = chunk.usePinned { recv(fd, it.addressOf(0), chunk.size.convert(), 0) }.convert<Int>()
            if (n <= 0) return out
            out += chunk.copyOfRange(0, n)
        }
    }

    /** [minBytes] 溜まるか打ち切りまで読む（SSE のように開きっぱなしの接続用）。 */
    private fun recvUpTo(fd: Int, minBytes: Int): ByteArray {
        var out = ByteArray(0)
        val chunk = ByteArray(8 * 1024)
        // 接続は開きっぱなしでも SO_RCVTIMEO（4 秒）で recv が返るのでハングしない
        while (out.size < minBytes) {
            val n = chunk.usePinned { recv(fd, it.addressOf(0), chunk.size.convert(), 0) }.convert<Int>()
            if (n <= 0) break
            out += chunk.copyOfRange(0, n)
        }
        return out
    }

    // --- 検査 -------------------------------------------------------------------

    @Test
    fun bindConflictThrowsSynchronouslyAndRestartAfterRelease() {
        // R8 契約の Kotlin 版: **bind 失敗は start() の同期 throw**（起動できた顔で死んだ NWListener の再現禁止）
        val (a, _) = wiredEngine()
        a.start()
        try {
            val used = a.boundPort
            assertTrue(used > 0, "port=0 指定で boundPort が確定していること")
            assertTrue(a.isRunning)

            val conflict = HttpServerEngine(used)
            val e = assertFailsWith<HttpListenException> { conflict.start() }
            assertEquals(used, e.port)

            // 競合解消後は同じポートへ再起動できる（check-start 52 本の要求）
            a.stop()
            assertFalse(a.isRunning)
            conflict.start()
            assertEquals(used, conflict.boundPort)
            conflict.stop()
        } finally {
            if (a.isRunning) a.stop()
        }
    }

    @Test
    fun doubleStartRejectedAndStopIsSynchronous() {
        val (engine, _) = wiredEngine()
        engine.start()
        assertFailsWith<IllegalStateException> { engine.start() }
        engine.stop()
        assertFalse(engine.isRunning)
        assertEquals(0, engine.boundPort)
        engine.start() // 停止後は再 start 可（restartable）
        engine.stop()
    }

    @Test
    fun getDisplayStateOverSocketEqualsSwiftGolden() {
        val (engine, _) = wiredEngine()
        engine.start()
        try {
            val fd = connectLocal(engine.boundPort)
            sendAllLocal(
                fd,
                "GET /api/d/state HTTP/1.1\r\nhost: 127.0.0.1:${engine.boundPort}\r\n" +
                    "x-rt-token: ${LtGoldenTokens.D}\r\n\r\n",
            )
            val response = recvUntilEof(fd).decodeToString()
            close(fd)
            assertEquals(PresentationLTGoldens.HTTP_DISPLAY_STATE_FULL, response)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun sseInitialFrameOverSocket() {
        val (engine, _) = wiredEngine()
        engine.start()
        try {
            val fd = connectLocal(engine.boundPort)
            sendAllLocal(fd, "GET /api/d/events?t=${LtGoldenTokens.D} HTTP/1.1\r\nhost: x\r\n\r\n")
            val expected = (PresentationLTGoldens.SSE_HEAD + PresentationLTGoldens.SSE_SNAPSHOT_DISPLAY_FRAME).encodeToByteArray()
            val got = recvUpTo(fd, expected.size)
            // SSE は開きっぱなしなので「期待 byte が先頭に入っているか」で比較する
            assertTrue(got.size >= expected.size, "初期フレームが届かない: ${got.size}/${expected.size} byte")
            assertEquals(expected.decodeToString(), got.copyOfRange(0, expected.size).decodeToString())
            assertTrue(engine.sseClientCount == 1, "購読登録されていなければいけない")
            close(fd) // 切断後も stop が破綻しないこと（次の検査で覆盖）
        } finally {
            engine.stop()
        }
    }

    @Test
    fun garbageRequestGetsReject400() {
        val (engine, _) = wiredEngine()
        engine.start()
        try {
            val fd = connectLocal(engine.boundPort)
            sendAllLocal(fd, "GARBAGE\r\n\r\n")
            assertEquals(
                PresentationHTTP.REJECT_400.decodeToString(),
                recvUntilEof(fd).decodeToString(),
            )
            close(fd)
        } finally {
            engine.stop()
        }
    }

    @Test
    fun periodicTimerFiresOnServerThread() {
        val (engine, _) = wiredEngine()
        var ticks = 0
        engine.addPeriodic(50L) { ticks++ }
        engine.start()
        try {
            usleep(400_000u) // 50ms 周期 × 余裕を持って 0.4 秒待つ
            assertTrue(ticks >= 2, "周期タスクが発火しない（ticks=$ticks）")
        } finally {
            engine.stop()
        }
    }
}
