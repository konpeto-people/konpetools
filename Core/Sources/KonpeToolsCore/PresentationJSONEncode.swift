import Foundation

// TS `JSON.stringify` と**バイト単位で同じ** JSON を出すためのシリアライザ。
// Swift の JSONEncoder は (a) キー順が宣言順にならない (b) `/` を `\/` にエスケープする
// （実測で確認）ため、autosave / SSE data 行の byte 契約に使えない。ここだけ手書きにする。
// エスケープ仕様: `"` `\` と制御文字（<0x20）のみ。`\b \t \n \f \r` は短縮形、他は `\u00xx`（小文字 hex）。
// `/` と非 ASCII（日本語・絵文字）は**そのまま**出す — JS の JSON.stringify と同じ。
// 復路（デコード）はこれまで通り JSONDecoder でよい（`\/` も読めるし TS ファイルも読める）。

public enum PresentationJSONEncode {
    /// 文字列を JS の JSON.stringify と同じ規則でクォート
    public static func string(_ s: String) -> String {
        var out = "\""
        for scalar in s.unicodeScalars {
            switch scalar {
            case "\"": out += "\\\""
            case "\\": out += "\\\\"
            case "\u{08}": out += "\\b"
            case "\u{09}": out += "\\t"
            case "\u{0A}": out += "\\n"
            case "\u{0C}": out += "\\f"
            case "\u{0D}": out += "\\r"
            default:
                if scalar.value < 0x20 {
                    out += String(format: "\\u%04x", scalar.value)
                } else {
                    out.unicodeScalars.append(scalar)
                }
            }
        }
        return out + "\""
    }

    /// 各型のキー順は TS のオブジェクトリテラルの記述順（= state.ts / index.ts のそのまま）。
    /// golden テスト `testSnapshotのJSONバイト列がTSと一致する` が契約の証憑
    public static func encode(_ v: PresentationItem) -> String {
        var out = "{\"id\":\(string(v.id)),\"seq\":\(v.seq),\"kind\":\(string(v.kind.rawValue)),\"text\":\(string(v.text)),\"nickname\":\(string(v.nickname)),\"createdAt\":\(v.createdAt)"
        if v.hidden == true { out += ",\"hidden\":true" } // TS は true を代入されたときだけキーが増える
        return out + "}"
    }

    public static func encode(_ v: PresentationTopic) -> String {
        "{\"id\":\(string(v.id)),\"title\":\(string(v.title)),\"detail\":\(string(v.detail)),\"createdAt\":\(v.createdAt)}"
    }

    public static func topics(_ v: [PresentationTopic]) -> String {
        "[" + v.map(encode).joined(separator: ",") + "]"
    }

    public static func items(_ v: [PresentationItem]) -> String {
        "[" + v.map(encode).joined(separator: ",") + "]"
    }

    /// 待機中は 4 キー（toc キーなし）、目次上映中だけ toc が増える（TS の spread と同じ位置）
    public static func encode(_ v: PresentationOnairView) -> String {
        var out = "{\"kind\":\(v.kind.map { string($0.rawValue) } ?? "null"),\"id\":\(v.id.map(string) ?? "null"),\"title\":\(v.title.map(string) ?? "null"),\"detail\":\(v.detail.map(string) ?? "null")"
        if let toc = v.toc { out += ",\"toc\":[" + toc.map(string).joined(separator: ",") + "]" }
        return out + "}"
    }

    public static func encode(_ v: PresentationOnairRef) -> String {
        "{\"kind\":\(string(v.kind.rawValue)),\"id\":\(string(v.id))}"
    }

    public static func encode(_ v: PresentationControl) -> String {
        "{\"paused\":\(v.paused ? "true" : "false"),\"clap\":\(v.clap ? "true" : "false"),\"subtitles\":\(v.subtitles ? "true" : "false")}"
    }

    /// `kind` は null でもキーを出す（TS の `kind: null`）
    public static func encode(_ v: PresentationShare) -> String {
        "{\"state\":\(string(v.state.rawValue)),\"kind\":\(v.kind.map { string($0.rawValue) } ?? "null"),\"label\":\(string(v.label)),\"updatedAt\":\(v.updatedAt)}"
    }

    public static func encode(_ v: PresentationSubtitleFrame) -> String {
        "{\"text\":\(string(v.text)),\"final\":\(v.isFinal ? "true" : "false")}"
    }

    public static func encode(_ v: PresentationTheme) -> String {
        string(v.rawValue)
    }

    public static func encode(_ v: PresentationTokens) -> String {
        "{\"p\":\(string(v.p)),\"d\":\(string(v.d)),\"h\":\(string(v.h)),\"m\":\(string(v.m))}"
    }

    /// `onair` は待機中も `"onair":null`。キー順は createSession のリテラル順
    public static func encode(_ v: PresentationSession) -> String {
        "{\"tokens\":\(encode(v.tokens)),\"baseUrl\":\(string(v.baseUrl)),\"startedAt\":\(v.startedAt),\"seq\":\(v.seq),\"topics\":\(topics(v.topics)),\"items\":\(items(v.items)),\"onair\":\(v.onair.map(encode) ?? "null"),\"control\":\(encode(v.control)),\"share\":\(encode(v.share)),\"theme\":\(encode(v.theme)),\"idleNote\":\(string(v.idleNote))}"
    }

    public static func encode(_ v: PresentationSnapshot) -> String {
        "{\"version\":\(v.version),\"exportedAt\":\(v.exportedAt),\"session\":\(encode(v.session))}"
    }

    /// JSON 生値の透過（WebRTC signal 中継など）。オブジェクトのキー順は TS の入力順を
    /// 保持しない（`[String: PresentationJSON]` のため）**アルファベット順で出す** — 決定性は保つ。
    /// signal の byte 一致を検査している検査はない（count / parse ベース）ので契約に響かない
    public static func encode(_ v: PresentationJSON) -> String {
        switch v {
        case .string(let s): return string(s)
        case .number(let d):
            if d == d.rounded(), abs(d) < 9.2e18 { return String(Int(d)) }
            return String(d)
        case .bool(let b): return b ? "true" : "false"
        case .array(let a): return "[" + a.map(encode).joined(separator: ",") + "]"
        case .object(let o):
            let parts = o.keys.sorted().map { "\(string($0)):\(encode(o[$0]!))" }
            return "{" + parts.joined(separator: ",") + "}"
        case .null: return "null"
        }
    }
}
