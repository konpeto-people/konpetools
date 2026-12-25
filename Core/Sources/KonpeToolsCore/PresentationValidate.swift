import Foundation

// LT-System `packages/shared/src/index.ts` の長さ上限と検証の移植。
// **エラー文面は byte 一致が契約**（check-api.sh が `30 字まで` 等を検査する。客席に出る文面でもある）。
// `charLen` は JS の `[...s].length` と同じ**コードポイント数**（書記素クラスタ数ではない）。
// 例: 家族絵文字 👨‍👩‍👧 は JS でも Swift でも 3 コードポイント = 3 字として数える。揃っていれば契約は保てる

/// 長さ上限（TS `LIMITS`）。散在リテラルにしない（AGENTS.md の集約方針）
public enum PresentationLimits {
    /// 横流れで読める上限。意図的な仕様
    public static let comment = 30
    /// 弾幕に載らないので長くてよい
    public static let question = 60
    public static let nickname = 12
    public static let topicTitle = 40
    public static let topicDetail = 200
    public static let idleNote = 60
    /// 字幕 1 行（P22）。超えたらマイク画面が切る前提だがサーバでも弾く
    public static let subtitle = 120
}

/// 検証結果。TS の `{ ok: true, value } | { ok: false, error }`。
/// ルート側は `.ng` を 422 `{error}` に写す
public enum PresentationValidated<T: Sendable>: Sendable {
    case ok(T)
    case ng(String)
}

/// 1 行テキストの検証（TS `line()`）。境界で正しく動く方を選ぶ
public enum PresentationValidate {
    /// 絵文字やサロゲートペアを 1 字として数える。`count`（GraphemeCluster）を使わないこと
    public static func charLen(_ s: String) -> Int { s.unicodeScalars.count }

    /// JSON の生値を受けた検証。`nil` = フィールド省略（undefined）、`.null` = JSON null。
    /// 任意項目は省略/null を空文字として通し、必須項目は弾く
    public static func comment(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "comment", max: PresentationLimits.comment, required: true) }
    public static func question(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "question", max: PresentationLimits.question, required: true) }
    public static func nickname(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "nickname", max: PresentationLimits.nickname, required: false) }
    public static func topicTitle(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "title", max: PresentationLimits.topicTitle, required: true) }
    public static func topicDetail(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "detail", max: PresentationLimits.topicDetail, required: false) }
    public static func idleNote(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "idleNote", max: PresentationLimits.idleNote, required: true) }
    /// 空を許す（`text: ""` は消去指示）。長さだけ見て改行を潰すのは投稿と同じ
    public static func subtitle(_ v: PresentationJSON?) -> PresentationValidated<String> { line(v, field: "text", max: PresentationLimits.subtitle, required: false) }

    /// 共有ラベルの正規化（TS `shareLabel`）。非文字列は空、改行/NUL は空白 1 個に潰し
    /// trim 後 **コードポイント max 字**で切る（SSE data 行と上映 DOM を壊さない）
    public static func label(_ value: PresentationJSON?, max: Int = 80) -> String {
        guard case .string(let s)? = value else { return "" }
        let v = jsTrim(collapseLineBreaks(s))
        return String(String.UnicodeScalarView(v.unicodeScalars.prefix(max)))
    }

    static func line(_ value: PresentationJSON?, field: String, max: Int, required: Bool) -> PresentationValidated<String> {
        if value == nil || value == .null {
            return required ? .ng("\(field) は空にできない") : .ok("")
        }
        guard case .string(let raw)? = value else { return .ng("\(field) は文字列で") }
        let v = jsTrim(collapseLineBreaks(raw))
        if v.isEmpty {
            return required ? .ng("\(field) は空にできない") : .ok("")
        }
        let n = charLen(v)
        if n > max { return .ng("\(field) は \(max) 字まで（現在 \(n) 字）") }
        return .ok(v)
    }

    /// `/[\r\n\u0000]+/g → " "`。SSE の data 行と上映 DOM を改行から守る
    static func collapseLineBreaks(_ s: String) -> String {
        var out: [UnicodeScalar] = []
        out.reserveCapacity(s.unicodeScalars.count)
        var inRun = false
        for scalar in s.unicodeScalars {
            if scalar == "\r" || scalar == "\n" || scalar == "\u{0}" {
                if !inRun { out.append(" "); inRun = true }
            } else {
                out.append(scalar)
                inRun = false
            }
        }
        return String(String.UnicodeScalarView(out))
    }

    /// JS の `String.prototype.trim()` が落とす集合（WhiteSpace + LineTerminator）。
    /// Swift の `.whitespacesAndNewlines` は NBSP や全角スペースを落とさないので**自前集合**
    /// （不一致だと「NBSP だけの投稿」だけ TS と Swift で合否が変わる）
    private static let jsTrimSet: CharacterSet = {
        // U+FEFF (ZWNBSP) は ECMAScript の WhiteSpace に含まれる。欠けていると
        // 「U+FEFF のみの投稿」だけ TS は空扱い・Swift は 1 字、で合否が反転する（レビュー#7）
        var set = CharacterSet(charactersIn: "\u{0009}\u{000A}\u{000B}\u{000C}\u{000D}\u{0020}\u{00A0}\u{1680}\u{2028}\u{2029}\u{202F}\u{205F}\u{3000}\u{FEFF}")
        set.insert(charactersIn: "\u{2000}"..."\u{200A}")
        return set
    }()

    static func jsTrim(_ s: String) -> String {
        var scalars = Array(s.unicodeScalars)
        // StringProtocol の trimmingCharacters(in: CharacterSet) に相当するもの自前実装（JS の trim 集合に合わせる）
        while let first = scalars.first, jsTrimSet.contains(first) { scalars.removeFirst() }
        while let last = scalars.last, jsTrimSet.contains(last) { scalars.removeLast() }
        return String(String.UnicodeScalarView(scalars))
    }
}
