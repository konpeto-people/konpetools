package app.konpeto.konpetools.bind.httpdemo

import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.refTo
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.value
import platform.posix.AF_INET
import platform.posix.SO_NOSIGPIPE
import platform.posix.SO_RCVTIMEO
import platform.posix.SO_REUSEADDR
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.accept
import platform.posix.bind
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.fflush
import platform.posix.listen
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.timeval

/// デモ ④（P1-B）: `platform.posix` の BSD socket だけで動く HTTP/1.1 エコーサーバ。
///
/// cinterop 不要（K/N 同梱 platform.posix で足りる証明）。`connection: close` を守り、
/// GET のみ 200 text/plain でリクエスト行をエコーする。プレゼンサーバ（P2）の
/// socket 土台がこの形で行けるかの検証が目的。
///
/// 使い方:
/// - 無引数（既定）: 自分のポートへ自分自身が接続して **in-process self-check**。
///   connect→send→accept→recv→応答→recv の全経路を単一スレッドで決定的に回す
///   （スレッド・コルーチン依存ゼロ。接続は listen キューに積まれるので accept 前に完了する）。
/// - `serve [port]`: 終了までリクエストを返し続ける（bash スクリプトが curl で外から検査するため）。
///
/// 注意（陷阱）:
/// - macOS は `SIGPIPE` を既定で殺しシグナルとして扱う。切れたソケットへ send すると
///   プロセスごと死ぬので accept 毎に `SO_NOSIGPIPE` を立てる。
/// - stdout はリダイレクト時ブロック-buffered。kexe を kill する運用なので
///   サーバ経路のログは毎回 `fflush(null)` で流す（でないとログが飛ぶ）。
private const val TAG = "bind-http-demo"

/// self-check / serve の既定ポート（開発機の高め番号。衝突時は serve 側だけ引数で変える）。
private const val DEFAULT_PORT = 39873

@OptIn(ExperimentalForeignApi::class)
fun main(args: Array<String>) {
    if (args.firstOrNull() == "serve") {
        val port = args.getOrNull(1)?.toIntOrNull() ?: DEFAULT_PORT
        serveForever(port)
    } else {
        val ok = selfCheck(DEFAULT_PORT + 1)
        println("$TAG selfcheck ${if (ok) "PASS" else "FAIL"}")
        fflush(null)
        exitProcess(if (ok) 0 else 1)
    }
}

/// listening socket を 127.0.0.1:port に作る。失敗時 -1（呼び出し側でログして終了）。
@OptIn(ExperimentalForeignApi::class)
private fun newListener(port: Int): Int {
    val fd = socket(AF_INET, SOCK_STREAM, 0)
    if (fd < 0) return -1
    memScoped {
        val opt = alloc<kotlinx.cinterop.IntVar>()
        opt.value = 1
        setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, opt.ptr, sizeOf<kotlinx.cinterop.IntVar>().convert())
        val addr = alloc<sockaddr_in>()
        addr.sin_len = sizeOf<sockaddr_in>().toUByte()
        addr.sin_family = AF_INET.convert() // macOS の sa_family_t は UInt8
        addr.sin_port = htons16(port)
        // 127.0.0.1 をネットワークバイトオーダのリテラルで（htonl を引かない）。
        addr.sin_addr.s_addr = 0x0100007Fu
        if (bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) != 0) return -1
    }
    if (listen(fd, 16) != 0) return -1
    return fd
}

/// 応答送信前の定型ソケット調整（send 失敗でプロセスが死なないための SO_NOSIGPIPE）。
@OptIn(ExperimentalForeignApi::class)
private fun armNoSigpipe(fd: Int) {
    memScoped {
        val opt = alloc<kotlinx.cinterop.IntVar>()
        opt.value = 1
        setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, opt.ptr, sizeOf<kotlinx.cinterop.IntVar>().convert())
    }
}

/// GET なら 200 text/plain（リクエスト行をエコー）、それ以外は 405。`Connection: close`。
/// 戻り値は送信バイト数。
@OptIn(ExperimentalForeignApi::class)
private fun respondEcho(fd: Int, requestLine: String): Int {
    val method = requestLine.substringBefore(' ')
    val statusLine = if (method == "GET") "HTTP/1.1 200 OK" else "HTTP/1.1 405 Method Not Allowed"
    val body = "konpe-bind-http ok\nrequest: $requestLine\n"
    val bodyBytes = body.encodeToByteArray()
    val resp = buildString {
        append(statusLine).append("\r\n")
        append("Content-Type: text/plain\r\n")
        append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        append("Connection: close\r\n")
        append("\r\n")
        append(body)
    }.encodeToByteArray()
    val sent = send(fd, resp.refTo(0), resp.size.convert(), 0)
    return sent.toInt()
}

/// リクエスト行（CRLF 前行）を受け取る。EOF/エラーなら null。
/// 受信は毎回先頭 index の小バッファへ（refTo は index 0 専用。オフセット読み込みは避ける）。
@OptIn(ExperimentalForeignApi::class)
private fun readRequestLine(fd: Int): String? {
    val text = receiveUntilBodyEnd(fd) ?: return null
    return text.lineSequence().firstOrNull()
}

/// CRLF CRLF まで（または EOF/上限まで）受信して文字列で返す。0 バイトなら null。
@OptIn(ExperimentalForeignApi::class)
private fun receiveUntilBodyEnd(fd: Int): String? {
    val chunk = ByteArray(1024)
    val sb = StringBuilder()
    while (sb.length < 8192) {
        val n = recv(fd, chunk.refTo(0), chunk.size.convert(), 0)
        if (n <= 0) break
        sb.append(chunk.decodeToString(0, n.toInt(), throwOnInvalidSequence = false))
        if (sb.contains("\r\n\r\n")) break
    }
    if (sb.isEmpty()) return null
    return sb.toString()
}

/// serve モード: 外部 curl 検査用に accept ループ（SIGTERM で殺されるまで）。
@OptIn(ExperimentalForeignApi::class)
private fun serveForever(port: Int) {
    val listener = newListener(port)
    if (listener < 0) {
        println("$TAG serve FAIL: listener creation errno=${posixErrno()}")
        fflush(null)
        exitProcess(1)
    }
    println("$TAG serve LISTENING port=$port pid=${platform.posix.getpid()}")
    fflush(null)
    var served = 0
    while (true) {
        val client = accept(listener, null, null)
        if (client < 0) {
            println("$TAG serve accept error errno=${posixErrno()}")
            fflush(null)
            continue
        }
        armNoSigpipe(client)
        val line = readRequestLine(client)
        if (line != null) {
            val sent = respondEcho(client, line)
            served += 1
            println("$TAG serve REQ#$served \"$line\" -> 200 sent=$sent bytes")
            fflush(null)
        }
        close(client)
    }
}

/// in-process self-check: 同じポートへ自分自身が接続し、200 とエコー本文を確認する。
/// 単一スレッド決定的経路（connect は listen キューで完了 → accept で相手側が取る）。
@OptIn(ExperimentalForeignApi::class)
private fun selfCheck(port: Int): Boolean {
    val listener = newListener(port)
    if (listener < 0) {
        println("$TAG selfcheck: listener FAIL errno=${posixErrno()}")
        return false
    }
    armNoSigpipe(listener)
    val client = socket(AF_INET, SOCK_STREAM, 0)
    if (client < 0) return false
    // 応答待ちハング防止の受信タイムアウト 3s。
    memScoped {
        val tv = alloc<timeval>()
        tv.tv_sec = 3
        tv.tv_usec = 0
        setsockopt(client, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
    }
    val connected = memScoped {
        val addr = alloc<sockaddr_in>()
        addr.sin_len = sizeOf<sockaddr_in>().toUByte()
        addr.sin_family = AF_INET.convert()
        addr.sin_port = htons16(port)
        addr.sin_addr.s_addr = 0x0100007Fu
        connect(client, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert())
    }
    if (connected != 0) {
        println("$TAG selfcheck: connect FAIL errno=${posixErrno()}")
        return false
    }
    val request = "GET /echo?q=1 HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
    val reqBytes = request.encodeToByteArray()
    send(client, reqBytes.refTo(0), reqBytes.size.convert(), 0)

    val serverSide = accept(listener, null, null)
    if (serverSide < 0) {
        println("$TAG selfcheck: accept FAIL errno=${posixErrno()}")
        return false
    }
    armNoSigpipe(serverSide)
    val requestLine = readRequestLine(serverSide)
    if (requestLine == null) {
        println("$TAG selfcheck: request line read FAIL")
        close(serverSide); close(client); close(listener)
        return false
    }
    println("$TAG selfcheck: server got request line \"$requestLine\"")
    val sent = respondEcho(serverSide, requestLine)
    println("$TAG selfcheck: server sent response ($sent bytes)")
    close(serverSide)

    // クライアント側で応答全文を読む（Connection: close で EOF）。
    val response = receiveUntilBodyEnd(client) ?: ""
    val total = response.encodeToByteArray().size
    close(client)
    close(listener)
    println("$TAG selfcheck: client received ${total}bytes <<")
    print(response)
    println(">>")
    val statusOk = response.startsWith("HTTP/1.1 200")
    val echoOk = response.contains("request: GET /echo?q=1 HTTP/1.1")
    val closeOk = response.contains("Connection: close")
    println("$TAG selfcheck: status200=$statusOk echo=$echoOk connectionClose=$closeOk")
    return statusOk && echoOk && closeOk
}

/// errno の読み出し（マクロアクセスアスコープ経由の property。K/N は `platform.posix.errno` で読める）。
private fun posixErrno(): Int = errno

/// `htons` 相当（16bit バイトスワップ）。macOS の `htons` はマクロで platform.posix に生成されないため自前。
/// 本機は little-endian（arm64）なのでネットワークバイトオーダ（big-endian）へは単なる入替。
private fun htons16(host: Int): UShort =
    (((host and 0xff) shl 8) or ((host ushr 8) and 0xff)).toUShort()
