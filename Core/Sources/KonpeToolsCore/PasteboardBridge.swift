import Foundation

/// ペーストボードの抽象。**OS 差分の唯一の穴**（D-7）。
/// 実装はシェル側（macOS では `MacPasteboard`）。Core は形だけを定義する。
///
/// 記録用途の読取のみ M1 で定義。履歴からの書込（ペースト送出用）は M2 で追加する。
public protocol PasteboardBridge: Sendable {
    /// ペーストボードが変化するごとに増える回数。変化検知の判定に使う（D-5）。
    var changeCount: Int { get }

    /// 履歴に残すテキスト。記録すべきでない内容（シークレット等）なら nil。
    func stringForRecord() -> String?
}
