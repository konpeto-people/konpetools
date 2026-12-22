import Foundation

// プレゼンツール（LT-System 移植）のドメイン型。LT-System `packages/shared/src/index.ts` と
// `apps/server/src/state.ts` の規則を 1:1 で移植している（P23 §1.1。JSON キーと型は一致必須で、
// autosave.json は TS 版と Swift 版が**相互に読み書きできる**のが契約）。
// 関数名が仕様書なのでリネームしない（P23 §1.3）。
//
// 実測で確定した細部（state.ts / state.test.ts を直接読んだ結論。P23 スケッチとの差分はこちらに寄せる）:
// - `SHARE_CONNECT_TIMEOUT_MS = 60_000`（20 秒ではない）・見張りは厳密 `>`
// - `CLAP_LEASE_MS = 4_000`
// - `setShare(patch)` は **patch merge + updatedAt = now 上書き**（例外 throw なし。状態遷移の禁止はルートの仕事）
// - `charLen` は JS のスプレッド = **コードポイント数**（`unicodeScalars.count`。書記素クラスタではない）
// - `newToken` は 16 バイト → base64url 22 字。`newId` は 6 バイトを 1 バイト 2 桁の base36 で 12 字
// - `questionToTopic` は質問を**消さない／隠さない**。title は質問本文そのまま
// - `setPaused` は同じ値でも毎回配信する（setClap / setTheme / setIdleNote / setSubtitles は変化したときだけ）

// MARK: - 既定値・定数

/// 背景（P20）。`html.light` を付けるかどうかなので 2 値だけ。画面は「未定」を扱わない
public enum PresentationTheme: String, Codable, Equatable, Sendable {
    case dark
    case light
}

/// 背景の既定。API 境界で `"white"` や `"auto"` は通さない（`isTheme` 相当は `PresentationJSON.themeValue`）
public let presentationDefaultTheme: PresentationTheme = .dark

/// 待機中の注記（P21）。上映の待機画面で QR の下に出る文面。司会が司会画面から変える
public let presentationDefaultIdleNote = "QR を読み込むと書き込めます"

/// 上映中の種類 → 画面に出す語。司会ヘッダ / 上映 badge / 参加者 footer が同じ 1 本を読む
public let presentationOnairLabel: [PresentationOnairKind: String] = [
    .topic: "議題", .question: "質問", .toc: "目次",
]

// MARK: - 型

/// 認可の 4 ロール。防御はトークンの長さではなく**ロール分離**で決まる（kb-presentation §1）
public enum PresentationRole: String, Codable, CaseIterable, Sendable {
    case participant
    case display
    case host
    case mic
}

public enum PresentationItemKind: String, Codable, Equatable, Sendable {
    case comment
    case question
}

public enum PresentationOnairKind: String, Codable, Equatable, Sendable {
    case topic
    case question
    case toc
}

/// 投稿・質問の 1 件。`hidden` は `true` のときだけキーを出す（TS は未設定キーを書かない）。
/// **記録は消さない** — 上映から消した事実として司会一覧と export に残る
public struct PresentationItem: Codable, Equatable, Sendable {
    public var id: String
    public var seq: Int
    public var kind: PresentationItemKind
    public var text: String
    public var nickname: String
    /// `Date.now()` と同じミリ秒 epoch（Int）。ISO 文字列にしない（P23 §1.1）
    public var createdAt: Int
    public var hidden: Bool?

    public init(id: String, seq: Int, kind: PresentationItemKind, text: String, nickname: String, createdAt: Int, hidden: Bool? = nil) {
        self.id = id
        self.seq = seq
        self.kind = kind
        self.text = text
        self.nickname = nickname
        self.createdAt = createdAt
        self.hidden = hidden
    }
}

public struct PresentationTopic: Codable, Equatable, Sendable {
    public var id: String
    public var title: String
    public var detail: String
    public var createdAt: Int

    public init(id: String, title: String, detail: String, createdAt: Int) {
        self.id = id
        self.title = title
        self.detail = detail
        self.createdAt = createdAt
    }
}

/// 上映中ポインタ。これがこのシステムの中心。nil = 待機中（上映は QR 全画面）
public struct PresentationOnairRef: Codable, Equatable, Sendable {
    public var kind: PresentationOnairKind
    public var id: String

    public init(kind: PresentationOnairKind, id: String) {
        self.kind = kind
        self.id = id
    }
}

/// 上映画面のタイトル領域に描くもの。サーバが解決して渡すのでクライアントは引かない。
/// `kind`/`id`/`title`/`detail` は**常にキーを出す**（TS は null でもキーが存在する）。
/// `toc` は目次上映中だけ（議題一覧を配信から抜かせない）
public struct PresentationOnairView: Codable, Equatable, Sendable {
    public var kind: PresentationOnairKind?
    public var id: String?
    public var title: String?
    public var detail: String?
    /// **目次を上映中だけ**入る登録済み議題タイトル（追加順）。detail（出典名）は客席に見せない
    public var toc: [String]?

    public init(kind: PresentationOnairKind? = nil, id: String? = nil, title: String? = nil, detail: String? = nil, toc: [String]? = nil) {
        self.kind = kind
        self.id = id
        self.title = title
        self.detail = detail
        self.toc = toc
    }

    /// 待機中の射影（全キー null。TS の `{kind:null,id:null,title:null,detail:null}` と同型）
    public static let waiting = PresentationOnairView()

    private enum CodingKeys: String, CodingKey {
        case kind, id, title, detail, toc
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        kind = try c.decodeIfPresent(PresentationOnairKind.self, forKey: .kind)
        id = try c.decodeIfPresent(String.self, forKey: .id)
        title = try c.decodeIfPresent(String.self, forKey: .title)
        detail = try c.decodeIfPresent(String.self, forKey: .detail)
        toc = try c.decodeIfPresent([String].self, forKey: .toc)
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        // encode(_:forKey:) は nil を JSON null として出す（TS の null 直書きと同型に保つ）
        try c.encode(kind, forKey: .kind)
        try c.encode(id, forKey: .id)
        try c.encode(title, forKey: .title)
        try c.encode(detail, forKey: .detail)
        try c.encodeIfPresent(toc, forKey: .toc)
    }
}

/// 上映コントロール。`clap` は**司会が拍手ボタンを押している間だけ** true。
/// `subtitles`（P22）は字幕の総スイッチ。false のあいだサーバは字幕 POST を中継しない
public struct PresentationControl: Codable, Equatable, Sendable {
    public var paused: Bool
    public var clap: Bool
    public var subtitles: Bool

    public init(paused: Bool, clap: Bool, subtitles: Bool) {
        self.paused = paused
        self.clap = clap
        self.subtitles = subtitles
    }
}

/// 字幕メッセージ（P22）。サーバは状態として持たずそのまま中継する。
/// `text == ""` は消去指示。**ring buffer に載せず export にも残さない**
public struct PresentationSubtitleFrame: Codable, Equatable, Sendable {
    public var text: String
    public var isFinal: Bool

    public init(text: String, isFinal: Bool) {
        self.text = text
        self.isFinal = isFinal
    }

    private enum CodingKeys: String, CodingKey {
        case text
        case isFinal = "final"
    }
}

public enum PresentationShareState: String, Codable, Equatable, Sendable {
    case off
    case connecting
    case live
    case error
}

public enum PresentationShareKind: String, Codable, Equatable, Sendable {
    case screen
    case camera
}

/// 画面共有の状態。**司会→上映だけを結ぶライブ専用**なので ring buffer に載せない。
/// `kind` は常にキーを出す（TS は off のとき `kind: null`）
public struct PresentationShare: Codable, Equatable, Sendable {
    public var state: PresentationShareState
    public var kind: PresentationShareKind?
    /// 共有中のウィンドウ名（ブラウザに許可したままの文字列）。UI 表示にだけ使う
    public var label: String
    /// watchdog（connecting の取りこぼし検知）用の最終更新時刻（ミリ秒 epoch）
    public var updatedAt: Int

    public init(state: PresentationShareState, kind: PresentationShareKind? = nil, label: String = "", updatedAt: Int = 0) {
        self.state = state
        self.kind = kind
        self.label = label
        self.updatedAt = updatedAt
    }

    /// 保存・再開後は必ずこれ。嘘の「共有中」を作らない
    public static let off = PresentationShare(state: .off, kind: nil, label: "", updatedAt: 0)

    private enum CodingKeys: String, CodingKey {
        case state, kind, label, updatedAt
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(state, forKey: .state)
        try c.encode(kind, forKey: .kind) // nil でもキーを出す（TS の kind:null と同型）
        try c.encode(label, forKey: .label)
        try c.encode(updatedAt, forKey: .updatedAt)
    }
}

/// WebRTC のシグナリングを中継する type のうち通す 4 種（サーバは中を見ない）
public let presentationShareSignalTypes: Set<String> = ["offer", "answer", "ice", "ready"]

/// 4 ロールの URL トークン。**`m` はマイク画面（P22 字幕）。QR には載せない**
public struct PresentationTokens: Codable, Equatable, Sendable {
    public var p: String
    public var d: String
    public var h: String
    public var m: String

    public init(p: String, d: String, h: String, m: String) {
        self.p = p
        self.d = d
        self.h = h
        self.m = m
    }
}

/// インメモリ状態の唯一の真実。**直接書き換えは禁止**で、変更は `PresentationState` の関数だけを通す
public struct PresentationSession: Codable, Equatable, Sendable {
    public var tokens: PresentationTokens
    public var baseUrl: String
    public var startedAt: Int
    public var seq: Int
    public var topics: [PresentationTopic]
    public var items: [PresentationItem]
    public var onair: PresentationOnairRef?
    public var control: PresentationControl
    public var share: PresentationShare
    /// 司会が切り替える背景。司会と上映が同じ 1 個に従う（P20）
    public var theme: PresentationTheme
    /// 待機中の注記（P21）。司会と上映が同じ 1 個に従う
    public var idleNote: String

    public init(tokens: PresentationTokens, baseUrl: String, startedAt: Int, seq: Int, topics: [PresentationTopic], items: [PresentationItem], onair: PresentationOnairRef?, control: PresentationControl, share: PresentationShare, theme: PresentationTheme, idleNote: String) {
        self.tokens = tokens
        self.baseUrl = baseUrl
        self.startedAt = startedAt
        self.seq = seq
        self.topics = topics
        self.items = items
        self.onair = onair
        self.control = control
        self.share = share
        self.theme = theme
        self.idleNote = idleNote
    }

    private enum CodingKeys: String, CodingKey {
        case tokens, baseUrl, startedAt, seq, topics, items, onair, control, share, theme, idleNote
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(tokens, forKey: .tokens)
        try c.encode(baseUrl, forKey: .baseUrl)
        try c.encode(startedAt, forKey: .startedAt)
        try c.encode(seq, forKey: .seq)
        try c.encode(topics, forKey: .topics)
        try c.encode(items, forKey: .items)
        try c.encode(onair, forKey: .onair) // 待機中もキーを出す（TS の `"onair": null` と同型）
        try c.encode(control, forKey: .control)
        try c.encode(share, forKey: .share)
        try c.encode(theme, forKey: .theme)
        try c.encode(idleNote, forKey: .idleNote)
    }
}

/// 上映向け射影：議題タイトルと control と共有状態だけ。全件をトークン 1 個で抜かせない
public struct PresentationDisplayState: Codable, Equatable, Sendable {
    public var seq: Int
    public var onair: PresentationOnairView
    public var control: PresentationControl
    public var share: PresentationShare
    public var theme: PresentationTheme
    public var idleNote: String

    public init(seq: Int, onair: PresentationOnairView, control: PresentationControl, share: PresentationShare, theme: PresentationTheme, idleNote: String) {
        self.seq = seq
        self.onair = onair
        self.control = control
        self.share = share
        self.theme = theme
        self.idleNote = idleNote
    }
}

/// 司会向け射影 = 上映射影 + 議題一覧 + items（新しい `hostWindow` 件）
public struct PresentationHostState: Codable, Equatable, Sendable {
    public var seq: Int
    public var onair: PresentationOnairView
    public var control: PresentationControl
    public var share: PresentationShare
    public var theme: PresentationTheme
    public var idleNote: String
    public var topics: [PresentationTopic]
    public var items: [PresentationItem]

    public init(seq: Int, onair: PresentationOnairView, control: PresentationControl, share: PresentationShare, theme: PresentationTheme, idleNote: String, topics: [PresentationTopic], items: [PresentationItem]) {
        self.seq = seq
        self.onair = onair
        self.control = control
        self.share = share
        self.theme = theme
        self.idleNote = idleNote
        self.topics = topics
        self.items = items
    }
}

/// 参加者向け射影。**`theme` を意図的に載せない** — 客席のスマホは自分の端末が真実（P20）
public struct PresentationPadState: Codable, Equatable, Sendable {
    public var seq: Int
    public var onair: PresentationOnairView

    public init(seq: Int, onair: PresentationOnairView) {
        self.seq = seq
        self.onair = onair
    }
}

/// 司会が URL を配るための射影（P10）。バンドルには埋めず `/api/h/urls` の応答にだけ載る。
/// `local` はこの Mac で開く用の origin（P18）。QR と配る URL は base 版のまま（トグルの影響を受けない）
public struct PresentationURLs: Codable, Equatable, Sendable {
    public var base: String
    public var local: String
    public var participant: String
    public var display: String
    public var host: String
    /// マイク画面（P22 字幕）。https か localhost でしか開けないのでコピー元として置く
    public var mic: String

    public init(base: String, local: String, participant: String, display: String, host: String, mic: String) {
        self.base = base
        self.local = local
        self.participant = participant
        self.display = display
        self.host = host
        self.mic = mic
    }
}

/// 保存・自動保存の既定（散在リテラルにしない）。相対パスはホームから解決する。
/// 上書きの優先順位は env `AUTOSAVE`（0 で無効 / パスで書き先）→ 設定タブ（P-E）→ ここ
public enum PresentationDefaults {
    /// リッスンポートの既定（TS / `lts` と同じ 8787。散在リテラルにしない）
    public static let port = 8787
    /// ポート設定の許容域（特権ポートを除く。0・1024 未満は launch 失敗の元なので入れない）
    public static let portRange: ClosedRange<Int> = 1024...65535
    /// autosave の既定先（ホーム相対）
    public static let autosaveRelativePath = "Library/Application Support/KonpeTools/lt/autosave.json"
    /// 自動保存の間隔（TS main.ts の 60 秒と同じ。SSE heartbeat とは別物）
    public static let autosaveEveryMs = PresentationState.exportEveryMs
}

/// 保存スナップショット（autosave.json の中身）。`version` は 1 固定
public struct PresentationSnapshot: Codable, Equatable, Sendable {
    public var version: Int
    public var exportedAt: Int
    public var session: PresentationSession

    public init(version: Int = 1, exportedAt: Int, session: PresentationSession) {
        self.version = version
        self.exportedAt = exportedAt
        self.session = session
    }
}

// MARK: - 配信イベント名（EVT）

/// SSE のイベント名。**TS の EVT と同じキー順**を持つ（配信範囲の表検査が順に依存する）
public enum PresentationEvent {
    public static let snapshot = "snapshot"
    public static let item = "item"
    public static let topics = "topics"
    public static let onair = "onair"
    public static let control = "control"
    public static let hide = "hide"
    public static let clear = "clear"
    /// 共有状態の変化。off / connecting / live / error の 4 状態だけ（低頻度）
    public static let share = "share"
    /// 背景。司会と上映が同じフレームで従う（参加者には流れない）
    public static let theme = "theme"
    /// 待機中の注記（P21）
    public static let idleNote = "idle_note"
    /// WebRTC シグナリング中継。**ring buffer を通らない**（高頻度・volatile）
    public static let signal = "share-signal"
    /// 字幕（P22）。**ring buffer を通らない**（relay 経路）。上映だけに流れる
    public static let subtitle = "subtitle"
    /// heartbeat。必ず **event として**送る（`: hb` コメント行にすると watchdog が誤発火する）
    public static let heartbeat = "hb"

    /// TS の `Object.values(EVT)` と同じ順。新しいイベントを足したら
    /// 司会・上映の `onEvent` 分岐とこの表を更新する（表が古いと検査で落ちる）
    public static let allInOrder: [String] = [
        snapshot, item, topics, onair, control, hide, clear, share, theme, idleNote, signal, subtitle, heartbeat,
    ]
}

// MARK: - 配信フレーム

/// JSON の生値（サーバが中を見ずに中継するもの：WebRTC signal など）。
/// Codable で TS 出力をそのまま読み、そのまま書き返せる（autosave/配信の相互運用契約）
public indirect enum PresentationJSON: Codable, Equatable, Sendable {
    case string(String)
    case number(Double)
    case bool(Bool)
    case array([PresentationJSON])
    case object([String: PresentationJSON])
    case null

    public init(from decoder: Decoder) throws {
        let c = try decoder.singleValueContainer()
        if c.decodeNil() {
            self = .null
        } else if let b = try? c.decode(Bool.self) {
            self = .bool(b)
        } else if let d = try? c.decode(Double.self) {
            self = .number(d)
        } else if let s = try? c.decode(String.self) {
            self = .string(s)
        } else if let a = try? c.decode([PresentationJSON].self) {
            self = .array(a)
        } else {
            self = .object(try c.decode([String: PresentationJSON].self))
        }
    }

    /// `Int(d)` に安全に変換できる絶対値の上限（Int64 の 9.22e18 に余裕を取った値）。
    /// **encode / intValue の両方で同じ境界を見る**こと。片方だけだと
    /// 「書き出しは守っているのに、読み込みで `Int(1e300)` がトラップしてアプリが死ぬ」
    /// という非対称になる（レビュー#6。autosave.json は外部ファイルなので信頼できない）
    static let intSafeBound: Double = 9.2e18

    public func encode(to encoder: Encoder) throws {
        var c = encoder.singleValueContainer()
        switch self {
        case .string(let s): try c.encode(s)
        case .number(let d):
            // 整数値なら整数のまま出す（TS の JSON.stringify と同じ形。300.0 ではなく 300）
            if d == d.rounded(), abs(d) < Self.intSafeBound { try c.encode(Int(d)) } else { try c.encode(d) }
        case .bool(let b): try c.encode(b)
        case .array(let a): try c.encode(a)
        case .object(let o): try c.encode(o)
        case .null: try c.encodeNil()
        }
    }

    /// TS 的な数値フィールド検査用。整数値でなければ nil（`since=1.5` を弾くのに使う）。
    /// 範囲外（`isFinite` でも Int に載らない値）も nil → 呼び出し側の
    /// 「壊れていたら新規開始」フォールバックに乗せる（レビュー#6）
    public var intValue: Int? {
        if case .number(let d) = self, d == d.rounded(), d.isFinite, abs(d) < Self.intSafeBound { return Int(d) }
        return nil
    }

    public var stringValue: String? {
        if case .string(let s) = self { return s }
        return nil
    }

    /// `isTheme` 相当。`"auto"` 等は通さない
    public var themeValue: PresentationTheme? {
        if case .string(let s) = self { return PresentationTheme(rawValue: s) }
        return nil
    }

    /// `Data` → `PresentationJSON`（壊れた JSON は nil。呼び出し側がフォールバックする）
    public static func parse(_ data: Data) -> PresentationJSON? {
        try? JSONDecoder().decode(PresentationJSON.self, from: data)
    }

    /// signal payload の type フィールド（`offer`/`answer`/`ice`/`ready` 以外はサーバが弾く）
    public var signalType: String? {
        if case .object(let o) = self, case .string(let t)? = o["type"] { return t }
        return nil
    }
}

/// 配信フレームの data。型があるものは型で、透過するもの（signal など）は `json` で持つ
public enum PresentationFrameData: Equatable, Sendable {
    case item(PresentationItem)
    case topics([PresentationTopic])
    case onair(PresentationOnairView)
    case control(PresentationControl)
    case hide(id: String)
    case clear
    case share(PresentationShare)
    case theme(PresentationTheme)
    case idleNote(String)
    case subtitle(PresentationSubtitleFrame)
    /// SSE の data に載る型付き射影（snapshot フレーム用）。キー順は TS の spread 展開順を守る
    case displayState(PresentationDisplayState)
    case hostState(PresentationHostState)
    case json(PresentationJSON)
}

/// SSE に載る 1 フレーム。`seq: 0` は relay 専用（`id:` を出さず last-event-id を汚さない）
public struct PresentationFrame: Equatable, Sendable {
    public var seq: Int
    public var event: String
    public var data: PresentationFrameData

    public init(seq: Int, event: String, data: PresentationFrameData) {
        self.seq = seq
        self.event = event
        self.data = data
    }
}

extension PresentationFrameData {
    /// SSE の `data:` 行に載せる JSON バイト。TS の `JSON.stringify` と同じキー順・同じエスケープで
    /// 出すため `PresentationJSONEncode`（手書き）を使う。JSONEncoder はキー順と `/` エスケープが
    /// JS と違うので here では使わない（実測済みの落とし穴）
    public func value() -> Data {
        let text: String
        switch self {
        case .item(let v): text = PresentationJSONEncode.encode(v)
        case .topics(let v): text = PresentationJSONEncode.topics(v)
        case .onair(let v): text = PresentationJSONEncode.encode(v)
        case .control(let v): text = PresentationJSONEncode.encode(v)
        case .hide(let id): text = "{\"id\":\(PresentationJSONEncode.string(id))}"
        case .clear: text = "{}"
        case .share(let v): text = PresentationJSONEncode.encode(v)
        case .theme(let v): text = PresentationJSONEncode.encode(v)
        case .idleNote(let v): text = PresentationJSONEncode.string(v)
        case .subtitle(let v): text = PresentationJSONEncode.encode(v)
        case .displayState(let v): text = PresentationJSONEncode.encode(v)
        case .hostState(let v): text = PresentationJSONEncode.encode(v)
        case .json(let v): text = PresentationJSONEncode.encode(v)
        }
        return Data(text.utf8)
    }
}
