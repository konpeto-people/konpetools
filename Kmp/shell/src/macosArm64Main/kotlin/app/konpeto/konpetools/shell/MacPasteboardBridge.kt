// クリップボード結線（所有: 司会・P2 移植順の先頭「クリップボード記録」）。
// Swift 側の対応物: Sources/MacPasteboard.swift + ClipboardHistoryModule.swift + PasteEngine.swift。
// core の PasteboardBridge / HistoryStore 契約（D-5 / D-4 の写し）のシェル側実装在这里。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.core.api.PasteboardBridge
import platform.AppKit.NSPasteboard

/// NSPasteboard.general を包った `PasteboardBridge`（Swift MacPasteboard の写し）。
///
/// - `org.nspasteboard.ConcealedType`（パスワード等）/ `TransientType`（一時データ）が
///   載ったコピーは**記録しない**（D-5 の秘匿規約）
/// - 自書き込み目印 `<bundleID>.self` type を一緒に載せ、読み取り側でそれを除外して
///   「自分の書き込みを自分の履歴に再登録するループ」を防ぐ
object MacPasteboardBridge : PasteboardBridge {

    private val skipTypes: List<String> = listOf(
        "org.nspasteboard.ConcealedType",
        "org.nspasteboard.TransientType",
    )

    /** 自書き込み目印。本番 bundle ID 由来（Swift AppIdentity.bundleID と同形式）。 */
    private const val SELF_WRITE_TYPE = "app.konpeto.konpetools.self"

    /// システム共有の一般ペーストボード。stored property に持たずゲッタで毎回引く
    /// （Swift 側コメントと同じ理由: プロセスライフサイクルに対する安全側）。
    private val pasteboard: NSPasteboard get() = NSPasteboard.generalPasteboard

    override val changeCount: Int get() = pasteboard.changeCount.toInt()

    override fun stringForRecord(): String? {
        // 自書き込み目印付き = 履歴からの書き戻し。記録しない（ループ防止）
        if (pasteboard.availableTypeFromArray(listOf(SELF_WRITE_TYPE)) != null) return null
        // 秘匿・一時タイプ混在のコピーは記録しない
        if (pasteboard.availableTypeFromArray(skipTypes) != null) return null
        return pasteboard.stringForType("public.utf8-plain-text")
    }

    override fun writeForPaste(text: String) {
        pasteboard.clearContents()
        pasteboard.writeObjects(listOf(text))
        // 目印は空文字でない値で載せる（type の存在そのものを判定に使うが、値も正直に）
        pasteboard.setString("konpetools", forType = SELF_WRITE_TYPE)
    }
}
