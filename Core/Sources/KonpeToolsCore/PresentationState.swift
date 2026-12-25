import Foundation

// LT-System `apps/server/src/state.ts` の 1:1 移植。インメモリ状態が唯一の真実。
// **状態の直接書き換えは禁止**：変更は下のメソッドだけを通す（配信イベント生成を 1 箇所に寄せるため）。
// TS はモジュールレベルのシングルトンだったが、Swift ではシェル側が所有する**インスタンス**にする
// （ライフサイクル管理とテスト決定性ののため。関数名は TS のまま = 仕様。P23 §1.3）。
//
// スレッド安全は担保しない。シェル側は直列のシリアルキュー（SSE 同期送信の制約）からだけ触る。

/// `setShare` の patch。TS の `Partial<Share>` 対応で、`kind` は 3 状態必要:
/// `nil` = 未指定（変えない）/ `.some(nil)` = 明示的 null（stop が使う）/ `.some(kind)` = 設定
public struct PresentationSharePatch: Sendable {
    public var state: PresentationShareState?
    public var kind: PresentationShareKind??
    public var label: String?

    public init(state: PresentationShareState? = nil, kind: PresentationShareKind?? = nil, label: String? = nil) {
        self.state = state
        self.kind = kind
        self.label = label
    }
}

/// `patchTopic` の patch。未指定フィールドは変えない
public struct PresentationTopicPatch: Sendable {
    public var title: String?
    public var detail: String?

    public init(title: String? = nil, detail: String? = nil) {
        self.title = title
        self.detail = detail
    }
}

/// 座談会 1 回の状態機械。TS state.ts のエクスポート関数がそのままメソッド名になっている
public final class PresentationState {
    // --- 定数（TS 名 → Swift 名。散在リテラルにしない）---

    /// ring buffer 件数（TS `RING`）。前提は「上映 1 + 司会 1」の 2 接続
    public static let ring = 300
    /// 自動保存の間隔（TS `EXPORT_EVERY_MS`）
    public static let exportEveryMs = 60_000
    /// 司会 snapshot の items 窓（TS `HOST_WINDOW`。「一覧 DOM 上限 500 件」と同じ値）
    public static let hostWindow = 500
    /// 拍手の押しっぱなし証明の期限（TS `CLAP_LEASE_MS`）。司会は 1 秒ごと ping
    public static let clapLeaseMs = 4_000
    /// connecting の取りこぼし検知（TS `SHARE_CONNECT_TIMEOUT_MS`）。**60 秒**で厳密 `>`
    public static let shareConnectTimeoutMs = 60_000

    /// システム時計の基準実装（ミリ秒 epoch）。既定注入点を 1 本に束ねる（以前は同じ無名
    /// クロージャがプロパティ既定値と convenience init の 2 箇所に書き写されていた）
    static func systemNow() -> Int { Int(Date().timeIntervalSince1970 * 1000) }

    /// `Date.now()` の注入点（ミリ秒 epoch）。テストで時計を固定する
    public var now: () -> Int = PresentationState.systemNow
    /// トークン生成の注入点（`fromSnapshot` の `m` 再生成と `createSession` が使う）
    public var makeToken: () -> String = PresentationRandom.newToken

    /// 唯一の真実。直接書き換え禁止（読み取り専用で公開）
    public private(set) var session: PresentationSession

    /// 配信フレームの ring buffer（`framesSince` の再生元）
    private var log: [PresentationFrame] = []
    /// SSE サブスクライバ。TS の `Set` と違い挿入順は保たない（購読者に順序依存の契約はない）
    private var listeners: [UUID: (PresentationFrame) -> Void] = [:]
    /// 拍手 lease の最終更新。状態ではないので `session` にも snapshot にも載せない
    private var clapAt = 0

    /// 新規セッションで起こす（TS のモジュール初期化 `session = createSession(baseUrl)` 相当）
    public convenience init(baseUrl: String) {
        self.init(session: Self.createSession(baseUrl: baseUrl, now: Self.systemNow, makeToken: PresentationRandom.newToken))
    }

    /// 既存セッション（resume など）から起こす。ring は空 = 接続時必ず snapshot から組み直す
    public init(session: PresentationSession) {
        self.session = session
    }

    /// 新規セッション生成（TS `createSession`）。`m` はマイク画面（P22）。QR には載せない
    public static func createSession(baseUrl: String, now: () -> Int, makeToken: () -> String) -> PresentationSession {
        PresentationSession(
            tokens: PresentationTokens(p: makeToken(), d: makeToken(), h: makeToken(), m: makeToken()),
            baseUrl: baseUrl,
            startedAt: now(),
            seq: 0,
            topics: [],
            items: [],
            onair: nil,
            control: PresentationControl(paused: false, clap: false, subtitles: true),
            share: .off,
            theme: presentationDefaultTheme,
            idleNote: presentationDefaultIdleNote
        )
    }

    /// セッション差し替え。ring を空にする（TS `setSession`。差し替え前のフレームが混ざらない）
    public func setSession(_ next: PresentationSession) {
        session = next
        log.removeAll()
    }

    /// base だけを差し替える（funnel 開閉で配る URL がその場で変わるため）。
    /// フレームは出さない — base は画面の描画状態ではなく、各画面が次回 fetch / モーダル再表示で
    /// 新しい値を読む。URL が変わったので司会は QR を**見せ直す**運用（開会直前に撮ってもらう前提）
    public func setBaseUrl(_ url: String) {
        session.baseUrl = url
    }

    // --- 配信 ---------------------------------------------------------------

    /// フレーム購読。返り値を呼ぶと解除（TS `onFrame` の `off`）
    public func onFrame(_ fn: @escaping (PresentationFrame) -> Void) -> () -> Void {
        let id = UUID()
        listeners[id] = fn
        return { [weak self] in self?.listeners.removeValue(forKey: id) }
    }

    /// seq を進めて ring に積み、購読者へ配る
    @discardableResult
    private func emit(event: String, data: PresentationFrameData) -> PresentationFrame {
        session.seq += 1
        let frame = PresentationFrame(seq: session.seq, event: event, data: data)
        log.append(frame)
        if log.count > Self.ring { log.removeFirst() } // 1 件ずつなので O(n) shift は無視できる（TS と同じ判断）
        for fn in Array(listeners.values) { fn(frame) } // values のまま回すと配信中の解除で辞書が変わりうるのでスナップショット
        return frame
    }

    /// ring buffer を**通さない**中継フレーム（共有 signal・字幕専用）。
    /// `seq: 0` なので SSE の `id:` が付かず last-event-id が汚れない
    public func relay(event: String, data: PresentationJSON) {
        let frame = PresentationFrame(seq: 0, event: event, data: .json(data))
        for fn in Array(listeners.values) { fn(frame) }
    }

    /// `last-event-id` からの再生。nil = snapshot で作り直す（ring を割れた・未来・不正値）。
    /// 空配列は「受け取り済み」（nil とは意味が違う）。整数以外はシェル側のルートで弾く（TS の Number.isInteger 相当）
    public func framesSince(_ since: Int) -> [PresentationFrame]? {
        guard let oldest = log.first?.seq else { return nil }
        if since < oldest - 1 || since > session.seq { return nil }
        return log.filter { $0.seq > since }
    }

    // --- 射影 ---------------------------------------------------------------

    /// 上映画面のタイトル領域。サーバが解決して渡すのでクライアントは引かない（TS `onairView`）
    public func onairView() -> PresentationOnairView {
        guard let onair = session.onair else { return .waiting }
        // 目次: タイトルはなく「目次」badge + 一覧そのもの。detail も出さない（出典名を客席に映さない）
        if onair.kind == .toc {
            return PresentationOnairView(kind: onair.kind, id: onair.id, title: nil, detail: "", toc: session.topics.map(\.title))
        }
        if onair.kind == .topic {
            let topic = session.topics.first { $0.id == onair.id }
            return PresentationOnairView(kind: onair.kind, id: onair.id, title: topic?.title, detail: topic?.detail ?? "")
        }
        // 質問は本文が大タイトル。補足は空（出典名をでっかく映すのは避けたい）
        let question = session.items.first { $0.id == onair.id }
        return PresentationOnairView(kind: onair.kind, id: onair.id, title: question?.text, detail: "")
    }

    /// 上映に渡すのはこれだけ。コメント全件をトークン 1 個で scrape させない
    public func displayState() -> PresentationDisplayState {
        PresentationDisplayState(seq: session.seq, onair: onairView(), control: session.control, share: session.share, theme: session.theme, idleNote: session.idleNote)
    }

    /// 司会向け = 上映射影 + 議題一覧 + items 新しい `hostWindow` 件（全件が必要なときは export）
    public func hostState() -> PresentationHostState {
        PresentationHostState(
            seq: session.seq, onair: onairView(), control: session.control, share: session.share,
            theme: session.theme, idleNote: session.idleNote,
            topics: session.topics, items: Array(session.items.suffix(Self.hostWindow))
        )
    }

    /// 参加者向け。**`theme` を意図的に載せない** — 客席のスマホは自分の端末が真実（P20）
    public func padState() -> PresentationPadState {
        PresentationPadState(seq: session.seq, onair: onairView())
    }

    // --- 投稿・議題 ---------------------------------------------------------

    /// 投稿 1 件。**投稿の seq と配信フレームの seq は常に一致する**（since 再生の前提）
    @discardableResult
    public func addItem(kind: PresentationItemKind, text: String, nickname: String) -> PresentationItem {
        let item = PresentationItem(
            id: PresentationRandom.newId(prefix: kind == .comment ? "c" : "q"),
            seq: session.seq + 1, kind: kind, text: text, nickname: nickname, createdAt: now()
        )
        session.items.append(item) // 全件保持（2 時間で数百件）。1 万件超えたら古いものから落とす（TS と同じ先送り）
        _ = emit(event: PresentationEvent.item, data: .item(item))
        return item
    }

    /// 議題一覧の変化を配る唯一の出口。**目次を上映中なら `onair` も打ち直す**
    /// （上映は `topics` を受け取らないので、散らすと「追加した瞬間に目次が古いまま」が別々に起きる）
    private func emitTopics() {
        _ = emit(event: PresentationEvent.topics, data: .topics(session.topics))
        if session.onair?.kind == .toc {
            _ = emit(event: PresentationEvent.onair, data: .onair(onairView()))
        }
    }

    @discardableResult
    public func addTopic(_ title: String, _ detail: String) -> PresentationTopic {
        let topic = PresentationTopic(id: PresentationRandom.newId(prefix: "t"), title: title, detail: detail, createdAt: now())
        session.topics.append(topic)
        emitTopics()
        return topic
    }

    public func patchTopic(_ id: String, _ patch: PresentationTopicPatch) -> PresentationValidated<Bool> {
        guard let index = session.topics.firstIndex(where: { $0.id == id }) else { return .ng("議題が見つからない") }
        if let title = patch.title { session.topics[index].title = title }
        if let detail = patch.detail { session.topics[index].detail = detail }
        emitTopics()
        return .ok(true)
    }

    public func deleteTopic(_ id: String) -> PresentationValidated<Bool> {
        let before = session.topics.count
        session.topics.removeAll { $0.id == id }
        if session.topics.count == before { return .ng("議題が見つからない") }
        if session.onair?.kind == .topic, session.onair?.id == id {
            session.onair = nil // 上映中の議題を消したら待機状態に戻す（幽霊 onair を作らない）
            _ = emit(event: PresentationEvent.onair, data: .onair(onairView()))
        }
        emitTopics() // onair を先に打った後でも topics（TS の emitTopics 順序を維持）
        return .ok(true)
    }

    /// 上映する 1 件を選ぶ。`nil` で待機に戻す。質問は**実在する question のみ**（comment は弾く）
    public func setOnair(_ next: PresentationOnairRef?) -> PresentationValidated<Bool> {
        // 目次は特定の 1 件を指さない（`id` は照合しない）。その他は実在するものしか上映できない
        if let next, next.kind != .toc {
            let exists = next.kind == .topic
                ? session.topics.contains { $0.id == next.id }
                : session.items.contains { $0.id == next.id && $0.kind == .question }
            if !exists { return .ng("上映対象が見つからない") }
        }
        session.onair = next
        _ = emit(event: PresentationEvent.onair, data: .onair(onairView()))
        return .ok(true)
    }

    /// 質問を議題リストに登録してそのまま上映する（任意操作）。
    /// **質問は消さない／隠さない**（記録は消さない。実測: state.test は questions の残存を暗黙に許容）
    public func questionToTopic(_ questionId: String) -> PresentationValidated<PresentationTopic> {
        guard let question = session.items.first(where: { $0.id == questionId && $0.kind == .question }) else {
            return .ng("質問が見つからない")
        }
        let topic = addTopic(question.text, question.nickname.isEmpty ? "" : "出典: \(question.nickname)")
        session.onair = PresentationOnairRef(kind: .topic, id: topic.id)
        _ = emit(event: PresentationEvent.onair, data: .onair(onairView()))
        return .ok(topic)
    }

    /// 上映から 1 件消す。**記録は消さない**（司会一覧と export には `hidden` として残る）。
    /// 見つからなくても `hide` は配信する（実測: TS は item 検索に関係なく emit する）
    public func hideItem(_ id: String) {
        if let index = session.items.firstIndex(where: { $0.id == id }) {
            session.items[index].hidden = true
        }
        _ = emit(event: PresentationEvent.hide, data: .hide(id: id))
    }

    /// 飛んでいる弾幕を全部消す。記録（items）にも onair にも**触れない**
    /// （実測: state.ts は emit のみ。待機戻しはしない）
    public func clearScreen() {
        _ = emit(event: PresentationEvent.clear, data: .clear)
    }

    // --- control / 背景 / 注記 ---------------------------------------------

    /// ⏸。**同じ値でも毎回配信する**（実測: TS に change guard は無い。clap を消さないよう control は merge）
    @discardableResult
    public func setPaused(_ paused: Bool) -> PresentationControl {
        session.control.paused = paused
        _ = emit(event: PresentationEvent.control, data: .control(session.control))
        return session.control
    }

    /// 字幕の総スイッチ（P22）。**変化したときだけ**配信
    @discardableResult
    public func setSubtitles(_ on: Bool) -> PresentationControl {
        if session.control.subtitles == on { return session.control }
        session.control.subtitles = on
        _ = emit(event: PresentationEvent.control, data: .control(session.control))
        return session.control
    }

    /// 背景。**司会と上映が同じ 1 個に従う**のでここが唯一の出所。変化したときだけ配信
    @discardableResult
    public func setTheme(_ theme: PresentationTheme) -> PresentationTheme {
        if session.theme == theme { return session.theme }
        session.theme = theme
        _ = emit(event: PresentationEvent.theme, data: .theme(theme))
        return session.theme
    }

    /// 待機中の注記（P21）。背景と同じ作法
    @discardableResult
    public func setIdleNote(_ note: String) -> String {
        if session.idleNote == note { return session.idleNote }
        session.idleNote = note
        _ = emit(event: PresentationEvent.idleNote, data: .idleNote(note))
        return session.idleNote
    }

    // --- 拍手（P12）---------------------------------------------------------

    /// 拍手を付ける／外す。**変化したときだけ**配信（更新 ping で ring 300 が埋まらないため）。
    /// 付けたときだけ lease を更新（実測: TS も change の中だけで `clapAt = now`）
    @discardableResult
    public func setClap(_ on: Bool) -> PresentationControl {
        if session.control.clap == on { return session.control }
        session.control.clap = on
        clapAt = now()
        _ = emit(event: PresentationEvent.control, data: .control(session.control))
        return session.control
    }

    /// 押しっぱなしの延長。状態を変えないので配信しない
    public func touchClap() {
        if session.control.clap { clapAt = now() }
    }

    /// lease が切れたか。拍手していないとき・off は見張らない。境界ちょうどは **stale ではない**（`>`）
    public func clapStale(_ at: Int? = nil) -> Bool {
        session.control.clap && (at ?? now()) - clapAt > Self.clapLeaseMs
    }

    // --- 画面共有（P11）-----------------------------------------------------

    /// 共有状態を変える（TS `setShare`）。**patch merge + `updatedAt = now` 上書き**。ring に載る（低頻度）。
    /// 状態遷移の禁止（off への direct 設定など）はルートの仕事で、ここでは弾かない（実測: TS に guard なし）
    @discardableResult
    public func setShare(_ patch: PresentationSharePatch) -> PresentationShare {
        var share = session.share
        if let state = patch.state { share.state = state }
        if let kind = patch.kind { share.kind = kind } // `.some(nil)` で明示的 null
        if let label = patch.label { share.label = label }
        share.updatedAt = now() // patch に updatedAt があっても必ず上書き（TS の `{...share, ...patch, updatedAt: Date.now()}`）
        session.share = share
        _ = emit(event: PresentationEvent.share, data: .share(share))
        return share
    }

    /// 「やめて」（TS の `setShare({ ...offShare() })`）。冪等。updatedAt は now になる（0 ではない）
    @discardableResult
    public func stopShare() -> PresentationShare {
        setShare(PresentationSharePatch(state: .off, kind: .some(nil), label: ""))
    }

    /// signal が飛んできただけで watchdog を延命。状態は変えないので配信しない（高頻度）
    public func touchShare() {
        if session.share.state != .off { session.share.updatedAt = now() }
    }

    /// 取りこぼし検知。**connecting だけ**見る（live の見張りは上映側のメディア面）。境界ちょうどは stale ではない
    public func shareStale(_ at: Int? = nil) -> Bool {
        session.share.state == .connecting && (at ?? now()) - session.share.updatedAt > Self.shareConnectTimeoutMs
    }

    // --- 保存 / 復旧 --------------------------------------------------------

    /// 唯一の保存。共有と拍手は**必ず捨てる**（再開後に「共有中」「拍手中」の幽霊が出て誰も止められない）
    public func toSnapshot() -> PresentationSnapshot {
        var copy = session
        copy.control.clap = false
        copy.share = .off
        return PresentationSnapshot(exportedAt: now(), session: copy)
    }

    /// autosave.json / export に書き出す 1 行 JSON（TS の `JSON.stringify(toSnapshot())` と byte 一致）
    public func autosaveJSON() -> String { PresentationJSONEncode.encode(toSnapshot()) }

    /// autosave.json からセッションを復旧。**薄い検証だけ**して、壊れていれば nil
    /// （呼び出し側 = シェルが新規開始にフォールバックする）。TS `fromSnapshot` と同じ寄せ方:
    /// `m` が無ければ新しい 1 個 / 拍手・共有は必ず捨てる / subtitles 欠落は ON / theme 欠落は dark /
    /// idleNote 欠落・空は既定文面。**差異**: TS は items/topics の要素の型まで見ないが、
    /// Swift は型デコードに失敗したらファイルごと不正とする（壊れたファイルを握りつぶす方向が安全）
    public func fromSnapshot(_ raw: PresentationJSON?) -> PresentationSession? {
        guard case .object(let top)? = raw, case .object(let s)? = top["session"] else { return nil }
        guard let seq = s["seq"]?.intValue else { return nil }
        guard case .array? = s["topics"], case .array? = s["items"] else { return nil }
        guard case .object(let tokens)? = s["tokens"], let p = tokens["p"]?.stringValue else { return nil }

        guard let topics = Self.decode([PresentationTopic].self, s["topics"]),
              let items = Self.decode([PresentationItem].self, s["items"]) else { return nil }

        // `m` が無い時代の autosave も resume できること（無い/new 形式でなければ新しい 1 個）
        let m: String
        if case .string(let ms)? = tokens["m"], PresentationRandom.isTokenShape(ms) {
            m = ms
        } else {
            m = makeToken()
        }

        let controlJSON: [String: PresentationJSON]? = { if case .object(let c)? = s["control"] { return c }; return nil }()
        let control = PresentationControl(
            paused: controlJSON?["paused"] == .bool(true),
            clap: false, // 古い JSON を resume したときに「拍手中」の幽霊を出さない
            subtitles: controlJSON?["subtitles"] != .bool(false) // 無い時代の JSON は ON に寄せる
        )

        return PresentationSession(
            tokens: PresentationTokens(p: p, d: tokens["d"]?.stringValue ?? "", h: tokens["h"]?.stringValue ?? "", m: m),
            baseUrl: s["baseUrl"]?.stringValue ?? "",
            startedAt: s["startedAt"]?.intValue ?? now(),
            seq: seq,
            topics: topics,
            items: items,
            onair: Self.decode(PresentationOnairRef.self, s["onair"]), // null / 壊れは nil（待機中）
            control: control,
            share: .off, // 保存された共有は必ず捨てる
            theme: s["theme"]?.themeValue ?? presentationDefaultTheme,
            idleNote: (s["idleNote"]?.stringValue).flatMap { $0.isEmpty ? nil : $0 } ?? presentationDefaultIdleNote
        )
    }

    /// PresentationJSON のサブツリーを型へ（失敗 = nil。fromSnapshot の薄い検証の実体）
    private static func decode<T: Decodable>(_ type: T.Type, _ json: PresentationJSON?) -> T? {
        guard let json else { return nil }
        guard let data = try? JSONEncoder().encode(json) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }
}
