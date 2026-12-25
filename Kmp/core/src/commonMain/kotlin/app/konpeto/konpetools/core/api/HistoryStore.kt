package app.konpeto.konpetools.core.api

/**
 * クリップボード履歴の保存庫。[HistoryItem] の追記・件数頭打ち・JSON 1 ファイル保存（D-4）。
 * Swift `HistoryStore` の契約写し。
 *
 * 列は新しい順（先頭が最新）。シェル側のメインスレッド（ポーリング Timer）からのみ触る前提。
 *
 * `history.json` 互換（Swift 版が書いたファイルが読めること・読み戻せること）:
 * - JSON 配列、要素は `{ "date": ISO8601, "text": ... }`（キーは sorted・prettyPrinted・エスケープは JS/JSON 標準）
 * - 読み込み失敗・JSON 壊れは空で開始（常駐アプリは起動が最優先）
 */
class HistoryStore(
    /** 保存ディレクトリ（POSIX パス文字列）。既定は [AppSettings.defaultSupportDirectory]。 */
    private val directory: String = defaultDirectory(),
    /** 件数上限。超過で古い尾を落とす。 */
    var maxCount: Int = AppSettings.DEFAULT_MAX_HISTORY_COUNT,
) {
    /** 現在の履歴。新しい順。 */
    var items: List<HistoryItem> = emptyList()
        private set

    /** 現在の件数。 */
    val count: Int get() = items.size

    /** 保存ファイルの完全パス。 */
    val fileURL: String get() = "$directory/${AppSettings.HISTORY_FILE_NAME}"

    /** 保存済み履歴を読み込む。**失敗・JSON 壊れは空で開始**。重複は読込時に最新だけ残して整える。 */
    fun load() {
        TODO("P1-A")
    }

    /**
     * テキストを履歴に追加する（**グローバル一意・move-to-front**）。追加したら即 save。
     * - 空 / 空白のみ → 追加しない（false）
     * - すでに先頭に同じテキスト → 何もしない（false）
     * - リスト中に同じテキスト → 古い位置を消して先頭に移動（true）
     * - どちらもでない → 先頭に挿入（true）
     */
    fun add(text: String): Boolean {
        TODO("P1-A")
    }

    /** 上限を変更する（設定 UI からのその場反映用）。縮小時は超過分を落として save。 */
    fun updateMaxCount(newMax: Int) {
        TODO("P1-A")
    }

    /** 全件を JSON に書き出す。書き込み失敗（権限・ディスク）は false を返すだけで落ちない。 */
    fun save(): Boolean {
        TODO("P1-A")
    }

    companion object {
        /** userHome が取れない環境でのフォールバック含む既定ディレクトリ解決（シェル注入を推奨）。 */
        fun defaultDirectory(): String =
            TODO("P1-A") // 実装責任: userHome の取得口（shell 側注入 or platform.home）を決めて埋める
    }
}
