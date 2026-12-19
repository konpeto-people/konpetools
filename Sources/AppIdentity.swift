import Foundation

/// アプリの bundle ID **単一のデータ源**。TCC（権限）と同じ軸・LaunchAgent ラベルと同値の
/// 重要識別子（D-12）。`app.konpeto.konpetools` は一度正式許可したら変えない（kb-signing-tcc）。
/// ここに集めることで「label = bundle ID」の約束とペーストボード目印の派生を 1 箇所で担保する。
/// `Sources/` の同期グループなので pbxproj 編集なしにビルド対象になる。
enum AppIdentity {
    static let bundleID = "app.konpeto.konpetools"
}
