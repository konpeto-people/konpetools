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

    /// 履歴からペーストボードへ書き戻す（M2。選んだ項目を貼るための口）。
    /// 実装側は「自分の書き込み」であることを示す目印も一緒に載せること —
    /// 記録ポーリングが自分の書き込みを履歴に再登録するループを防ぐ。
    func writeForPaste(_ text: String)
}
