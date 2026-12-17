/// KonpeTools に差し込む機能の登録単位。
///
/// 実装はシェル（macOS では AppKit 側）が行い、Core は登録の形だけを定義する。
/// メニュー・ホットキー・設定の出稿単位であり、モジュール同士が直接 import しない
/// ための境界にもなる（D-9）。
public protocol Utility: Sendable {
    /// 設定保存などに使う安定識別子（例: `"clipboard-history"`）。表示名が変わっても変えない。
    var id: String { get }

    /// メニューバーに出す表示名。
    var displayName: String { get }
}
