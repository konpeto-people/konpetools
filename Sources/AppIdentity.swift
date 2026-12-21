import Foundation

/// アプリの bundle ID **単一のデータ源**。TCC（権限）と同じ軸・LaunchAgent ラベルと同値の
/// 重要識別子（D-12）。`app.konpeto.konpetools` は一度正式許可したら変えない（kb-signing-tcc）。
/// ここに集めることで「label = bundle ID」の約束とペーストボード目印の派生を 1 箇所で担保する。
/// `Sources/` の同期グループなので pbxproj 編集なしにビルド対象になる。
enum AppIdentity {
    static let bundleID = "app.konpeto.konpetools"

    /// リリース配布元 GitHub リポジトリ（`owner/repo`）。自己アップデートの確認先（R6）。
    /// ここに集める（散在リテラル禁止）。repo は public（未公証配布の public 化は意図的・feasibility-self-update）。
    static let releaseRepo = "konpeto-people/konpetools"

    /// 正式署名の TeamIdentifier。**自己アップデートの検証アンカー**で、TCC 権限もこの ID に
    /// 紐付く（kb-signing-tcc）。ここ以外が署名した bundle は差し替えない。
    static let signingTeamID = "5VYPKFVQYU"
}
