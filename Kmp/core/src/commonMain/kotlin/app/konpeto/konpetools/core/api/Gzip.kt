package app.konpeto.konpetools.core.api

// gzip 圧縮（Swift `PresentationServer.gzipIfSmaller` 対応・P2-A R2）。
// Swift は Apple Compression の raw deflate に gzip コンテナ（10 バイトヘッダ + CRC32 + 元サイズ）を
// 自前で被せていた（D-1 系方針: フレームワーク依存を避けるため）。Kotlin 側は同梱 platform.zlib の
// **gzip ラッパ（windowBits=31）**で一度に作る — 出力は有効な gzip なら十分（**圧縮結果の byte 一致は
// 契約しない**。検査は「content-encoding: gzip が付く・展開できる」を見る）。失敗時 null は
// 「生データに gzip ヘッダを被せない」ための安全弁（Swift と同じ理由: 小さい応答で強制すると ZlibError になる）。

/**
 * gzip 圧縮。platform 依存の穴は macosArm64Main の actual（platform.zlib）。
 * 失敗（zlib が初期化できない等）は null — 呼び出し側は無圧縮で出す。
 */
internal expect fun presentationGzip(data: ByteArray): ByteArray?

/** 圧縮して**元のほうが小さいなら null**（呼ぶ側はヘッダを付けない判断に使う。Swift と同じ契約）。 */
internal fun presentationGzipIfSmaller(data: ByteArray): ByteArray? =
    presentationGzip(data)?.let { if (it.size < data.size) it else null }
