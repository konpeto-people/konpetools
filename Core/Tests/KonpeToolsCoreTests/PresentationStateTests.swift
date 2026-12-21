import XCTest

@testable import KonpeToolsCore

/// LT-System `apps/server/src/state.test.ts` の 1:1 ポート（bun test → XCTest）。
/// `fresh()` は setUp の `makeStore()` 相当。時計は `clock` を固定して決定的にする
/// （TS テストの「session.share.updatedAt を直接書き換える」は、注入した `now` 経由で同じ検証に寄せる。
/// 状態の直接書き換えを公開しないため）
final class PresentationStateTests: XCTestCase {
    private var store: PresentationState!
    private var clock: Int = 1_700_000_000_000

    /// TS `fresh()`。トークンは実 random（検査は形しか見ない）。時計はテスト変数 `clock` に従う
    private func fresh() {
        clock = 1_700_000_000_000
        store = PresentationState(session: PresentationState.createSession(
            baseUrl: "http://localhost:1", now: { 1_700_000_000_000 }, makeToken: PresentationRandom.newToken))
        store.now = { [weak self] in self?.clock ?? 0 }
        store.makeToken = PresentationRandom.newToken
    }

    override func setUp() {
        super.setUp()
        fresh()
    }

    // --- ヘルパー ---------------------------------------------------------

    private func events(_ frames: [PresentationFrame]?) -> [String] { frames?.map(\.event) ?? [] }

    /// Encodable を JSON オブジェクトのキー集合として返す（キーの有無・不在の検査用）
    private func keys(_ v: some Encodable) -> Set<String> {
        let data = try! JSONEncoder().encode(v)
        guard case .object(let o)? = PresentationJSON.parse(data) else { return [] }
        return Set(o.keys)
    }

    private func jsonString(_ v: some Encodable) -> String {
        String(decoding: try! JSONEncoder().encode(v), as: UTF8.self)
    }

    private func jsonValue(_ data: Data) -> PresentationJSON? { PresentationJSON.parse(data) }

    // --- seq ---------------------------------------------------------------

    func test投稿のseqと配信フレームのseqが常に一致する() {
        var seen: [PresentationFrame] = []
        let off = store.onFrame { seen.append($0) }
        let first = store.addItem(kind: .comment, text: "a", nickname: "")
        let second = store.addItem(kind: .comment, text: "b", nickname: "")
        _ = store.addTopic("t", "")
        off()
        XCTAssertEqual([first.seq, second.seq], [1, 2])
        XCTAssertEqual(seen.map(\.seq), [1, 2, 3])
        XCTAssertEqual(events(seen), [PresentationEvent.item, PresentationEvent.item, PresentationEvent.topics])
        XCTAssertEqual(store.session.seq, 3)
    }

    func testhideとclearは記録を消さずに配信だけする() {
        let item = store.addItem(kind: .comment, text: "消したい", nickname: "")
        store.hideItem(item.id)
        store.clearScreen()
        XCTAssertEqual(store.session.items.count, 1)
        XCTAssertEqual(store.session.items[0].hidden, true) // 記録は残す。司会一覧と export に見える
        XCTAssertEqual(Array(events(store.framesSince(0)).dropFirst()), [PresentationEvent.hide, PresentationEvent.clear])
    }

    // --- ring buffer -------------------------------------------------------

    func testringは300件まで保持し1件でも割れたらnull() {
        for i in 0...PresentationState.ring { _ = store.addItem(kind: .comment, text: "\(i)", nickname: "") } // RING+1 件
        XCTAssertEqual(store.session.seq, PresentationState.ring + 1)

        let replay = store.framesSince(1) // 2..RING+1 は揃っている
        XCTAssertEqual(replay?.count, PresentationState.ring)
        XCTAssertEqual(replay?.first?.seq, 2)
        XCTAssertEqual(replay?[PresentationState.ring - 1].seq, PresentationState.ring + 1)
        XCTAssertNil(store.framesSince(0)) // 1 件目を取りこぼしている → snapshot
    }

    func test受け取り済みは空未来はnull() {
        _ = store.addItem(kind: .comment, text: "1 件目", nickname: "")
        XCTAssertEqual(store.framesSince(1)?.count, 0) // 既に受け取り済み（nil ではなく空配列）
        XCTAssertEqual(store.framesSince(0)?.count, 1)
        XCTAssertNil(store.framesSince(store.session.seq + 1)) // 未来（クライアント時計が飛んだ等）
        // TS の `Number.isInteger` ガード（NaN / 1.5 → null）は Int が型で担保する。
        // 小数・非数の last-event-id はシェル側のルートで snapshot 扱いにする（check-api で検査）
    }

    // --- onair -------------------------------------------------------------

    func test存在しない議題や質問は上映できない() {
        if case .ok = store.setOnair(.init(kind: .topic, id: "t_nope")) { XCTFail("弾けるはず") }
        let comment = store.addItem(kind: .comment, text: "コメント", nickname: "")
        if case .ok = store.setOnair(.init(kind: .question, id: comment.id)) { XCTFail("質問しか上映できない") }
        XCTAssertNil(store.session.onair)
    }

    func test質問を上映するとタイトルに質問本文が乗る() {
        let question = store.addItem(kind: .question, text: "なぜ SSE なのか", nickname: "太郎")
        if case .ng(let e) = store.setOnair(.init(kind: .question, id: question.id)) { XCTFail(e) }
        XCTAssertEqual(store.displayState().onair,
                       PresentationOnairView(kind: .question, id: question.id, title: "なぜ SSE なのか", detail: ""))
    }

    func test議題の補足は上映へ伝わるし上映中の編集も即反映() {
        let topic = store.addTopic("第1議題", "前提の整理")
        _ = store.setOnair(.init(kind: .topic, id: topic.id))
        XCTAssertEqual(store.displayState().onair.detail, "前提の整理")
        _ = store.patchTopic(topic.id, .init(detail: ""))
        XCTAssertEqual(store.displayState().onair.detail, "") // 空なら上映では 1 行も場所を取らない
    }

    func test上映中の議題を消すと待機状態に戻る() {
        let topic = store.addTopic("第1議題", "")
        _ = store.setOnair(.init(kind: .topic, id: topic.id))
        if case .ng = store.deleteTopic(topic.id) { XCTFail("成功するはず") }
        XCTAssertNil(store.session.onair)
        XCTAssertNil(store.displayState().onair.title)
        if case .ok = store.deleteTopic(topic.id) { XCTFail("2 回目の削除は弾けるはず") }
    }

    func test質問を議題に登録してそのまま上映する() {
        let question = store.addItem(kind: .question, text: "記録はどうなるの", nickname: "花子")
        guard case .ok(let topic) = store.questionToTopic(question.id) else { return XCTFail("成功するはず") }
        XCTAssertEqual(topic.title, "記録はどうなるの") // 実測: 質問本文そのまま（最初の行だけには切らない）
        XCTAssertEqual(topic.detail, "出典: 花子")
        XCTAssertEqual(store.displayState().onair,
                       PresentationOnairView(kind: .topic, id: topic.id, title: "記録はどうなるの", detail: "出典: 花子"))
        if case .ok = store.questionToTopic("q_nope") { XCTFail("弾けるはず") }
    }

    func test目次を上映すると登録済み議題の一覧が配信へ出る() {
        let first = store.addTopic("第1議題", "内訳は内緒")
        _ = store.addTopic("第2議題", "")
        if case .ng = store.setOnair(.init(kind: .toc, id: "toc")) { XCTFail("目次の id は照合しない") }
        XCTAssertEqual(store.displayState().onair, PresentationOnairView(
            kind: .toc, id: "toc", title: nil, // 「目次」badge がタイトルを兼ねる
            detail: "", toc: ["第1議題", "第2議題"]))
        XCTAssertFalse(jsonString(store.displayState().onair).contains("内訳は内緒"))
        _ = store.deleteTopic(first.id)
        XCTAssertEqual(store.displayState().onair.toc, ["第2議題"])
    }

    func test目次を上映中に議題を変えるとonairで更新が伝わる() {
        _ = store.setOnair(.init(kind: .toc, id: "toc"))
        var seen: [String] = []
        let off = store.onFrame { seen.append($0.event) }
        let topic = store.addTopic("第1議題", "")
        _ = store.patchTopic(topic.id, .init(title: "第1議題直"))
        off()
        XCTAssertEqual(seen, [PresentationEvent.topics, PresentationEvent.onair, PresentationEvent.topics, PresentationEvent.onair])
        XCTAssertEqual(store.displayState().onair.toc, ["第1議題直"])
    }

    func test目次を上映していないとき射影にtocは無い() {
        _ = store.addTopic("極秘議題", "内訳")
        XCTAssertNil(store.displayState().onair.toc) // 議題一覧を配信から抜かせない
        XCTAssertNil(store.padState().onair.toc)
    }

    // --- 射影 ---------------------------------------------------------------

    func test上映にはonairとcontrolと共有状態と背景だけ() {
        _ = store.addTopic("極秘議題", "内訳")
        _ = store.addItem(kind: .comment, text: "コメント", nickname: "")
        XCTAssertEqual(keys(store.displayState()), ["control", "idleNote", "onair", "seq", "share", "theme"])
        XCTAssertFalse(jsonString(store.displayState()).contains("極秘議題"))
        XCTAssertEqual(keys(store.hostState()), ["control", "idleNote", "items", "onair", "seq", "share", "theme", "topics"])
        // ★参加者の射影に `theme` が無いこと = 客席は司会の背景に縛られず自分の端末が真実（P20）
        XCTAssertEqual(keys(store.padState()), ["onair", "seq"])
    }

    func test司会のsnapshotにはHOST_WINDOW件だけ載せる() {
        for i in 0...PresentationState.hostWindow { _ = store.addItem(kind: .comment, text: "\(i)", nickname: "") } // 501 件
        let view = store.hostState()
        XCTAssertEqual(view.items.count, PresentationState.hostWindow)
        XCTAssertEqual(view.items.first?.text, "1") // 古い方から落ちる（新しい方は全部残る）
        XCTAssertEqual(store.toSnapshot().session.items.count, PresentationState.hostWindow + 1) // export は全件
    }

    func testcontrolの変更は伝わる射影を書き換えても内部状態は変わらない() {
        _ = store.setPaused(true)
        var view = store.displayState()
        view.control.paused = false // Swift の値型コピー = TS の `{...}` 射影と同じ守り
        XCTAssertTrue(store.displayState().control.paused)
        let last = store.framesSince(0)!.last!
        XCTAssertEqual(last.seq, 1)
        XCTAssertEqual(last.event, PresentationEvent.control)
        XCTAssertEqual(String(decoding: last.data.value(), as: UTF8.self), #"{"paused":true,"clap":false,"subtitles":true}"#)
    }

    // --- 画面共有 -----------------------------------------------------------

    func testsetShareはringに載る() {
        let before = store.session.seq
        let share = store.setShare(.init(state: .connecting, kind: .screen, label: "Keynote — Window"))
        XCTAssertEqual(share.state, .connecting)
        XCTAssertEqual(share.kind, .screen)
        XCTAssertEqual(share.label, "Keynote — Window")
        XCTAssertGreaterThan(share.updatedAt, 0)
        let frames = store.framesSince(before)!
        XCTAssertEqual(frames.count, 1)
        XCTAssertEqual(frames[0].seq, before + 1)
        XCTAssertEqual(frames[0].event, PresentationEvent.share)
        XCTAssertEqual(store.displayState().share, share)
    }

    func test射影を書き換えても内部状態が変わらない() {
        _ = store.setShare(.init(state: .live))
        var view = store.displayState()
        view.share.state = .off
        XCTAssertEqual(store.displayState().share.state, .live)
    }

    func testrelayはringを通らないseqもsince再生も汚れない() {
        _ = store.addItem(kind: .comment, text: "a", nickname: "")
        let before = store.session.seq
        var seen: [PresentationFrame] = []
        let off = store.onFrame { seen.append($0) }
        store.relay(event: PresentationEvent.signal, data: .object(["from": .string("host"), "type": .string("offer")]))
        off()
        XCTAssertEqual(store.session.seq, before) // last-event-id が進まない
        XCTAssertEqual(store.framesSince(before), []) // 再接続の再生に SDP が混ざらない
        XCTAssertEqual(seen.count, 1)
        XCTAssertEqual(seen[0].seq, 0)
        XCTAssertEqual(seen[0].event, PresentationEvent.signal)
    }

    func testconnectingだけ見張りliveを時間で切らない() {
        _ = store.setShare(.init(state: .connecting)) // updatedAt = clock
        XCTAssertTrue(store.shareStale(clock + PresentationState.shareConnectTimeoutMs + 1))
        store.touchShare() // signal が飛んできた = 生きている（updatedAt を現在へ）
        XCTAssertFalse(store.shareStale(clock))

        _ = store.setShare(.init(state: .live))
        // 「遥か昔でも live は切らない」= connecting でなければ何をしても false。見張りは上映の映像側
        XCTAssertFalse(store.shareStale(clock + 10_000_000))
        store.touchShare()
        XCTAssertEqual(store.session.share.state, .live)

        _ = store.stopShare()
        XCTAssertFalse(store.shareStale(clock + 10_000_000)) // off は見張らない
    }

    func testexportにもresumeにも共有を残さない() {
        _ = store.setShare(.init(state: .live, kind: .screen, label: "Keynote — Window"))
        let saved = store.toSnapshot()
        XCTAssertEqual(saved.session.share, .off) // {state off, kind null, label "", updatedAt 0}

        fresh()
        let restored = store.fromSnapshot(PresentationJSON.parse(try! JSONEncoder().encode(saved)))
        XCTAssertEqual(restored?.share, .off)
    }

    // --- 拍手（P12）---------------------------------------------------------

    func testsetClapは変化したときだけringに載せる() {
        let before = store.session.seq
        XCTAssertEqual(store.setClap(true), PresentationControl(paused: false, clap: true, subtitles: true))
        XCTAssertEqual(store.framesSince(before)?.count, 1)

        // 司会は長押し中 1 秒ごとに**同じ値**を送る。framesSince が 1 のまま = 配信されていない
        for _ in 0..<5 {
            XCTAssertEqual(store.setClap(true), PresentationControl(paused: false, clap: true, subtitles: true))
        }
        XCTAssertEqual(store.framesSince(before)?.count, 1)

        _ = store.setClap(false)
        XCTAssertEqual(events(store.framesSince(before)), [PresentationEvent.control, PresentationEvent.control])
        XCTAssertEqual(store.session.seq - before, 2) // 1 回の拍手 = ring 2 枠だけ
    }

    func test拍手のlease更新が止まればstaletouchで延びる() {
        XCTAssertFalse(store.clapStale()) // 拍手していないときは見張らない
        _ = store.setClap(true) // clapAt = clock
        XCTAssertFalse(store.clapStale(clock))
        XCTAssertFalse(store.clapStale(clock + PresentationState.clapLeaseMs / 2)) // lease の半分ではまだ切るな
        XCTAssertTrue(store.clapStale(clock + PresentationState.clapLeaseMs * 3)) // 更新なしで過ぎたら切る
        store.touchClap()
        XCTAssertFalse(store.clapStale(clock + PresentationState.clapLeaseMs / 2)) // 更新 ping で延びる
        _ = store.setClap(false)
        XCTAssertFalse(store.clapStale(clock + PresentationState.clapLeaseMs * 3)) // off は見張らない
    }

    func test止を押しても拍手が消えない() {
        _ = store.setClap(true)
        XCTAssertEqual(store.setPaused(true), PresentationControl(paused: true, clap: true, subtitles: true))
        XCTAssertEqual(store.displayState().control, PresentationControl(paused: true, clap: true, subtitles: true))
        _ = store.setClap(false)
        XCTAssertEqual(store.setPaused(false), PresentationControl(paused: false, clap: false, subtitles: true))
    }

    func test拍手はitemsを増やさない() {
        _ = store.setClap(true)
        store.touchClap()
        _ = store.setClap(false)
        XCTAssertEqual(store.session.items.count, 0)
        XCTAssertEqual(store.toSnapshot().session.items.count, 0)
    }

    func testexportにもresumeにも拍手を残さない() {
        _ = store.setPaused(true)
        _ = store.setClap(true)
        let saved = store.toSnapshot()
        XCTAssertEqual(saved.session.control, PresentationControl(paused: true, clap: false, subtitles: true)) // ⏸ は残る／拍手は捨てる

        // 保存 JSON を byte で回してから resume（ディスク往復そのもの）
        let data = Data(PresentationJSONEncode.encode(saved).utf8)
        fresh()
        let restored = store.fromSnapshot(PresentationJSON.parse(data))
        XCTAssertEqual(restored?.control, PresentationControl(paused: true, clap: false, subtitles: true))

        // `clap` が無い時代の JSON も resume できる（autosave はディスクに残る）
        let legacy = PresentationJSON.parse(Data(#"{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[],"control":{"paused":true}}}"#.utf8))
        XCTAssertEqual(store.fromSnapshot(legacy)?.control, PresentationControl(paused: true, clap: false, subtitles: true))
    }

    // --- 背景（P20）---------------------------------------------------------

    func test背景の既定はdarkで参加者の射影には載らない() {
        XCTAssertEqual(store.displayState().theme, .dark)
        XCTAssertEqual(store.hostState().theme, .dark)
        XCTAssertEqual(keys(store.padState()), ["onair", "seq"])
    }

    func testsetThemeは司会と上映の両方に同じフレームで伝わる() {
        XCTAssertEqual(store.setTheme(.light), .light)
        XCTAssertEqual(store.displayState().theme, .light)
        XCTAssertEqual(store.hostState().theme, .light)
        let last = store.framesSince(0)!.last!
        XCTAssertEqual(last.seq, 1)
        XCTAssertEqual(last.event, PresentationEvent.theme)
        XCTAssertEqual(String(decoding: last.data.value(), as: UTF8.self), #""light""#) // TS は文字列をそのまま載せる
    }

    func test背景は同じ値を何度送っても配信しない() {
        _ = store.setTheme(.light)
        let before = store.session.seq
        for _ in 0..<5 { XCTAssertEqual(store.setTheme(.light), .light) }
        XCTAssertEqual(store.framesSince(before)?.count, 0)
        XCTAssertEqual(store.setTheme(.dark), .dark)
        XCTAssertEqual(store.framesSince(before)?.count, 1)
    }

    func testresumeで背景が戻る無い時代のJSONはdarkに寄せる() {
        _ = store.setTheme(.light)
        let data = Data(PresentationJSONEncode.encode(store.toSnapshot()).utf8)
        fresh()
        XCTAssertEqual(store.fromSnapshot(PresentationJSON.parse(data))?.theme, .light)

        let legacy = PresentationJSON.parse(Data(#"{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[]}}"#.utf8))
        XCTAssertEqual(store.fromSnapshot(legacy)?.theme, .dark)
    }

    // --- 待機中の注記（P21）--------------------------------------------------

    func test注記の既定と射影の載り方() {
        XCTAssertEqual(store.displayState().idleNote, presentationDefaultIdleNote)
        XCTAssertEqual(store.hostState().idleNote, presentationDefaultIdleNote)
        XCTAssertEqual(keys(store.padState()), ["onair", "seq"])
    }

    func testsetIdleNoteは司会と上映の両方に同じフレームで伝わる() {
        XCTAssertEqual(store.setIdleNote("QR を読み込んでね"), "QR を読み込んでね")
        XCTAssertEqual(store.displayState().idleNote, "QR を読み込んでね")
        XCTAssertEqual(store.hostState().idleNote, "QR を読み込んでね")
        let last = store.framesSince(0)!.last!
        XCTAssertEqual(last.seq, 1)
        XCTAssertEqual(last.event, PresentationEvent.idleNote)
        XCTAssertEqual(String(decoding: last.data.value(), as: UTF8.self), #""QR を読み込んでね""#)
    }

    func test注記は同じ値の連打でringを埋めない() {
        _ = store.setIdleNote("書き込んでね")
        let before = store.session.seq
        for _ in 0..<5 { XCTAssertEqual(store.setIdleNote("書き込んでね"), "書き込んでね") }
        XCTAssertEqual(store.framesSince(before)?.count, 0)
        XCTAssertEqual(store.setIdleNote("やあ"), "やあ")
        XCTAssertEqual(store.framesSince(before)?.count, 1)
    }

    func testresumeで注記が戻る無い時代のJSONは既定に寄せる() {
        _ = store.setIdleNote("専用テキスト")
        let data = Data(PresentationJSONEncode.encode(store.toSnapshot()).utf8)
        fresh()
        XCTAssertEqual(store.fromSnapshot(PresentationJSON.parse(data))?.idleNote, "専用テキスト")

        let legacy = PresentationJSON.parse(Data(#"{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[]}}"#.utf8))
        XCTAssertEqual(store.fromSnapshot(legacy)?.idleNote, presentationDefaultIdleNote)
    }

    // --- snapshot / resume ---------------------------------------------------

    func testexportからresumeでトークンとseqがそのまま戻る() {
        let topic = store.addTopic("第1議題", "詳細")
        _ = store.addItem(kind: .comment, text: "コメント", nickname: "太郎")
        _ = store.setOnair(.init(kind: .topic, id: topic.id))
        let saved = store.toSnapshot()

        fresh() // プロセス再起動
        let data = Data(PresentationJSONEncode.encode(saved).utf8)
        guard let restored = store.fromSnapshot(PresentationJSON.parse(data)) else { return XCTFail("壊れてない") }
        store.setSession(restored)
        XCTAssertEqual(store.session.tokens, saved.session.tokens) // 同じ URL が動き続ける
        XCTAssertEqual(store.session.seq, 3)
        XCTAssertEqual(store.session.items.last?.nickname, "太郎")
        XCTAssertEqual(store.displayState().onair.title, "第1議題")
    }

    func test壊れたJSONはnull() {
        let bad: [String] = [
            "null",
            "{}",
            #"{"session":{}}"#,
            #"{"session":{"seq":1}}"#,
            #"{"session":{"seq":"x","topics":[],"items":[],"tokens":{"p":"q"}}}"#,
        ]
        for input in bad {
            XCTAssertNil(store.fromSnapshot(PresentationJSON.parse(Data(input.utf8))), input)
        }
        XCTAssertNil(store.fromSnapshot(nil))
    }

    func testresume後はringが空で初フレームは必ずsnapshotになる() {
        _ = store.addItem(kind: .comment, text: "前回のコメント", nickname: "")
        let data = Data(PresentationJSONEncode.encode(store.toSnapshot()).utf8)
        let restored = store.fromSnapshot(PresentationJSON.parse(data))!
        store.setSession(restored)
        XCTAssertEqual(store.session.seq, 1)
        XCTAssertNil(store.framesSince(0))
        XCTAssertNil(store.framesSince(1))
    }

    func testsetSessionで差し替え前のフレームが混ざらない() {
        _ = store.addItem(kind: .comment, text: "前回", nickname: "")
        fresh()
        XCTAssertEqual(store.session.items.count, 0)
        XCTAssertNil(store.framesSince(0)) // ring が空 → 接続時は snapshot から組み直す
    }

    // --- 字幕（P22）----------------------------------------------------------

    func test字幕のrelayはseqもringも汚れない() {
        _ = store.addItem(kind: .comment, text: "本物コメント", nickname: "")
        let before = store.session.seq
        let frame: PresentationJSON = .object(["text": .string("書きかけ"), "final": .bool(false)])
        for _ in 0..<5 { store.relay(event: PresentationEvent.subtitle, data: frame) }
        XCTAssertEqual(store.session.seq, before)
        XCTAssertEqual(store.framesSince(before)?.count, 0) // ring に 1 個も積まない（共有 signal と同じ手）
    }

    func testmトークンが無い時代のJSONもresumeできる() {
        // m が欠落したままだと認証の比較が壊れる（resume 後全リクエスト 500 の実事故があった）
        XCTAssertTrue(PresentationRandom.isTokenShape(store.toSnapshot().session.tokens.m))

        let legacy = PresentationJSON.parse(Data(#"{"session":{"tokens":{"p":"PPPPPPPPPPPPPPPPPPPPPP","d":"DDDDDDDDDDDDDDDDDDDDDD","h":"HHHHHHHHHHHHHHHHHHHHHH"},"seq":1,"topics":[],"items":[]}}"#.utf8))
        let restored = store.fromSnapshot(legacy)
        XCTAssertEqual(restored?.tokens.p, String(repeating: "P", count: 22)) // 他のトークンはそのまま
        XCTAssertTrue(PresentationRandom.isTokenShape(restored?.tokens.m)) // m だけ新しい 1 個
    }

    func test司会が字幕をとめるcontrolフレーム1回で配信連打は配信しない() {
        let before = store.session.seq
        XCTAssertEqual(store.setSubtitles(false).subtitles, false)
        let offFrames = store.framesSince(before)!
        XCTAssertEqual(offFrames.count, 1)
        XCTAssertEqual(offFrames[0].event, PresentationEvent.control)
        XCTAssertEqual(store.setSubtitles(false).subtitles, false)
        XCTAssertEqual(store.framesSince(before)?.count, 1) // 同じ値で ring を埋めない
        XCTAssertEqual(store.setSubtitles(true).subtitles, true)
        XCTAssertTrue(store.displayState().control.subtitles) // 上映 F5 でも真実が戻る
    }

    func testsubtitlesの無い古いJSONはresumeでONに寄せる() {
        let legacy = PresentationJSON.parse(Data(#"{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[],"control":{"paused":false,"clap":true,"subtitles":true}}}"#.utf8))
        XCTAssertEqual(store.fromSnapshot(legacy)?.control.subtitles, true)
        let off = PresentationJSON.parse(Data(#"{"session":{"tokens":{"p":"x"},"seq":1,"topics":[],"items":[],"control":{"paused":false,"clap":false,"subtitles":false}}}"#.utf8))
        XCTAssertEqual(store.fromSnapshot(off)?.control.subtitles, false) // false だけ false が残る
    }

    // --- EVT の配信範囲 -------------------------------------------------------

    /// 新しいイベントを足したら司会・上映の `onEvent` 分岐とこの表を更新する（表が古いとここで落ちる）
    func test司会が処理するのは10名() {
        let host: Set<String> = [
            PresentationEvent.snapshot, PresentationEvent.item, PresentationEvent.topics, PresentationEvent.onair,
            PresentationEvent.control, PresentationEvent.hide, PresentationEvent.share, PresentationEvent.theme,
            PresentationEvent.idleNote, PresentationEvent.signal,
        ]
        XCTAssertEqual(PresentationEvent.allInOrder.filter { !host.contains($0) },
                       [PresentationEvent.clear, PresentationEvent.subtitle, PresentationEvent.heartbeat])
    }

    func test上映が処理するのは11名() {
        let display: Set<String> = [
            PresentationEvent.snapshot, PresentationEvent.item, PresentationEvent.subtitle, PresentationEvent.hide,
            PresentationEvent.clear, PresentationEvent.onair, PresentationEvent.control, PresentationEvent.share,
            PresentationEvent.theme, PresentationEvent.idleNote, PresentationEvent.signal,
        ]
        XCTAssertEqual(PresentationEvent.allInOrder.filter { !display.contains($0) },
                       [PresentationEvent.topics, PresentationEvent.heartbeat])
    }

    // --- JSON 契約（autosave 相互読込の byte 契約）---------------------------

    /// `hidden` は true のときだけキーが出る（TS は未設定キーを書かない）
    func testItemのJSONキーの出し分け() {
        let visible = PresentationItem(id: "c_x", seq: 1, kind: .comment, text: "あ", nickname: "", createdAt: 1)
        XCTAssertEqual(PresentationJSONEncode.encode(visible), #"{"id":"c_x","seq":1,"kind":"comment","text":"あ","nickname":"","createdAt":1}"#)
        var hidden = visible
        hidden.hidden = true
        XCTAssertEqual(PresentationJSONEncode.encode(hidden), #"{"id":"c_x","seq":1,"kind":"comment","text":"あ","nickname":"","createdAt":1,"hidden":true}"#)
    }

    /// 待機中でも `onair: null` キーは出る。share の `kind` も null でキーを出す
    func testSessionのJSONでnullでもキーを出す() {
        let json = PresentationJSONEncode.encode(store.session)
        XCTAssertTrue(json.contains(#""onair":null"#), json)
        XCTAssertTrue(json.contains(#""kind":null"#), json)
        XCTAssertTrue(json.contains(#""theme":"dark""#), json)
    }

    /// onair 射影: 待機中は 4 キー（toc キーなし）、目次上映中だけ toc が増える
    func testOnairViewのJSONキー() {
        XCTAssertEqual(PresentationJSONEncode.encode(store.onairView()), #"{"kind":null,"id":null,"title":null,"detail":null}"#)
        _ = store.addTopic("t1", "d1")
        _ = store.setOnair(.init(kind: .topic, id: store.session.topics[0].id))
        XCTAssertTrue(PresentationJSONEncode.encode(store.onairView()).contains(#""detail":"d1""#))
        _ = store.setOnair(.init(kind: .toc, id: "toc"))
        XCTAssertEqual(PresentationJSONEncode.encode(store.onairView()), #"{"kind":"toc","id":"toc","title":null,"detail":"","toc":["t1"]}"#)
    }

    /// LT-System（TS）の `JSON.stringify(toSnapshot())` が同じキー順・同じエスケープで出る金色固定。
    /// 実物: `bun` で `fromSnapshot → setSession → toSnapshot`（exportedAt のみ固定）して出力した 1 行。
    /// TS と Swift が**バイト単位で同じ autosave** を出す契約の証憑
    func testSnapshotのJSONバイト列がTSと一致する() {
        let fixture = #"""
        {"version":1,"exportedAt":1700000009999,"session":{"tokens":{"p":"pPPPPPPPPPPPPPPPPPPPPP","d":"dDDDDDDDDDDDDDDDDDDDDD","h":"hHHHHHHHHHHHHHHHHHHHHH","m":"mMMMMMMMMMMMMMMMMMMMMM"},"baseUrl":"https://rt.example.ts.net","startedAt":1700000000000,"seq":3,"topics":[{"id":"t_aaaaaaaaaaaa","title":"第1議題 \"quoted\" 🙂","detail":"詳細 — 補足","createdAt":1700000001000}],"items":[{"id":"q_aaaaaaaaaaaa","seq":1,"kind":"question","text":"なぜ SSE なのか","nickname":"太郎","createdAt":1},{"id":"c_aaaaaaaaaaaa","seq":2,"kind":"comment","text":"なるほど","nickname":"花子","createdAt":2,"hidden":true}],"onair":{"kind":"topic","id":"t_aaaaaaaaaaaa"},"control":{"paused":true,"clap":false,"subtitles":false},"share":{"state":"off","kind":null,"label":"","updatedAt":0},"theme":"light","idleNote":"書き込んでね"}}
        """#
        // fixture の session を resume → toSnapshot（clap false / share off が TS と同じ位置で効く）
        guard let parsed = PresentationJSON.parse(Data(fixture.utf8)),
              let restored = store.fromSnapshot(parsed) else { return XCTFail("fixture が読めない") }
        store.setSession(restored)
        store.now = { 1_700_000_009_999 }
        let out = PresentationJSONEncode.encode(store.toSnapshot())
        XCTAssertEqual(out, fixture)
    }

    /// `framesSince` の各フレームが SSE data 行として TS と同じ JSON になる（typed のキー順）
    func testフレームdataのキー順がTSと一致する() {
        let item = store.addItem(kind: .comment, text: "あ", nickname: "n")
        let data = store.framesSince(0)!.last!.data.value()
        XCTAssertEqual(String(decoding: data, as: UTF8.self),
                       #"{"id":"\#(item.id)","seq":1,"kind":"comment","text":"あ","nickname":"n","createdAt":\#(clock)}"#)
        store.hideItem(item.id)
        let hideData = store.framesSince(1)![0].data.value()
        XCTAssertEqual(String(decoding: hideData, as: UTF8.self), #"{"id":"\#(item.id)"}"#)
        store.clearScreen()
        XCTAssertEqual(store.framesSince(2)![0].event, PresentationEvent.clear)
        XCTAssertEqual(String(decoding: store.framesSince(2)![0].data.value(), as: UTF8.self), "{}")
    }
}
