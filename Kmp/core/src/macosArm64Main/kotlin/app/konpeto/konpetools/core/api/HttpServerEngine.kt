package app.konpeto.konpetools.core.api

// BSD socket の HTTP/1.1 サーバエンジン（macOS 側の「OS プリミティブの穴」拡張・P2-A R1）。
// D-7 境界: platform.* を import するのはこのソースセットだけ。ここは listen/accept/poll/send/recv の
// **メカニズムのみ**を持ち、プレゼンの意味（どのルートを叩くか）は知らない — 意味側は commonMain の
// `PresentationHTTP`（純プロトコル）と `PresentationApi`（ルーティング）が正で、shell/presentation が結線する。
//
// R8 の教訓の Kotlin 版契約: **bind 失敗は start() の同期 throw**（`HttpListenException`）。
// NWListener の非同期 `.failed` のような「起動できた顔で死んでいる」状態を作らない
// （失敗時は fd を引き剥がして roll back するので、競合解消後に同じインスタンスへ再 start() できる）。
//
// スレッドモデル（Swift の単一シリアルキュー相当）: サーバスレッド 1 本が accept・リクエスト処理・
// SSE 送信・周期タスクを直列に全部やる。[requestHandler] / [addPeriodic] の task / [broadcast] は
// 必ずサーバスレッドからだけ呼ばれる（PresentationState の直列所有者要件ここが担保する）。
// SSE への詰まり書き込みでループが固まらないよう、接続 fd には SO_RCVTIMEO / SO_SNDTIMEO を張る
// （kb-kotlin-native §7: macOS は切断先 send で SIGPIPE 死 → SO_NOSIGPIPE 必須）。死んだ SSE 接続は
// poll tick ごとの [sweepDeadSse] で能動除去する（正の stateUpdateHandler 相当・D-25 は §11 参照）。

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.EAGAIN
import platform.posix.ECONNRESET
import platform.posix.EINTR
import platform.posix.ENOTCONN
import platform.posix.INADDR_ANY
import platform.posix.MSG_DONTWAIT
import platform.posix.MSG_PEEK
import platform.posix.POLLIN
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.SO_SNDTIMEO
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.getsockname
import platform.posix.FIOCLEX
import platform.posix.ioctl
import platform.posix.listen
import platform.posix.pipe
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.pthread_create
import platform.posix.pthread_join
import platform.posix.pthread_t
import platform.posix.pthread_tVar
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.socket
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.sockaddr_storage
import platform.posix.socklen_tVar
import platform.posix.strerror
import platform.posix.timeval
import platform.posix.__error
import kotlin.concurrent.Volatile

/** listen/bind 失敗（start() の同期 throw 専用 — R8 契約）。 */
class HttpListenException(val port: Int, reason: String) :
    Exception("listen 失敗 :$port — $reason")

/** サーバスレッドが SSE として保持している 1 接続。 */
private class SseClient(val fd: Int, val role: PresentationRole)

/** 周期タスク（サーバスレッドで発火。Swift の startTimers 相当）。 */
private class Periodic(val periodMs: Long, var lastRun: Long, val task: () -> Unit)

/**
 * BSD socket ベースの HTTP/1.1 サーバエンジン（connection: close・SSE は開きっぱなし）。
 * [port] に 0 を渡すと OS が空きポートを選ぶ（[boundPort] で確定する — テスト運用口）。
 */
@OptIn(ExperimentalForeignApi::class)
class HttpServerEngine(val port: Int) {
    /**
     * リクエストハンドラ。**サーバスレッドで直列に呼ばれる**。返り値の
     * [PresentationReplyBody.Sse] は初期フレーム送信後に購読登録して接続を開く。
     */
    var requestHandler: ((PresentationHTTPRequest) -> PresentationHTTPReply)? = null

    /** サーバスレッドが生きているか（start() 成功〜 stop() 完了の間 true）。 */
    val isRunning: Boolean get() = runningFlag

    /** 開いている SSE 接続数（status 表示用ミラー。精密値が必要なときはサーバスレッド側で数える）。 */
    val sseClientCount: Int get() = sseClientCountFlag

    /** bind 後に確定した実ポート（port=0 指定時用。停止中は 0）。 */
    var boundPort: Int = 0
        private set

    private var listenFd = -1
    private var wakeReadFd = -1
    private var wakeWriteFd = -1
    private var serverTid: pthread_t? = null // join 用のスレッド ID。start() で確定
    private var serverThreadStarted = false
    private val clients = mutableListOf<SseClient>() // サーバスレッド専用（count だけが外部へミラーされる）
    private val timers = mutableListOf<Periodic>()   // start() 前登録のみ

    @Volatile
    private var runningFlag = false

    @Volatile
    private var sseClientCountFlag = 0

    /**
     * bind/listen して accept ループを開始する。**失敗はここが同期的に [HttpListenException] で投げる**
     * （bind 失敗=即エラー・競合解消後に同じインスタンスで再 start() OK — check-start 52 本の要求）。
     */
    fun start() {
        check(!runningFlag) { "HttpServerEngine は既に起動しています（stop() を先に）" }
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        if (fd < 0) throw HttpListenException(port, "socket(): ${errnoMessage()}")
        cloexec(fd) // 子プロセス（presentationRun）へ listen fd を漏らさない
        try {
            setSocketInt(fd, SO_REUSEADDR, 1)
            setSocketInt(fd, SO_NOSIGPIPE, 1)
            memScoped {
                val addr = alloc<sockaddr_in>()
                addr.sin_len = sizeOf<sockaddr_in>().toUByte()
                addr.sin_family = AF_INET.toUByte()
                addr.sin_port = htonsPort(port.toUShort())
                addr.sin_addr.s_addr = INADDR_ANY.toUInt() // ネットワークオーダの 0 はどの endian でも 0
                if (bind(fd, addr.ptr.reinterpret<sockaddr>(), sizeOf<sockaddr_in>().convert()) != 0) {
                    throw HttpListenException(port, "bind(): ${errnoMessage()}")
                }
                if (listen(fd, 32) != 0) throw HttpListenException(port, "listen(): ${errnoMessage()}")
                // port=0 のとき OS が振った実ポートを取り出す（テストの loopback 運用口）
                val name = alloc<sockaddr_in>()
                val len = alloc<socklen_tVar>()
                len.value = sizeOf<sockaddr_in>().convert()
                if (getsockname(fd, name.ptr.reinterpret(), len.ptr) == 0) {
                    boundPort = ntohsPort(name.sin_port)
                }
            }
            memScoped {
                val fds = allocArray<IntVar>(2)
                if (pipe(fds) != 0) throw HttpListenException(port, "pipe(): ${errnoMessage()}")
                wakeReadFd = fds[0]
                wakeWriteFd = fds[1]
            }
            listenFd = fd
            runningFlag = true
            // K/N stdlib にスレッドビルダーは無い（kotlin.concurrent.thread は JVM 版）→ pthread 直叩き。
            // staticCFunction はキャプチャ不可なので StableRef で自分を渡す（kb-kotlin-native §7 の系）
            val job = StableRef.create(EngineThreadJob { runLoop() })
            memScoped {
                val tid = alloc<pthread_tVar>()
                if (pthread_create(tid.ptr, null, engineThreadEntry, job.asCPointer()) != 0) {
                    job.dispose()
                    throw HttpListenException(port, "pthread_create(): ${errnoMessage()}")
                }
                serverTid = tid.value
            }
            serverThreadStarted = true
        } catch (e: Throwable) {
            // roll back: 半途の fd を残さない（失敗後に再 start() できる契約）
            runningFlag = false
            closeQuietly(fd)
            closeQuietly(wakeReadFd); wakeReadFd = -1
            closeQuietly(wakeWriteFd); wakeWriteFd = -1
            boundPort = 0
            throw e
        }
    }

    /**
     * accept ループを止め、SSE 接続と listen socket を閉じる。**呼び出し側で同期完了**（join 済み）。
     * stop() 後は state は呼び出しスレッドの単独所有になる（presentation の autosave 最終書き込みを
     * stop() の後から安全に呼べる — Swift の shutdown 経路と同じ形）。
     */
    fun stop() {
        runningFlag = false
        if (wakeWriteFd >= 0) {
            val one = ByteArray(1)
            one.usePinned { send(wakeWriteFd, it.addressOf(0), 1.convert(), 0) }
        }
        if (serverThreadStarted) {
            // 有界 join: サーバスレッドは poll(100ms) 単位で runningFlag を見て抜ける。
            // handleConnection が遅い客を掴んでいても CONNECTION_BUDGET_MS で打ち切られる（実測 worst < 10s）
            serverTid?.let { pthread_join(it, null) }
            serverThreadStarted = false
        }
        // サーバスレッドが動かなくなったので fd を閉じる（sendAll は SNDTIMEO で有界・遅い客も
        // 接続総量デッドラインで打ち切られるため、join は実務上必ず間に合う）
        for (c in clients) closeQuietly(c.fd)
        clients.clear()
        sseClientCountFlag = 0
        closeQuietly(listenFd); listenFd = -1
        closeQuietly(wakeReadFd); wakeReadFd = -1
        closeQuietly(wakeWriteFd); wakeWriteFd = -1
        boundPort = 0
    }

    /**
     * 周期タスク登録（heartbeat・clap lease・共有 watchdog・autosave）。**start() 前専用**
     * （Swift の startTimers が listener と同時に張られるのと同じ位置）。task はサーバスレッドで発火。
     */
    fun addPeriodic(periodMs: Long, task: () -> Unit) {
        check(!runningFlag) { "addPeriodic は start() 前に呼ぶこと" }
        timers.add(Periodic(periodMs, 0L, task))
    }

    /**
     * SSE 購読者全員へ配信する。[frameFor] はロールごとにフレーム byte を返す（null = そのロールへは
     * 流さない）。書き込み失敗の購読者はここで購読解除（Swift broadcast の removeValue と同じ）。
     * サーバスレッドからだけ呼ぶこと。
     */
    fun broadcast(frameFor: (PresentationRole) -> ByteArray?) {
        if (clients.isEmpty()) return
        var i = 0
        while (i < clients.size) {
            val c = clients[i]
            val bytes = frameFor(c.role)
            if (bytes != null && !sendAll(c.fd, bytes)) {
                closeQuietly(c.fd)
                clients.removeAt(i)
                sseClientCountFlag = clients.size
            } else {
                i++
            }
        }
    }

    // --- サーバスレッド内部 -----------------------------------------------------

    private fun runLoop() {
        memScoped {
            val fds = allocArray<pollfd>(2)
            while (runningFlag) {
                fds[0].fd = listenFd
                fds[0].events = POLLIN.convert()
                fds[0].revents = 0.convert()
                fds[1].fd = wakeReadFd
                fds[1].events = POLLIN.convert()
                fds[1].revents = 0.convert()
                val rc = poll(fds, 2.convert(), POLL_TICK_MS)
                if (rc > 0) {
                    if (fds[1].revents.toInt() != 0) drainWake()
                    // level-triggered: 保留接続は次回 poll でも即報告されるので 1 回 1 accept で取りこぼさない
                    if (fds[0].revents.toInt() != 0) acceptOne()
                }
                runDueTimers()
                sweepDeadSse()
            }
        }
    }

    private fun acceptOne() {
        memScoped {
            val storage = alloc<sockaddr_storage>()
            val len = alloc<socklen_tVar>()
            len.value = sizeOf<sockaddr_storage>().convert()
            val fd = accept(listenFd, storage.ptr.reinterpret(), len.ptr)
            if (fd < 0) return // EAGAIN/EINTR 待ち。poll が次に教えてくれる
            cloexec(fd) // accepted socket も子へ継承させない（ポート再投入の保証）
            handleConnection(fd, peerIPText(storage.ptr))
        }
    }

    private fun handleConnection(fd: Int, peer: String) {
        setSocketInt(fd, SO_NOSIGPIPE, 1)
        setSocketTimeval(fd, SO_RCVTIMEO, 3)
        setSocketTimeval(fd, SO_SNDTIMEO, 2)
        val deadline = nowEpochMillis() + CONNECTION_BUDGET_MS // 遅い客（slow-loris）総時間上限
        var buf = ByteArray(8 * 1024)
        var size = 0
        val chunk = ByteArray(16 * 1024)
        while (true) {
            val n = chunk.usePinned { recv(fd, it.addressOf(0), chunk.size.convert(), 0) }.convert<Int>()
            if (n <= 0) {
                // EOF / タイムアウト / エラー（RCVTIMEO 済み）。connection: close で 1 接続 1 リクエストなので切り捨てて可
                closeQuietly(fd)
                return
            }
            if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
            chunk.copyInto(buf, size, 0, n)
            size += n
            if (size > PresentationHTTP.MAX_READ) {
                closeQuietly(fd)
                return // ヘッダ/本文が上限超過の不正接続
            }
            when (val parsed = PresentationHTTP.parseRequest(buf, size, peer)) {
                is PresentationHTTPParse.Request -> {
                    processRequest(parsed.request, fd)
                    return
                }
                PresentationHTTPParse.Malformed -> {
                    sendAll(fd, PresentationHTTP.REJECT_400)
                    closeQuietly(fd)
                    return
                }
                PresentationHTTPParse.NeedMore -> {
                    if (nowEpochMillis() > deadline) {
                        closeQuietly(fd)
                        return
                    }
                }
            }
        }
    }

    private fun processRequest(req: PresentationHTTPRequest, fd: Int) {
        val handler = requestHandler
        if (handler == null) {
            closeQuietly(fd)
            return
        }
        val reply = try {
            handler(req)
        } catch (_: Throwable) {
            // ハンドラ例外でサーバを落とさない（Swift のキュー上例外と同じ扱い：当該接続だけ切る）
            closeQuietly(fd)
            return
        }
        when (val body = reply.body) {
            is PresentationReplyBody.Sse -> {
                if (sendAll(fd, PresentationHTTP.sseHeadBytes(reply)) && sendAll(fd, body.initialBytes)) {
                    clients.add(SseClient(fd, body.role)) // 開きっぱなし。以降は broadcast が書く
                    sseClientCountFlag = clients.size
                } else {
                    closeQuietly(fd)
                }
            }
            is PresentationReplyBody.Bytes -> {
                // 圧縮（Swift write() と同じ条件）: 空でない本文 + accept-encoding に gzip + 実際に小さくなる。
                // SSE は上で弾いたのでここは非 SSE のみ。**生データに gzip ヘッダを被せない**（presentationGzipIfSmaller が守る）
                val payload = body.bytes
                val gzipped = if (payload.isNotEmpty() && req.header("accept-encoding")?.contains("gzip") == true) {
                    presentationGzipIfSmaller(payload)
                } else {
                    null
                }
                sendAll(fd, PresentationHTTP.responseBytes(reply, req.method, gzipped))
                closeQuietly(fd) // connection: close — 書き切り済み（sendAll は SNDTIMEO 付きで完了を待つ）
            }
        }
    }

    private fun runDueTimers() {
        if (timers.isEmpty()) return
        val now = nowEpochMillis()
        for (t in timers) {
            if (t.lastRun == 0L) t.lastRun = now // 初回は「起動時刻」を基準に（起動直発火を防ぐ）
            if (now - t.lastRun >= t.periodMs) {
                t.lastRun = now
                t.task()
            }
        }
    }

    /**
     * 死んだ SSE 接続の能動掃引（**D-25**。正は `conn.stateUpdateHandler` で failed/cancelled/
     * waiting を能動購読解除 — S/PresentationServer.swift:469-475）。K/N の Network klib に状態購読
     * API 自体は実参照できるが、NWConnection は `nw_connection_create(endpoint,…)` でしか作れず、
     * **このエンジンが握る raw fd を NWConnection へ attach する公開 API が klib 全体に存在しない**
     * （nw_socket 系・with_fd・from_fd 家族 0 件・2026-12-27 実測 — kb-kotlin-native §11）。よって正の
     * 「意図」を BSD socket 形で移植する: poll tick（100ms）ごとに非ブロッキング
     * `recv(MSG_PEEK|MSG_DONTWAIT)` を当て、
     * - 0 = 相手の FIN（ブラウザタブを閉じた等）
     * - ECONNRESET/ENOTCONN = RST（カーネルが接続の死を確定済み）
     * を**その場で**購読解除する。従来は次の書き込み失敗（heartbeat ≤20s±）まで死んだ購読者が
     * 残り続けた。SSE は購読後にクライアントデータが来ない前提なので PEEK が見るのは EOF/
     * リセットのみ（万一 data が見えても消費せず保持 = 従来動作のまま）。FIN も RST も来ない
     * サイレント切断は PEEK でも不可だが、heartbeat 書き込みが SO_SNDTIMEO で有界に失敗して
     * 従来経路から除去される。
     */
    private fun sweepDeadSse() {
        if (clients.isEmpty()) return
        val probe = ByteArray(1)
        var i = 0
        while (i < clients.size) {
            val rc = probe.usePinned {
                recv(clients[i].fd, it.addressOf(0), 1.convert(), MSG_PEEK or MSG_DONTWAIT)
            }.convert<Long>()
            val dead = when {
                rc == 0L -> true // 相手 FIN
                rc < 0L -> when (lastErrno()) {
                    EAGAIN, EINTR -> false // EWOULDBLOCK と EAGAIN は同値 (35)。生存（データ無し）/シグナル割り込み
                    else -> true // ECONNRESET(54)/ENOTCONN(57) 等 — 死の確定した接続
                }
                else -> false // 余計な byte を送ってきた客。消費せず保持（従来動作）
            }
            if (dead) {
                closeQuietly(clients[i].fd)
                clients.removeAt(i)
                sseClientCountFlag = clients.size
            } else {
                i++
            }
        }
    }

    private fun drainWake() {
        val one = ByteArray(1)
        one.usePinned { recv(wakeReadFd, it.addressOf(0), 1.convert(), 0) }
    }

    private fun sendAll(fd: Int, data: ByteArray): Boolean {
        var off = 0
        while (off < data.size) {
            val n = data.usePinned { send(fd, it.addressOf(off), (data.size - off).convert(), 0) }.convert<Int>()
            if (n <= 0) return false // SNDTIMEO/切断
            off += n
        }
        return true
    }

    // --- POSIX 小道具 ------------------------------------------------------------

    private fun setSocketInt(fd: Int, option: Int, value: Int) {
        memScoped {
            val v = alloc<IntVar>()
            v.value = value
            setsockopt(fd, SOL_SOCKET, option, v.ptr, sizeOf<IntVar>().convert())
        }
    }

    private fun setSocketTimeval(fd: Int, option: Int, seconds: Int) {
        memScoped {
            val tv = alloc<timeval>()
            tv.tv_sec = seconds.convert()
            tv.tv_usec = 0.convert()
            setsockopt(fd, SOL_SOCKET, option, tv.ptr, sizeOf<timeval>().convert())
        }
    }

    /**
     * close-on-exec 設定。presentation の補助コマンド（tailscale/pmset/open）は
     * presentationRun の fork/exec で子プロセスを起動するため、素の fd だと listen socket と
     * accepted socket が子（ひいては孫）へ継承される。子が親より長く生きていると
     * 「終了したのにポートが塞がったまま」になる（check-start の再投入検査が落ちる形）。
     * accept4/SOCK_CLOEXEC は platform klib に無いため ioctl(FIOCLEX) を後から当てる。
     */
    private fun cloexec(fd: Int) {
        ioctl(fd, FIOCLEX.convert<ULong>())
    }

    /**
     * 接続元 IP 文字列（Swift peerIP と同じ「文字列で比較可能な形」）。
     * inet_ntop は platform.posix klib に生成されていないため IPv4 は手書き整形（エンジンが
     * AF_INET 専用 listen なのでこれで十分。IPv6 が来たら unknown = XFF 信頼判定は保守側へ倒れる）。
     */
    private fun peerIPText(storage: CPointer<sockaddr_storage>): String {
        val fam = storage.pointed.ss_family.toInt()
        if (fam != AF_INET) return "unknown"
        val b = storage.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr.toInt()
        val a0 = b and 0xff
        val a1 = (b shr 8) and 0xff
        val a2 = (b shr 16) and 0xff
        val a3 = (b ushr 24) and 0xff
        return "$a0.$a1.$a2.$a3"
    }

    private fun closeQuietly(fd: Int) {
        if (fd >= 0) close(fd)
    }

    companion object {
        /** poll の目覚まし間隔（ms）。周期タスクの分解能と stop() 応答のバランス点。 */
        private const val POLL_TICK_MS = 100

        /** 1 接続の読み取り総時間上限（slow-loris が join を無限に延ばせないための保険）。 */
        private const val CONNECTION_BUDGET_MS = 10_000L
    }
}

// --- ファイルスコープの C 補助 -------------------------------------------------

/** サーバスレッドへ渡す仕事（staticCFunction はキャプチャ不可なので StableRef で橋渡しする）。 */
private class EngineThreadJob(val loop: () -> Unit)

/** pthread_start_routine トランポリン。runLoop は返ったら self を解放して終わり。 */
@OptIn(ExperimentalForeignApi::class)
private val engineThreadEntry: CPointer<CFunction<(COpaquePointer?) -> COpaquePointer?>> =
    staticCFunction { arg: COpaquePointer? ->
        if (arg == null) return@staticCFunction null
        val ref = arg.asStableRef<EngineThreadJob>()
        val job = ref.get()
        ref.dispose()
        runCatching { job.loop() } // ループ内の例外でプロセスを落とさない（接続処理と同じ方針）
        null
    }

/** マクロ関数 htons は生成されない（kb-kotlin-native §7）→ 自前。IPv4 ポートはネットワークオーダ。 */
internal fun htonsPort(host: UShort): UShort =
    ((((host.toUInt() and 0xffu) shl 8) or (host.toUInt() shr 8)) and 0xffffu).toUShort()

internal fun ntohsPort(net: UShort): Int {
    val n = net.toUInt()
    return (((n and 0xffu) shl 8) or (n shr 8)).toInt()
}

/** `errno`（スレッドローカルエラー番号）→ 文字列。macOS の klib では `__error()` 経由。 */
@OptIn(ExperimentalForeignApi::class)
internal fun lastErrno(): Int = __error()?.pointed?.value ?: 0

/** errno を「errno 48 (Address in use)」形の短文にする（起動失敗ログの人間可読性）。 */
@OptIn(ExperimentalForeignApi::class)
internal fun errnoMessage(): String {
    val e = lastErrno()
    val text = strerror(e)?.toKString()
    return if (text != null) "errno $e ($text)" else "errno $e"
}
