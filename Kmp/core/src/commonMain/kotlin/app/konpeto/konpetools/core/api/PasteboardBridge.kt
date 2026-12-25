package app.konpeto.konpetools.core.api

/**
 * ペーストボードの抽象。**OS 差分の唯一の穴**（D-7。Swift `PasteboardBridge` の契約写し）。
 * 実装はシェル側（macOS では NSPasteboard を包った型）。Core は形だけを定義する。
 */
interface PasteboardBridge {
    /** ペーストボードが変化するごとに増える回数。変化検知の判定に使う（D-5）。 */
    val changeCount: Int

    /** 履歴に残すテキスト。記録すべきでない内容（シークレット等）なら null。 */
    fun stringForRecord(): String?

    /**
     * 履歴からペーストボードへ書き戻す（選んだ項目を貼るための口）。
     * 実装側は「自分の書き込み」であることを示す目印も一緒に載せること —
     * 記録ポーリングが自分の書き込みを履歴に再登録するループを防ぐ。
     */
    fun writeForPaste(text: String)
}
