import Foundation
import Network
import KonpeToolsCore

/// ルーティングと API ハンドラ。LT-System `apps/server/src/app.ts` の 1:1 ポート。
/// **不一致はすべて 404 同型**（403/401 は「セッションが存在する」を漏らす — kb-presentation §1）。
/// 全ハンドラはサーバのシリアルキュー上で実行される。
extension PresentationServer {
    // MARK: - 入口

    func handle(_ request: HTTPRequest, _ conn: NWConnection) {
        let reply = route(request)
        write(reply, to: conn, request: request)
    }

    /// レート制限の既定値（env で変更可。TS と同じ「空値は既定」の読み方）
    static let ratePerMin: Int = { Int(ProcessInfo.processInfo.environment["RATE_LIMIT_PER_MIN"] ?? "") ?? 10 }()
    /// 字幕は 1/4 秒おき。投稿と同じ 10/分では即詰みなので別バケット（キーに ":sub" を付ける）
    static let subtitleRatePerMin: Int = { Int(ProcessInfo.processInfo.environment["SUBTITLE_RATE_PER_MIN"] ?? "") ?? 240 }()

    private func route(_ req: HTTPRequest) -> HTTPReply {
        let method = req.method == "HEAD" ? "GET" : req.method // HEAD は「ヘッダだけ」 同じルートで打つ
        let parts = req.path.split(separator: "/").map(String.init)

        switch parts.first {
        case "healthz" where parts.count == 1 && method == "GET":
            return text("ok konpetools (swift)\n")
        case "robots.txt" where parts.count == 1 && method == "GET":
            return text("User-agent: *\nDisallow: /\n")
        case "api" where parts.count >= 2:
            return api(req, method, parts)
        case "assets" where method == "GET":
            return staticAsset(parts)
        default:
            return pageOrAsset(req, method, parts)
        }
    }

    // MARK: - 3 画面（ページ）

    /// /p/<t> /m/<t> /d/<t> /h/<t> /d /h。それ以外は 404 同型（トップに導線を作らない）
    private func pageOrAsset(_ req: HTTPRequest, _ method: String, _ parts: [String]) -> HTTPReply {
        guard method == "GET" else { return notFoundReply() }
        switch parts.first {
        case "p" where parts.count == 2:
            return require(req, [.participant], allowQuery: false, token: parts[1]) { _ in indexPage() }
        case "m" where parts.count == 2:
            return require(req, [.mic], allowQuery: false, token: parts[1]) { _ in indexPage() }
        case "d" where parts.count == 2:
            // 開いた瞬間に Cookie へ昇格して URL からトークンを消す（画面共有・スクショ事故防止）
            return require(req, [.display], allowQuery: false, token: parts[1]) { _ in promote("rt_d", parts[1], to: "/d") }
        case "h" where parts.count == 2:
            return require(req, [.host], allowQuery: false, token: parts[1]) { _ in promote("rt_h", parts[1], to: "/h") }
        case "d" where parts.count == 1:
            return require(req, [.display], allowQuery: false, token: nil) { _ in indexPage() }
        case "h" where parts.count == 1:
            return require(req, [.host], allowQuery: false, token: nil) { _ in indexPage() }
        default:
            return notFoundReply()
        }
    }

    // MARK: - API

    private func api(_ req: HTTPRequest, _ method: String, _ parts: [String]) -> HTTPReply {
        // /api/<領域>/<...>
        let seg = Array(parts.dropFirst()) // parts[0] == "api"
        switch seg.first {
        case "p": return participantAPI(req, method, seg)
        case "m": return micAPI(req, method, seg)
        case "d": return displayAPI(req, method, seg)
        case "h": return hostAPI(req, method, seg)
        default: return notFoundReply()
        }
    }

    private func participantAPI(_ req: HTTPRequest, _ method: String, _ seg: [String]) -> HTTPReply {
        // /api/p/:token/(comments|questions|onair)
        guard seg.count == 3, let token = seg[safe: 1] else { return notFoundReply() }
        return require(req, [.participant], allowQuery: false, token: token) { _ in
            switch (method, seg[2]) {
            case ("POST", "comments"): return self.postItem(.comment, req)
            case ("POST", "questions"): return self.postItem(.question, req)
            case ("GET", "onair"): return self.json(PresentationJSONEncode.encode(self.state.padState())) // 今なにについて書けばいいかだけ
            default: return self.notFoundReply()
            }
        }
    }

    private func micAPI(_ req: HTTPRequest, _ method: String, _ seg: [String]) -> HTTPReply {
        guard method == "POST", seg == ["m", "subtitle"] else { return notFoundReply() }
        return require(req, [.mic], allowQuery: false, token: nil) { _ in self.postSubtitle(req) }
    }

    private func displayAPI(_ req: HTTPRequest, _ method: String, _ seg: [String]) -> HTTPReply {
        switch seg {
        case ["d", "state"] where method == "GET":
            return require(req, [.display], allowQuery: false, token: nil) { _ in self.json(PresentationJSONEncode.encode(self.state.displayState())) }
        case ["d", "events"] where method == "GET":
            // EventSource はヘッダを付けられないので配信エンドポイントだけ `?t=` を認める
            return require(req, [.display], allowQuery: true, token: nil) { role in self.sseReply(role) }
        case ["d", "qr.svg"] where method == "GET":
            // `<img>` はヘッダを付けられないので `?t=` を認める
            return require(req, [.display], allowQuery: true, token: nil) { _ in self.qrReply(req) }
        case ["d", "share", "signal"] where method == "POST":
            return require(req, [.display], allowQuery: false, token: nil) { _ in self.shareSignal(req, from: .display) }
        case ["d", "share", "report"] where method == "POST":
            return require(req, [.display], allowQuery: false, token: nil) { _ in self.shareReport(req) }
        default:
            return notFoundReply()
        }
    }

    private func hostAPI(_ req: HTTPRequest, _ method: String, _ seg: [String]) -> HTTPReply {
        // 可変セグメント（トピック / 質問 ID）を含むルートは先行 guard で解決する。
        // このツールチェーン（Swift 6.4.4）は配列リテラル pattern の `_`/`let` 束縛を
        // 構文エラーにする（`case ["h","topics",_]` が不可 — 実測。doc/kb-swift64.md）
        if seg.count == 3, seg[1] == "topics", method == "PATCH" || method == "DELETE" {
            let id = seg[2]
            if method == "PATCH" {
                return require(req, [.host], allowQuery: false, token: nil) { _ in self.patchTopic(req, id) }
            }
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.or404(self.state.deleteTopic(id)) }
        }
        if seg.count == 4, seg[1] == "questions", seg[3] == "to-topic", method == "POST" {
            let id = seg[2]
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.questionToTopic(id) }
        }
        switch seg {
        case ["h", "state"] where method == "GET":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.json(PresentationJSONEncode.encode(self.state.hostState())) }
        case ["h", "events"] where method == "GET":
            return require(req, [.host], allowQuery: true, token: nil) { role in self.sseReply(role) }
        case ["h", "urls"] where method == "GET":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.json(PresentationJSONEncode.encode(self.urlsOf(req))) }
        case ["h", "qr.svg"] where method == "GET":
            // 司会用に QR を新設: /api/d/qr.svg を引くと司会が上映トークンを持つことになり認可の分離が崩れる
            return require(req, [.host], allowQuery: true, token: nil) { _ in self.qrReply(req) }
        case ["h", "topics"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.postTopic(req) }
        case ["h", "onair"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.postOnair(req) }
        case ["h", "control"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.postControl(req) }
        case ["h", "theme"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.postTheme(req) }
        case ["h", "idle-note"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.postIdleNote(req) }
        case ["h", "export"] where method == "GET":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.exportReply() }
        case ["h", "share", "start"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.shareStart(req) }
        case ["h", "share", "signal"] where method == "POST":
            return require(req, [.host], allowQuery: false, token: nil) { _ in self.shareSignal(req, from: .host) }
        case ["h", "share", "stop"] where method == "POST":
            // やめては冪等（司会タブが落ちた後の整理でも 200）。off を止められるのは司会だけ
            return require(req, [.host], allowQuery: false, token: nil) { _ in
                self.json(#"{"ok":true,"share":\#(PresentationJSONEncode.encode(self.state.stopShare()))}"#)
            }
        default:
            return notFoundReply()
        }
    }

    // MARK: - 認可（不一致は全部 404 同型）

    /// Cookie に昇格するのは display / host のみ。参加者とマイクは URL トークンのまま
    private static let cookieName: [PresentationRole: String] = [.display: "rt_d", .host: "rt_h"]

    /// TS `roleFromRequest` の 1:1: Cookie → x-rt-token / (?t=) → path のトークン
    private func role(from req: HTTPRequest, roles: [PresentationRole], allowQuery: Bool, pathToken: String?) -> PresentationRole? {
        for role in roles {
            if role == .participant || role == .mic { continue }
            if let name = Self.cookieName[role], let value = cookieValue(req, name), roleOf(value) == role {
                return role // 昇格済み Cookie を優先
            }
        }
        let direct = req.header("x-rt-token") ?? (allowQuery ? req.queryValue("t") : nil)
        if let role = roleOf(direct), roles.contains(role) { return role }
        if let role = roleOf(pathToken), roles.contains(role) { return role }
        return nil
    }

    /// トークン → ロール。4 ロール全部と突き合わせ、形（22 字 base64url）で先に落とす
    private func roleOf(_ token: String?) -> PresentationRole? {
        guard PresentationRandom.isTokenShape(token), let token else { return nil }
        let t = state.session.tokens
        if Self.constantTimeEquals(token, t.p) { return .participant }
        if Self.constantTimeEquals(token, t.d) { return .display }
        if Self.constantTimeEquals(token, t.h) { return .host }
        if Self.constantTimeEquals(token, t.m) { return .mic }
        return nil
    }

    /// 長さ違いは情報にならないので先に弾き、同長は差分を集積して比較（タイミング側 leak を増やさない）
    private static func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let x = Array(a.utf8), y = Array(b.utf8)
        guard x.count == y.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<x.count { diff |= x[i] ^ y[i] }
        return diff == 0
    }

    private func cookieValue(_ req: HTTPRequest, _ name: String) -> String? {
        guard let header = req.header("cookie") else { return nil }
        for pair in header.components(separatedBy: ";") {
            let kv = pair.trimmingCharacters(in: .whitespaces).split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
            if kv.count == 2, kv[0] == name { return kv[1] }
        }
        return nil
    }

    /// 認可のゲート。`on` は認可済みロールを受けるハンドラ
    private func require(_ req: HTTPRequest, _ roles: [PresentationRole], allowQuery: Bool, token: String?, on: (PresentationRole) -> HTTPReply) -> HTTPReply {
        guard let role = role(from: req, roles: roles, allowQuery: allowQuery, pathToken: token) else { return notFoundReply() }
        return on(role)
    }

    // MARK: - 応答の定型（同じ文言とステータスを 1 箇所に寄せる。P11-9 と同じ形の事故防止）

    func json(_ body: String, status: Int = 200) -> HTTPReply {
        HTTPReply(status, [("content-type", "application/json")], .data(Data(body.utf8)))
    }

    private func text(_ body: String) -> HTTPReply {
        HTTPReply(200, [("content-type", "text/plain; charset=UTF-8")], .data(Data(body.utf8)))
    }

    /// 404 同型の**唯一の出所**（static。`serveFile` など静的文脈からも呼ぶ）。
    /// 文言・ステータスはセッション存在漏洩防御と検査の byte 契約なので増やさない
    private static func notFound() -> HTTPReply {
        HTTPReply(404, [("content-type", "text/plain; charset=UTF-8")], .data(Data("このページはありません\n".utf8)))
    }

    private func notFoundReply() -> HTTPReply { Self.notFound() }

    private func badJson() -> HTTPReply { ng("JSON で送って") }
    private func ng(_ message: String) -> HTTPReply { json(#"{"error":\#(PresentationJSONEncode.string(message))}"#, status: 422) }

    /// 成功時 `{"ok":true}`、失敗時 404 `{error}`（or404 の then 無し）
    private func or404(_ result: PresentationValidated<Bool>) -> HTTPReply {
        switch result {
        case .ok: return json(#"{"ok":true}"#)
        case .ng(let message): return json(#"{"error":\#(PresentationJSONEncode.string(message))}"#, status: 404)
        }
    }

    /// JSON ボディを読み、object でなければ nil（TS readJson）。上限超過も nil
    private func readJSON(_ req: HTTPRequest, max: Int) -> [String: PresentationJSON]? {
        if (Int(req.header("content-length") ?? "") ?? 0) > max { return nil }
        guard case .object(let obj)? = PresentationJSON.parse(req.body) else { return nil }
        return obj
    }

    // MARK: - 参加者

    private func postItem(_ kind: PresentationItemKind, _ req: HTTPRequest) -> HTTPReply {
        if rateLimited(clientIP(req), cap: Self.ratePerMin) { return json(#"{"error":"少し置いてからどうぞ"}"#, status: 429) }
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        let textResult = kind == .comment
            ? PresentationValidate.comment(body["text"])
            : PresentationValidate.question(body["text"])
        guard case .ok(let text) = textResult else {
            if case .ng(let e) = textResult { return ng(e) }
            return badJson()
        }
        // 検証は 1 回だけ呼ぶ（結果を保持して分岐。以前は同じ呼出を 2 回書いていた）
        let nicknameResult = PresentationValidate.nickname(body["nickname"])
        guard case .ok(let nickname) = nicknameResult else {
            if case .ng(let e) = nicknameResult { return ng(e) }
            return badJson()
        }
        let item = state.addItem(kind: kind, text: text, nickname: nickname)
        return json(#"{"ok":true,"id":\#(PresentationJSONEncode.string(item.id))}"#, status: 201)
    }

    // MARK: - マイク（字幕・P22）

    /// サーバは字幕を**状態として持たない**。relay で上映へ流すだけ（ring/snapshot/export に出ない）
    private func postSubtitle(_ req: HTTPRequest) -> HTTPReply {
        if rateLimited(clientIP(req) + ":sub", cap: Self.subtitleRatePerMin) {
            return json(#"{"error":"少し置いてからどうぞ"}"#, status: 429)
        }
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        let subtitleResult = PresentationValidate.subtitle(body["text"])
        guard case .ok(let text) = subtitleResult else {
            if case .ng(let e) = subtitleResult { return ng(e) }
            return badJson()
        }
        // 司会が字幕をとめているあいだは中継しない。マイクには 200（認識は走り続ける。届かないだけ）
        if !state.session.control.subtitles { return json(#"{"ok":true,"relayed":false}"#) }
        let isFinal = body["final"] == .bool(true)
        let payload = PresentationJSON.object([
            "text": .string(text),
            "final": .bool(isFinal),
        ])
        state.relay(event: PresentationEvent.subtitle, data: payload)
        return json(#"{"ok":true,"relayed":true}"#)
    }

    // MARK: - URL / QR

    /// QR に載る base。`--resume` でも「その回の base」が入っている。空のときだけリクエストの origin に落ちる
    private func baseUrlOf(_ req: HTTPRequest) -> String {
        if !state.session.baseUrl.isEmpty { return state.session.baseUrl }
        if let host = req.header("host"), !host.isEmpty { return "http://\(host)" }
        return "http://localhost:\(port)"
    }

    /// 司会が URL を配るための射影（P10/P18）。`local` はこの Mac で開く用。QR と配る URL は base 版のまま
    private func urlsOf(_ req: HTTPRequest) -> PresentationURLs {
        let base = baseUrlOf(req)
        let t = state.session.tokens
        return PresentationURLs(
            base: base,
            local: "http://127.0.0.1:\(port)",
            participant: "\(base)/p/\(t.p)",
            display: "\(base)/d/\(t.d)",
            host: "\(base)/h/\(t.h)",
            mic: "\(base)/m/\(t.m)"
        )
    }

    /// QR はサーバが SVG で生成する（フロントに QR ライブラリを入れない — band 制限）
    private func qrReply(_ req: HTTPRequest) -> HTTPReply {
        guard let svg = PresentationQR.svg(text: urlsOf(req).participant) else {
            return json(#"{"error":"QR を生成できない"}"#, status: 501)
        }
        return HTTPReply(200, [("content-type", "image/svg+xml"), ("cache-control", "no-store")], .data(Data(svg.utf8)))
    }

    // MARK: - 司会: 議題 / onair

    private func postTopic(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        let titleResult = PresentationValidate.topicTitle(body["title"])
        guard case .ok(let title) = titleResult else {
            if case .ng(let e) = titleResult { return ng(e) }
            return badJson()
        }
        // TS の `body.detail ?? ""`: 省略も null も空文字
        let detailSource: PresentationJSON? = body["detail"] == nil || body["detail"] == .null ? .string("") : body["detail"]
        let detailResult = PresentationValidate.topicDetail(detailSource)
        guard case .ok(let detail) = detailResult else {
            if case .ng(let e) = detailResult { return ng(e) }
            return badJson()
        }
        return json(PresentationJSONEncode.encode(state.addTopic(title, detail)), status: 201)
    }

    private func patchTopic(_ req: HTTPRequest, _ id: String) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        var patch = PresentationTopicPatch()
        // TS と同じ「キーが存在したら validate」。null の title は必須項目なので 422 になる
        if let value = body["title"] {
            switch PresentationValidate.topicTitle(value) {
            case .ok(let title): patch.title = title
            case .ng(let e): return ng(e)
            }
        }
        if let value = body["detail"] {
            switch PresentationValidate.topicDetail(value) {
            case .ok(let detail): patch.detail = detail
            case .ng(let e): return ng(e)
            }
        }
        return or404(state.patchTopic(id, patch))
    }

    private func postOnair(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        if body["kind"] == .null {
            state.setOnair(nil) // 待機に戻す
            return json(#"{"ok":true}"#)
        }
        guard case .string(let kind)? = body["kind"], let onairKind = PresentationOnairKind(rawValue: kind) else {
            return ng("kind は topic / question / toc / null")
        }
        // 目次は 1 件を指さない。`id` は形だけ（onairView が toc 一覧に解決する）
        if onairKind == .toc { return or404(state.setOnair(.init(kind: .toc, id: "toc"))) }
        guard case .string(let id)? = body["id"] else { return ng("id が要る") }
        return or404(state.setOnair(.init(kind: onairKind, id: id)))
    }

    private func questionToTopic(_ id: String) -> HTTPReply {
        switch state.questionToTopic(id) {
        case .ok(let topic): return json(PresentationJSONEncode.encode(topic), status: 201)
        case .ng(let message): return json(#"{"error":\#(PresentationJSONEncode.string(message))}"#, status: 404)
        }
    }

    private func postControl(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        if case .bool(let paused)? = body["paused"] { return json(PresentationJSONEncode.encode(state.setPaused(paused))) }
        if case .bool(let on)? = body["subtitles"] { return json(PresentationJSONEncode.encode(state.setSubtitles(on))) }
        if case .bool(let on)? = body["clap"] {
            // 押しっぱなしの更新 ping（1 秒ごと）は同じ値で飛んでくる。setClap は変化したときだけ配信
            state.touchClap()
            return json(PresentationJSONEncode.encode(state.setClap(on)))
        }
        if case .string(let id)? = body["hide"] {
            state.hideItem(id)
            return json(#"{"ok":true}"#)
        }
        if body["clear"] == .bool(true) {
            state.clearScreen()
            return json(#"{"ok":true}"#)
        }
        return ng("paused / clap / hide / clear のいずれか")
    }

    private func postTheme(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        guard let theme = body["theme"]?.themeValue else { return ng("theme は dark / light") }
        return json(#"{"theme":\#(PresentationJSONEncode.encode(state.setTheme(theme)))}"#)
    }

    private func postIdleNote(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        let noteResult = PresentationValidate.idleNote(body["note"])
        guard case .ok(let note) = noteResult else {
            if case .ng(let e) = noteResult { return ng(e) }
            return badJson()
        }
        return json(#"{"idleNote":\#(PresentationJSONEncode.string(state.setIdleNote(note)))}"#)
    }

    /// 唯一の保存。これで議事録を落とす（`JSON.stringify(…, null, 2)` と同じ 2 空格インデント）
    private func exportReply() -> HTTPReply {
        let stamp = Self.exportStamp()
        let pretty = PresentationJSONEncode.pretty(state.autosaveJSON())
        return HTTPReply(200, [
            ("content-type", "application/json; charset=utf-8"),
            ("content-disposition", "attachment; filename=\"lt-system-\(stamp).json\""),
        ], .data(Data(pretty.utf8)))
    }

    /// ISO 日付の `:` を抜きミリ秒を落としたもの（TS と同じファイル名規則）
    static func exportStamp(_ date: Date = Date()) -> String {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd'T'HH-mm-ss'Z'"
        f.timeZone = TimeZone(identifier: "UTC")
        return f.string(from: date)
    }

    // MARK: - 画面共有（司会 ⇄ 上映のリレー。映像は WebRTC 直結で、ここを流れるのは SDP/candidate だけ）

    /// 相手を叩く経路なので body の `to` は信用しない。司会→上映 / 上映→司会の 2 本に固定
    private func peerOf(_ role: PresentationRole) -> String { role == .host ? "display" : "host" }

    // 通す signal 種別は Core 既定値 `presentationShareSignalTypes`（Models）が唯一の出所。
    // 以前は同じ 4 種セットが API 側に private で二重定義されていた（Core 側は参照ゼロだった）

    private func shareStart(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        guard case .string(let kind)? = body["kind"], kind == "screen" || kind == "camera" else {
            return ng("kind は screen / camera")
        }
        let current = state.session.share.state
        let busy = current == .connecting || current == .live
        // 二重押し（誤タップ）は今の共有を守って断る。司会タブをリロードした後の再接続だけ resume を認める
        if busy, body["resume"] != .bool(true) {
            return json(#"{"error":"共有中です。やめてからもう一度","share":\#(PresentationJSONEncode.encode(state.session.share))}"#, status: 409)
        }
        let share = state.setShare(.init(state: .connecting, kind: PresentationShareKind(rawValue: kind), label: PresentationValidate.label(body["label"])))
        return json(#"{"ok":true,"share":\#(PresentationJSONEncode.encode(share))}"#)
    }

    private func shareSignal(_ req: HTTPRequest, from: PresentationRole) -> HTTPReply {
        guard let body = readJSON(req, max: Self.shareMaxBody) else { return ng("signal が不正") }
        let type: String
        if case .string(let t)? = body["type"] { type = t } else { type = "" }
        guard presentationShareSignalTypes.contains(type), body["to"] == .string(peerOf(from)) else { return ng("signal が不正") }
        state.touchShare() // 生きていれば証拠になる。状態は変えない（高頻度を ring に載せない）
        // 中身は見ない。sdp/candidate は**存在するキーだけ**透過する（TS の undefined は JSON.stringify で落ちる）
        var payload: [String: PresentationJSON] = ["from": .string(from.rawValue), "type": .string(type)]
        if let sdp = body["sdp"] { payload["sdp"] = sdp }
        if let candidate = body["candidate"] { payload["candidate"] = candidate }
        state.relay(event: PresentationEvent.signal, data: .object(payload))
        return json(#"{"ok":true}"#)
    }

    /// 上映からの報告。**初フレームが出たときだけ live**（黒枠で嘘を作らない）。error も上映が出す
    private func shareReport(_ req: HTTPRequest) -> HTTPReply {
        guard let body = readJSON(req, max: Self.maxBody) else { return badJson() }
        guard case .string(let raw)? = body["state"], raw == "live" || raw == "error" else {
            return ng("state は live / error")
        }
        // 司会が既にやめた後の報告は捨てる（live 扱いにすると黒枠が残り続ける）
        if state.session.share.state == .off { return json(#"{"error":"共有は始まっていない"}"#, status: 409) }
        let share = state.setShare(.init(state: PresentationShareState(rawValue: raw)))
        return json(#"{"ok":true,"share":\#(PresentationJSONEncode.encode(share))}"#)
    }

    // MARK: - SSE

    private func sseReply(_ role: PresentationRole) -> HTTPReply {
        // 圧縮しない（gzip が小さなフレームを溜めて弾幕を止める）。x-accel-buffering は逆プロキシ対策
        HTTPReply(200, [
            ("content-type", "text/event-stream; charset=utf-8"),
            ("cache-control", "no-cache, no-transform"),
            ("x-accel-buffering", "no"),
        ], .sse(role: role))
    }

    // MARK: - 静的アセット

    /// `Resources/PresentationWeb/`（folder reference で .app に入る）から配る。
    /// 名前固定ビルド（STABLE_ASSET_NAMES）なので長期キャッシュは張らない（no-cache）
    private func staticAsset(_ parts: [String]) -> HTTPReply {
        let webRoot = Bundle.main.resourceURL?.appendingPathComponent("PresentationWeb", isDirectory: true)
        return Self.serveFile(parts: parts, subpath: "assets", webRoot: webRoot)
    }

    private func indexPage() -> HTTPReply {
        guard let root = Bundle.main.resourceURL?.appendingPathComponent("PresentationWeb", isDirectory: true) else {
            return Self.missingBuild()
        }
        guard let data = try? Data(contentsOf: root.appendingPathComponent("index.html")) else {
            return Self.missingBuild()
        }
        return HTTPReply(200, [("content-type", "text/html; charset=utf-8")], .data(data))
    }

    private static func missingBuild() -> HTTPReply {
        let path = Bundle.main.resourceURL?.appendingPathComponent("PresentationWeb/index.html").path ?? "PresentationWeb/index.html"
        return HTTPReply(501, [("content-type", "text/plain; charset=UTF-8")], .data(Data("ビルドが見つからない（\(path)）\n".utf8)))
    }

    /// assets/<file> を安全に解決して返す（`..` の脱出を弾く）。content-type は拡張子から
    private static func serveFile(parts: [String], subpath: String, webRoot: URL?) -> HTTPReply {
        let relative = parts.dropFirst()
        guard !relative.isEmpty, relative.allSatisfy({ $0 != "." && $0 != ".." && !$0.hasPrefix("/") }) else {
            return notFound()
        }
        guard let root = webRoot else { return missingBuild() }
        let url = relative.reduce(root.appendingPathComponent(subpath)) { $0.appendingPathComponent($1) }
        // 解決後のパスが PresentationWeb の配下であることを確認（名前に `..` を含むファイルの保険）
        guard url.path.hasPrefix(root.path + "/"), let data = try? Data(contentsOf: url) else {
            return notFound()
        }
        return HTTPReply(200, [
            ("content-type", contentType(for: url.pathExtension)),
            ("cache-control", "no-cache"),
        ], .data(data))
    }

    private static func contentType(for ext: String) -> String {
        switch ext.lowercased() {
        case "html": return "text/html; charset=utf-8"
        case "js", "mjs": return "text/javascript; charset=utf-8"
        case "css": return "text/css; charset=utf-8"
        case "svg": return "image/svg+xml"
        case "png": return "image/png"
        case "jpg", "jpeg": return "image/jpeg"
        case "ico": return "image/x-icon"
        case "json": return "application/json; charset=utf-8"
        case "woff2": return "font/woff2"
        default: return "application/octet-stream"
        }
    }

    /// `/d/<t>` → Cookie 昇格 + /d へ 302。http で運用するので Secure は付けない
    /// （付けるなら https のときだけ。付け忘れより付け間違いの方が事故る）
    private func promote(_ cookie: String, _ token: String, to location: String) -> HTTPReply {
        HTTPReply(302, [
            ("location", location),
            ("set-cookie", "\(cookie)=\(token); Path=/; HttpOnly; SameSite=Lax"),
        ], .data(Data()))
    }
}

/// `seg[safe: 1]` 的な境界安全の添字（ルート分岐の読みやすさ用）
private extension Array {
    subscript(safe index: Int) -> Element? { indices.contains(index) ? self[index] : nil }
}
