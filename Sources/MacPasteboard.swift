import AppKit
import KonpeToolsCore

/// `PasteboardBridge` の macOS 実装。NSPasteboard 一般ペーストボードを見る（D-5）。
///
/// システム共有の `NSPasteboard.general` はゲッタで毎回引く（stored property に持つと
/// 非 Sendable 型として Swift 6 でエラーになるため）。実質同じオブジェクト。
final class MacPasteboard: PasteboardBridge {
    /// nspasteboard.org 規約の型。このどちらかを持つ項目は履歴に残さない。
    /// - ConcealedType: パスワード等（パスワードマネージャが貼るもの）
    /// - TransientType: 「这次限り」の使い捨て（アプリが意図的に短期化するもの）
    private static let skipTypes: [NSPasteboard.PasteboardType] = [
        NSPasteboard.PasteboardType("org.nspasteboard.ConcealedType"),
        NSPasteboard.PasteboardType("org.nspasteboard.TransientType"),
    ]

    /// 自分（KonpeTools）が `writeForPaste` で書いた目印の独自 type。
    /// これを持つ項目は記録スキップ — 自分の戻しを履歴へ再登録しないため（M2 のループ防止）。
    /// 文字列値は過去から不変（bundle ID からの導出。貼り出し済みの目印との互換）— 変えない。
    private static let selfWriteType = NSPasteboard.PasteboardType("\(AppIdentity.bundleID).self")

    private var pasteboard: NSPasteboard { .general }

    var changeCount: Int { pasteboard.changeCount }

    /// 履歴に残すテキスト。シークレット・使い捨て・自分書き込み・テキスト無しは nil。
    func stringForRecord() -> String? {
        guard let types = pasteboard.types else { return nil }
        let blocked = Self.skipTypes + [Self.selfWriteType]
        if types.contains(where: { blocked.contains($0) }) { return nil }
        return pasteboard.string(forType: .string)
    }

    /// 履歴→貼付板の書き戻し。テキストと目印 type を一緒に載せる。
    /// 目印があるので記録ポーリング（`stringForRecord`）はこれを履歴に積まない。
    func writeForPaste(_ text: String) {
        pasteboard.clearContents()
        pasteboard.setString(text, forType: .string)
        pasteboard.setString(text, forType: Self.selfWriteType)
    }
}
