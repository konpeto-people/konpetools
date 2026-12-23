import Foundation

// base URL の正規化（散在リテラル集約・AGENTS.md「既定値は Core に集める」）。
// 末尾 `/` が混入すると `${base}/p/…` が `//p/…` になり **QR が読めない**（実測の回帰）。
// その防御（trim + 末尾スラッシュ除去）が AppSettings / Serve に 4 箇所書き写されていたため、
// 純粋な文字列変換だけをここに 1 本置く。**nil 化（空→nil）や保存方針は呼び出し側のまま**
// （UserDefaults 保存の正規化と CLI 実行時の入力正規化では契約の層が違うので寄せない）

/// base URL 系の文字列正規化
public enum PresentationURLString {
    /// 前後の空白を trim し、末尾の `/`（連続含む）を落とす
    public static func normalizedBase(_ raw: String) -> String {
        raw.trimmingCharacters(in: .whitespaces)
            .replacingOccurrences(of: "/+$", with: "", options: .regularExpression)
    }
}
