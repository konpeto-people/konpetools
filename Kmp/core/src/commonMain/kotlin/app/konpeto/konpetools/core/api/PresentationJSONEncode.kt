package app.konpeto.konpetools.core.api

// **手書き JSON エンコーダ**（Swift `PresentationJSONEncode` の契約写し）。
// TS の `JSON.stringify` と**キー順・エスケープまで一致**させるため、標準の JSON シリアライザは
// 使わない（キー順と `/` エスケープが JS と違うのは実測済みの落とし穴・kb-presentation §7）。
// 各 encode は 1 行 JSON（pretty は export のときだけ [pretty] で整形する）。
// golden 検査: `doc/kb-presentation.md` §7 の TS 出力と byte 一致させること（check-api 側の契約）。

/** 手書き JSON エンコードの口（すべて TS 互換出力）。 */
object PresentationJSONEncode {
    /** JSON 文字列エスケープ（TS JSON.stringify と同じ字母・`\uXXXX` 形式）。 */
    fun string(s: String): String {
        TODO("P1-A")
    }

    /** 投稿・質問 1 件。`hidden` は true のときだけキーを出す。 */
    fun encode(v: PresentationItem): String {
        TODO("P1-A")
    }

    /** 議題 1 件。 */
    fun encode(v: PresentationTopic): String {
        TODO("P1-A")
    }

    /** 議題配列。 */
    fun topics(v: List<PresentationTopic>): String {
        TODO("P1-A")
    }

    /** 投稿配列。 */
    fun items(v: List<PresentationItem>): String {
        TODO("P1-A")
    }

    /** 上映射影（null キーは TS の省略規則に従う）。 */
    fun encode(v: PresentationOnairView): String {
        TODO("P1-A")
    }

    /** 上映参照。 */
    fun encode(v: PresentationOnairRef): String {
        TODO("P1-A")
    }

    /** 司会コントロール。 */
    fun encode(v: PresentationControl): String {
        TODO("P1-A")
    }

    /** 共有状態（`kind` は常にキーを出す）。 */
    fun encode(v: PresentationShare): String {
        TODO("P1-A")
    }

    /** 字幕 1 フレーム。 */
    fun encode(v: PresentationSubtitleFrame): String {
        TODO("P1-A")
    }

    /** 背景（raw 文字列を引用符付きで）。 */
    fun encode(v: PresentationTheme): String {
        TODO("P1-A")
    }

    /** トークン組。 */
    fun encode(v: PresentationTokens): String {
        TODO("P1-A")
    }

    /** セッション全体（autosave の `session`）。 */
    fun encode(v: PresentationSession): String {
        TODO("P1-A")
    }

    /** autosave.json の中身。 */
    fun encode(v: PresentationSnapshot): String {
        TODO("P1-A")
    }

    /** 上映配信状態。 */
    fun encode(v: PresentationDisplayState): String {
        TODO("P1-A")
    }

    /** 司会配信状態。 */
    fun encode(v: PresentationHostState): String {
        TODO("P1-A")
    }

    /** 参加者配信状態。 */
    fun encode(v: PresentationPadState): String {
        TODO("P1-A")
    }

    /** 4 ロール URL 群。 */
    fun encode(v: PresentationURLs): String {
        TODO("P1-A")
    }

    /** 生 JSON の書き戻し（signal 透過など。整数値は整数のまま出す）。 */
    fun encode(v: PresentationJSON): String {
        TODO("P1-A")
    }

    /** エクスポート時の整形（インデント 2 既定）。文字列リテラル内の `:` や `{` を壊さないこと。 */
    fun pretty(compact: String, indent: String = "  "): String {
        TODO("P1-A")
    }
}
