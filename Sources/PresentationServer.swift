import Foundation
import Network
import Compression
import KonpeToolsCore

/// プレゼンツール（LT 座談会）の HTTP サーバ本体（P23 §2 / plan-presentation-server.md P-C）。
///
/// Network.framework の NWListener + 自作 HTTP/1.1。**keep-alive なしの connection: close**
/// （1 接続 1 リクエスト。SSE だけ開きっぱなし）。全状態アクセスを単一のシリアルキューに寄せる
/// （PresentationState はスレッドセーフではないため。ここがサーバ側の唯一のスレッド境界）。
/// LSUIElement アプリの中で動くが、このファイルは AppKit を import しない（ヘッドレス `--lt-serve` でも動く）。
final class PresentationServer {
    // MARK: - HTTP の最小表現

    /// 解析済みリクエスト。ヘッダ名は小文字化して保持（HTTP/1.1 は大小無視）
    struct HTTPRequest {
        let method: String
        let path: String
        let query: [String: String]
        let headers: [String: String]
        let body: Data
        let peerIP: String

        func header(_ name: String) -> String? { headers[name.lowercased()] }
        func queryValue(_ name: String) -> String? { query[name] }
    }

    /// 応答本体。`.sse` は接続を開いたまま購読登録する
    enum ReplyBody {
        case data(Data)
        case sse(role: PresentationRole)
    }

    struct HTTPReply {
        var status: Int = 200
        var headers: [(String, String)] = []
        var body: ReplyBody = .data(Data())

        init(_ status: Int = 200, _ headers: [(String, String)] = [], _ body: ReplyBody = .data(Data())) {
            self.status = status
            self.headers = headers
            self.body = body
        }
    }

    // MARK: - 定数

    /// 本文上限（TS MAX_BODY）。JSON で送って、になる前に切る
    static let maxBody = 4096
    /// SDP は 5〜8KB 級。共有経路だけ大きい（TS SHARE_MAX_BODY）
    static let shareMaxBody = 32_768
    /// ヘッダブロックの上限（これ以内に \r\n\r\n が来なければ不正接続として切る）
    private static let maxHead = 16_384

    // MARK: - 状態

    let state: PresentationState
    let port: UInt16
    /// 全リクエスト処理・SSE 送信・タイマーがこの 1 本（PresentationState の直列所有）
    let queue = DispatchQueue(label: "app.konpeto.konpetools.lt.http")

    private var listener: NWListener?
    private var sseClients: [UUID: SSEClient] = [:]
    private var unsubscribeState: (() -> Void)?
    private var timers: [DispatchSourceTimer] = []
    /// レート制限バケット（TS の Map と同じ「直近 60 秒」方式）
    private var rateHits: [String: [Int]] = [:]

    private struct SSEClient {
        let role: PresentationRole
        let conn: NWConnection
    }

    /// SSE の heartbeat。**必ず event で**送る（`: hb` コメント行にすると EventSource が無視して
    /// ブラウザ側 watchdog が誤発火する — kb-presentation §2）
    private static let heartbeatBytes = Data("event: \(PresentationEvent.heartbeat)\ndata: {}\n\n".utf8)

    /// listen 失敗（`NWListener` の `.failed`）の通知。**server.queue 上で呼ばれる** —
    /// 受け手はブロックせず、UI 操作なら自前でメインへ投げる（レビュー#3:
    /// `NWListener(using:on:)` はバインド失敗を throw しない。失敗はここに非同期で着くため、
    /// `do/catch` 側のエラー文は実質死んでいて「動いていないのに稼働中」表示が残った）
    var onListenFailure: ((String) -> Void)?

    init(port: UInt16, state: PresentationState) {
        self.port = port
        self.state = state
    }

    // MARK: - 起動 / 停止

    /// bind 失敗を同期で知らせるための初回状態受け渡し箱（R8）。
    /// `.failed` の書き込みは server.queue、読み取りは semaphore の happens-after 保証後（main）
    private final class InitialBindError: @unchecked Sendable {
        var value: NWError?
    }

    func start() throws {
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        guard let nwPort = NWEndpoint.Port(rawValue: port) else { throw NWError.posix(.EINVAL) }
        let listener = try NWListener(using: params, on: nwPort)
        listener.newConnectionHandler = { [weak self] conn in self?.begin(conn) }
        // **bind 失敗の同期化**（R8・実測バグ「1 回ポート競合すると以後の起動が silent no-op」の根治）。
        // NWListener はバインド失敗を throw せず `.failed` を非同期に寄越すだけなので、旧実装では
        // start() が成功を返した直後に callback 代入より先へ `.failed` が走ると握りつぶされ、
        // 死んだサーバが running のまま残留した。ここで初回状態イベント（ready/waiting/failed）を
        // 有界（2s）で待ち、failed なら rollback して throw する。EADDRINUSE は実測 ~100ms で着く
        let firstState = DispatchSemaphore(value: 0)
        let bindError = InitialBindError()
        listener.stateUpdateHandler = { [weak self] state in
            switch state {
            case .failed(let error):
                FileHandle.standardError.write(Data("listen 失敗: \(error)\n".utf8))
                // ヘッドレス（--lt-serve）でも stderr は出す。GUI 側はコールバックで受取って停止する。
                // 開始途中の早い `.failed` もここに走るが、受け手（Runtime）は `server === srv` ガードで
                // 無視する — 同期 throw 側が必ず拾うので取りこぼしはない（R8）
                bindError.value = error
                firstState.signal()
                self?.onListenFailure?(String(describing: error))
            case .ready, .waiting:
                // waiting は framework がリトライする一時待機（失敗ではない）。後の failed は保険が拾う
                firstState.signal()
            default: break
            }
        }
        queue.sync {
            listener.start(queue: queue)
            self.listener = listener
            // 配信の扇出は 1 箇所だけ（TS の onFrame 購読と同じ位置）
            unsubscribeState = state.onFrame { [weak self] frame in self?.broadcast(frame) }
            startTimers()
        }
        // メインから queue を塞がずに初回状態だけを待つ（queue.sync は戻っている。イベントは queue 配信）
        if firstState.wait(timeout: .now() + 2) == .success, let error = bindError.value {
            stop() // タイマー・購読・listener を半途のまま残さない
            throw error
        }
    }

    func stop() {
        // 後始末も queue 上で。メインが sseClients を反復中に heartbeat（queue）が removeValue する
        // と COW Dictionary 同時変更になる（レビュー#4）。queue は有界処理しか走らないので同期待ちしても詰まらない
        queue.sync {
            unsubscribeState?()
            unsubscribeState = nil
            for timer in timers { timer.cancel() }
            timers.removeAll()
            for client in sseClients.values { client.conn.cancel() }
            sseClients.removeAll()
            listener?.cancel()
            listener = nil
        }
    }

    /// メインからの**有界な読み取り**用（autosave の文字列化・メニュー表示の URL など）。
    /// state / sseClients の所有者は server.queue なので、読むのも queue に寄せる（レビュー#4）。
    /// queue 上の処理はすべて有界（メイン待ちなし）だが、重い処理をここで待たせないこと
    func snapshotSync<T>(_ block: () -> T) -> T {
        queue.sync(execute: block)
    }

    /// heartbeat 20 秒 / 拍手 lease 見張り 1 秒 / 共有 connecting 見張り 5 秒（TS main.ts と同じ周期）。
    /// すべてサーバのシリアルキューで発火させる（PresentationState と sseClients の単一所有者原則）
    private func startTimers() {
        timers.append(Self.every(20_000, on: queue) { [weak self] in
            guard let self else { return }
            for (id, client) in self.sseClients {
                self.send(Data(Self.heartbeatBytes), to: client.conn) { [weak self] ok in
                    if !ok { self?.sseClients.removeValue(forKey: id) }
                }
            }
        })
        timers.append(Self.every(1_000, on: queue) { [weak self] in
            guard let self else { return }
            if self.state.clapStale() { self.state.setClap(false) } // 司会タブが死んでも「8」を残さない
        })
        timers.append(Self.every(5_000, on: queue) { [weak self] in
            guard let self else { return }
            if self.state.shareStale() { self.state.setShare(.init(state: .error)) } // connecting の取りこぼし
        })
    }

    private static func every(_ ms: Int, on queue: DispatchQueue, _ fn: @escaping () -> Void) -> DispatchSourceTimer {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + .milliseconds(ms), repeating: .milliseconds(ms))
        timer.setEventHandler { fn() }
        timer.resume()
        return timer
    }

    // MARK: - 接続の読み取り（1 接続 1 リクエスト）

    private func begin(_ conn: NWConnection) {
        conn.start(queue: queue)
        receive(conn, buffer: Data())
    }

    private func receive(_ conn: NWConnection, buffer: Data) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [weak self] data, _, isComplete, error in
            guard let self else { conn.cancel(); return }
            if error != nil { conn.cancel(); return }
            var buf = buffer
            if let data { buf.append(data) }
            switch Self.parseRequest(buf, peerIP: Self.peerIP(conn)) {
            case .request(let req):
                self.handle(req, conn)
                return
            case .malformed:
                // プロトコル違反（不正な Content-Length）は 400 + 即切断。
                // 読み足しても永遠に成立しないので読み続けるとハングする（レビュー#1）
                Self.reject(conn, status: 400, reason: "Bad Request")
                return
            case .needMore:
                break
            }
            if isComplete || buf.count > Self.maxHead + Self.shareMaxBody { conn.cancel(); return }
            self.receive(conn, buffer: buf)
        }
    }

    /// プロトコル違反の切断応答。write() は HTTPRequest を要するので生バイトで 1 発送って閉じる
    private static func reject(_ conn: NWConnection, status: Int, reason: String) {
        let head = "HTTP/1.1 \(status) \(reason)\r\ncontent-length: 0\r\nconnection: close\r\n\r\n"
        conn.send(content: Data(head.utf8), completion: .contentProcessed { _ in conn.cancel() })
    }

    /// パース結果。`.needMore` は読み足し、`.malformed` はプロトコル違反（400 で切る）
    private enum Parsed {
        case request(HTTPRequest)
        case needMore
        case malformed
    }

    /// バッファから 1 リクエストを解析し終えていれば `.request`。ヘッダ/本文が未完なら `.needMore`
    /// （読み足す）。Content-Length が負・非数・上限超は `.malformed`（レビュー#1: この値で本文
    /// スライスまで進むと `subdata` の不正 Range か加算 overflow で**プロセスごと落ちる**。
    /// 認可前の 1 パケットで司会マシンを落とせる remote crash）
    private static func parseRequest(_ buf: Data, peerIP: String) -> Parsed {
        guard let headEnd = rangeOfHeadEnd(buf) else {
            return .needMore // ヘッダ未完（上限超過は呼び出し側で切る）
        }
        let headData = buf.subdata(in: 0..<headEnd.lowerBound)
        guard let headText = String(data: headData, encoding: .utf8) else { return .malformed }
        let lines = headText.components(separatedBy: "\r\n")
        guard let requestLine = lines.first else { return .malformed }
        let parts = requestLine.split(separator: " ", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count >= 2 else { return .malformed }
        let method = String(parts[0])
        let target = String(parts[1])

        var headers: [String: String] = [:]
        for line in lines.dropFirst() {
            if line.isEmpty { break }
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[line.startIndex..<colon].trimmingCharacters(in: .whitespaces).lowercased()
            let value = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
            headers[name] = value
        }

        // Content-Length は**本文スライス前に**検証（0 以上・サーバが受け付ける最大本文まで。
        // それ超は readJSON の max チェックまで生きてしまうのでここで切る）
        var contentLength = 0
        if let raw = headers["content-length"] {
            guard let cl = Int(raw), cl >= 0, cl <= shareMaxBody else { return .malformed }
            contentLength = cl
        }
        let bodyStart = headEnd.upperBound
        guard buf.count >= bodyStart + contentLength else { return .needMore } // 本文未完
        let body = buf.subdata(in: bodyStart..<(bodyStart + contentLength))

        var path = target
        var query: [String: String] = [:]
        if let q = target.firstIndex(of: "?") {
            path = String(target[target.startIndex..<q])
            for pair in target[target.index(after: q)...].split(separator: "&") {
                let kv = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
                if let first = kv.first { query[first] = kv.count > 1 ? kv[1] : "" }
            }
        }
        return .request(HTTPRequest(
            method: method.uppercased(),
            path: String(path.removingPercentEncoding ?? path),
            query: query, headers: headers, body: body, peerIP: peerIP
        ))
    }

    private static func rangeOfHeadEnd(_ data: Data) -> Range<Data.Index>? {
        data.range(of: Data("\r\n\r\n".utf8))
    }

    /// リモート IP 文字列。loopback 判定と X-Forwarded-For 信頼判定に使う。
    /// `NWEndpoint.Host` は enum（.ipv4/.ipv6/.name）で `.ip` pattern は無い（この SDK で実測）
    private static func peerIP(_ conn: NWConnection) -> String {
        guard case .hostPort(let host, _) = conn.endpoint else { return "unknown" }
        switch host {
        case .ipv4(let address): return address.debugDescription
        case .ipv6(let address): return address.debugDescription
        case .name(let n, _): return n
        }
    }

    // MARK: - 応答書き出し

    /// ヘッダを書いて本文を書く（`.sse` なら購読登録して開いたままにする）。ルーティング側（PresentationAPI.swift）から呼ぶ
    func write(_ reply: HTTPReply, to conn: NWConnection, request: HTTPRequest) {
        var headers = reply.headers
        headers.append(("x-robots-tag", "noindex, nofollow")) // 全応答。*.ts.net は機械探索の対象
        headers.append(("connection", "close"))

        switch reply.body {
        case .sse(let role):
            // SSE は非圧縮（gzip がフレームを溜めて弾幕を止めるのを防ぐ）。content-length も付けない
            var head = statusLine(reply.status)
            for (k, v) in headers { head += "\(k): \(v)\r\n" }
            head += "\r\n"
            conn.send(content: Data(head.utf8), completion: .contentProcessed { _ in })
            openSSE(role: role, request: request, conn: conn)
        case .data(let body):
            var payload = body
            var extra: [(String, String)] = []
            // 圧縮: JS バンドル 237KB→約75KB / snapshot 400KB 級に効く。SSE は上で弾いたのでここは非 SSE のみ。
            // **圧縮で膨らむなら無圧縮のまま**出す（生データに gzip ヘッダを被せるのは違反。
            // 小さいレスポンスはほぼ膨らむ — check-start の ZlibError で実測）
            if !payload.isEmpty, request.header("accept-encoding")?.contains("gzip") == true,
               let zipped = Self.gzipIfSmaller(payload) {
                payload = zipped
                extra.append(("content-encoding", "gzip"))
            }
            headers.append(("content-length", String(payload.count)))
            headers.append(contentsOf: extra)
            var head = statusLine(reply.status)
            for (k, v) in headers { head += "\(k): \(v)\r\n" }
            head += "\r\n"
            var out = Data(head.utf8)
            if request.method != "HEAD" { out.append(payload) } // HEAD はヘッダだけ
            conn.send(content: out, completion: .contentProcessed { [weak self] _ in
                // connection: close — この SDK の contentProcessed は「系に渡った」時点。
                // 即 cancel だと送信バッファが捨てられる恐れがあるので EOF を待つ
                self?.closeAfterReply(conn)
            })
        }
    }

    /// 送信後の後始末。`connection: close` を見た相手はソケットを閉じるので、
    /// その EOF を拾ってから cancel するのがいちばん素直な閉め方。開きっぱなしの相手には 2 秒で切る
    private func closeAfterReply(_ conn: NWConnection) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] _, _, isComplete, error in
            if isComplete || error != nil { conn.cancel(); return }
            guard let self else { conn.cancel(); return }
            self.queue.asyncAfter(deadline: .now() + 2) { conn.cancel() } // 返事を送り続ける相手への保険
            self.closeAfterReply(conn)
        }
    }

    private func statusLine(_ status: Int) -> String {
        let reason: String
        switch status {
        case 200: reason = "OK"
        case 201: reason = "Created"
        case 302: reason = "Found"
        case 404: reason = "Not Found"
        case 409: reason = "Conflict"
        case 422: reason = "Unprocessable Entity"
        case 429: reason = "Too Many Requests"
        case 501: reason = "Not Implemented"
        default: reason = ""
        }
        return "HTTP/1.1 \(status) \(reason)\r\n"
    }

    // MARK: - gzip（HTTP Content-Encoding: gzip）

    /// Apple Compression の ZLIB は raw deflate を出すので、gzip コンテナ（10 バイトヘッダ +
    /// deflate + CRC32 + 元サイズ）を自前で被せる。CRC32 も自前（zlib をリンクしない — D-1 系の方針）
    /// 圧縮して、**元のほうが小さいなら nil**（呼ぶ側はヘッダを付けない判断に使う）
    static func gzipIfSmaller(_ data: Data) -> Data? {
        guard let zipped = gzip(data) else { return nil }
        return zipped.count < data.count ? zipped : nil
    }

    /// gzip 化。内部圧縮に失敗したら nil（**生データに gzip ヘッダを被せるのは違反**。
    /// 小さい応答で gzip を強制するとブラウザ/Zig クライアントが ZlibError で死ぬ — check-start 実測）
    static func gzip(_ data: Data) -> Data? {
        guard let deflated = deflateRaw(data) else { return nil }
        var out = Data([0x1f, 0x8b, 0x08, 0x00, 0, 0, 0, 0, 0x00, 0xff]) // magic / gzip / フラグなし / OS=unknown
        out.append(deflated)
        var crc = Self.crc32(data)
        out.append(Data(bytes: &crc, count: 4)) // リトルエンディアン（macOS は LE）
        var size = UInt32(truncatingIfNeeded: data.count)
        out.append(Data(bytes: &size, count: 4))
        return out
    }

    /// 原生 `Compression.OutputFilter` を使う。**この SDK の C stream API
    /// （compression_stream_process）は init は通るのに process が即 -1 で死ぬ**（実測。kb-swift64 §6）。
    /// `.zlib` は zlib ヘッダ無しの **raw deflate** を出す（= gzip コンテナにそのまま積める）
    private static func deflateRaw(_ data: Data) -> Data? {
        guard !data.isEmpty else { return nil }
        var out = Data()
        do {
            let filter = try Compression.OutputFilter(.compress, using: .zlib, writingTo: { chunk in
                if let chunk { out.append(chunk) }
            })
            try filter.write(data)
            try filter.finalize()
        } catch { return nil }
        return out
    }

    private static let crcTable: [UInt32] = (0..<256).map { i in
        var c = UInt32(i)
        for _ in 0..<8 { c = (c & 1) == 1 ? 0xedb8_8320 ^ (c >> 1) : c >> 1 }
        return c
    }

    static func crc32(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xffff_ffff
        for byte in data { crc = crcTable[Int((crc ^ UInt32(byte)) & 0xff)] ^ (crc >> 8) }
        return crc ^ 0xffff_ffff
    }

    // MARK: - レート制限（投稿のみ。TS と同じ「直近 60 秒」）

    /// 戻り true で 429。`ip` に `":sub"` を足すと字幕別バケット
    func rateLimited(_ ip: String, cap: Int) -> Bool {
        let nowMs = state.now()
        var recent = (rateHits[ip] ?? []).filter { nowMs - $0 < 60_000 }
        if recent.count >= cap {
            rateHits[ip] = recent
            return true
        }
        recent.append(nowMs)
        rateHits[ip] = recent
        if rateHits.count > 2000 {
            for (key, times) in rateHits where times.allSatisfy({ nowMs - $0 >= 60_000 }) { rateHits.removeValue(forKey: key) }
        }
        return false
    }

    /// クライアント IP。loopback / Tailscale CGNAT（100.64.0.0/10）からの X-Forwarded-For を信頼する
    /// （Funnel 経由だと socket は手元 tailscaled になり XFF が唯一の手がかり — kb-presentation §2）
    func clientIP(_ request: HTTPRequest) -> String {
        let socket = request.peerIP
        let trusted = Self.isLoopback(socket) || Self.isTailscaleCGNAT(socket)
        if let xff = request.header("x-forwarded-for"), trusted || socket == "unknown" {
            let first = xff.split(separator: ",").first.map { $0.trimmingCharacters(in: .whitespaces) } ?? ""
            return first.isEmpty ? "unknown" : first
        }
        return socket
    }

    private static func isLoopback(_ ip: String) -> Bool {
        ip == "127.0.0.1" || ip == "::1" || ip.hasPrefix("::ffff:127.") || ip.hasPrefix("127.")
    }

    /// 100.64.0.0/10
    private static func isTailscaleCGNAT(_ ip: String) -> Bool {
        let parts = ip.split(separator: ".")
        guard parts.count == 4, let second = Int(parts[1]), ip.hasPrefix("100.") else { return false }
        return (64...127).contains(second)
    }

    // MARK: - SSE

    private func openSSE(role: PresentationRole, request: HTTPRequest, conn: NWConnection) {
        let id = UUID()
        let client = SSEClient(role: role, conn: conn)
        sseClients[id] = client
        conn.stateUpdateHandler = { [weak self] status in
            switch status {
            // 相手が消った / 待ち受けに落ちた。放置すると死んだ購読に書き続けて溜まる
            case .failed, .cancelled, .waiting: self?.sseClients.removeValue(forKey: id)
            default: break
            }
        }
        // `last-event-id` ヘッダ（EventSource 自動）または `?since=`（curl 検査用）
        let raw = request.header("last-event-id") ?? request.queryValue("since")
        let since = raw.flatMap { Int($0) } // 小数/非数（TS の NaN/1.5 相当）は snapshot 行き
        let replay = since.flatMap { state.framesSince($0) }
        if let replay {
            for frame in replay where Self.delivers(role, frame) { send(Self.frameBytes(frame), to: conn, completion: nil) }
        } else {
            // 初フレームは常に snapshot。過去コメントを再流ししない（F5 直後の弾幕嵐を防ぐ）
            let snapshot = PresentationFrame(
                seq: state.session.seq,
                event: PresentationEvent.snapshot,
                data: role == .host ? .hostState(state.hostState()) : .displayState(state.displayState())
            )
            send(Self.frameBytes(snapshot), to: conn, completion: nil)
        }
    }

    /// SSE フレーム 1 個のバイト列。**seq 0（中継）は `id:` を出さない**（last-event-id を汚さない）
    static func frameBytes(_ frame: PresentationFrame) -> Data {
        let id = frame.seq != 0 ? "id: \(frame.seq)\n" : ""
        return Data("\(id)event: \(frame.event)\ndata: \(String(decoding: frame.data.value(), as: UTF8.self))\n\n".utf8)
    }

    /// 配信範囲の唯一の関門（TS `delivers()` の 1:1）
    static func delivers(_ role: PresentationRole, _ frame: PresentationFrame) -> Bool {
        switch frame.event {
        case PresentationEvent.subtitle:
            return role == .display // 字幕は上映だけ。司会は上映を見られる / マイクに SSE は無い
        case PresentationEvent.share:
            return role != .participant // 参加者 30 台に 2Mbps を撒かないのが生命線
        case PresentationEvent.signal:
            // 相手側にだけ流す。自分から出た SDP を自分に戻すと band とブラウザが無駄をする
            guard role != .participant, case .json(.object(let o)) = frame.data, case .string(let from)? = o["from"] else { return false }
            return from != role.rawValue
        default:
            if role != .display { return true }
            if frame.event == PresentationEvent.topics { return false }
            if frame.event == PresentationEvent.item, case .item(let item) = frame.data { return item.kind == .comment }
            return true
        }
    }

    private func broadcast(_ frame: PresentationFrame) {
        guard !sseClients.isEmpty else { return }
        let bytes = Self.frameBytes(frame)
        for (id, client) in sseClients where Self.delivers(client.role, frame) {
            send(bytes, to: client.conn) { [weak self] ok in
                if !ok { self?.sseClients.removeValue(forKey: id) } // 切断済み。放置すると 2 時間で溜まる
            }
        }
    }

    private func send(_ data: Data, to conn: NWConnection, completion: ((Bool) -> Void)?) {
        conn.send(content: data, completion: .contentProcessed { error in
            // error なしで届けば生存。落ちていれば呼び出し側で購読を外す
            completion?(error == nil)
        })
    }
}
