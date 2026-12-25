import Foundation
import Security

// LT-System のトークン・id 生成の移植（`packages/shared` の newToken/newId + `isTokenShape`）。
// 乱数は `SecRandomCopyBytes`（CSPRNG）。トークンは推測不能性が安全の前提なので
// `SystemRandomNumberGenerator` や `arc4random` の混用を認めない。
// AppKit/UIKit ではなく Security を触るのは许可（D-7 の禁止対象は UI フレームワークだけ）

public enum PresentationRandom {
    /// 128bit。base64url で 22 文字。以上は QR が読みづらくなるだけ
    public static let tokenBytes = 16

    /// CSPRNG バイト列。失敗する状況（カーネル異常）では回復不能なので crash で見せる
    public static func secureBytes(_ count: Int) -> Data {
        var bytes = [UInt8](repeating: 0, count: count)
        let status = SecRandomCopyBytes(kSecRandomDefault, count, &bytes)
        precondition(status == errSecSuccess, "SecRandomCopyBytes 失敗（status \(status)）")
        return Data(bytes)
    }

    /// 4 ロール URL のトークン。base64url（パディング除去）。TS の `newToken()` と同じ字母・長さ
    public static func newToken() -> String {
        secureBytes(tokenBytes).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    /// 形だけ見る検査（タイミンセーフ比較の手前で落とす用。`undefined` 相当 = nil は false）
    public static func isTokenShape(_ s: String?) -> Bool {
        guard let s, s.unicodeScalars.count == 22 else { return false }
        let alphabet = CharacterSet(charactersIn: "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_")
        return s.unicodeScalars.allSatisfy { alphabet.contains($0) }
    }

    /// `c_xxxxxxxxxxxx` 形式の短い id。TS は 6 バイトを 1 バイト 2 桁 base36（padStart）で並べるので
    /// **12 字・字母は [0-9a-z]**。TS が生成した id と同じ形式になること（autosave 相互読込で入ってくる）
    public static func newId(prefix: String) -> String {
        var out = "\(prefix)_"
        for b in secureBytes(6) {
            let s = String(b, radix: 36)
            out += s.count < 2 ? "0\(s)" : s
        }
        return out
    }
}
