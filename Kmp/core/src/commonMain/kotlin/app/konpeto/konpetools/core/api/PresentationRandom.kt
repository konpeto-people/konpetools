package app.konpeto.konpetools.core.api

// LT-System のトークン・id 生成の移植（Swift `PresentationRandom` の契約写し）。
// 乱数は CSPRNG 必須。トークンは推測不能性が安全の前提なので疑似乱数（xorshift 等）の混用を認めない。
// 実装候補（A の責任で選定・kb-kotlin-native に経緯記載）:
//   - core に置いたまま `platform.posix.arc4random_buf` を叩く（core の platform import 特例を司会承認で可とするか）
//   - core.api の `SecureRandomSource` protocol を shell 側（bind/shell の SecRandomCopyBytes）で実装し注入する
// どちらの場合も「テストでは固定シード注入」「本番は CSPRNG」の形を保つ。

/** CSPRNG ソースの注入穴（既定実装の選択は上記コメント参照）。 */
fun interface SecureRandomSource {
    /** [count] バイトの暗号安全乱数を書き込む（失敗環境では回復不能なので throw/crash で見せる）。 */
    fun fill(count: Int): ByteArray
}

/** トークン・id 生成。 */
object PresentationRandom {
    /** 128bit。base64url で 22 文字。以上は QR が読みづらくなるだけ。 */
    const val TOKEN_BYTES: Int = 16

    /** CSPRNG バイト列（注入された [source] 経由）。 */
    var source: SecureRandomSource = SecureRandomSource { TODO("P1-A") }

    /** 4 ロール URL のトークン。base64url（パディング除去）。TS `newToken()` と同じ字母・長さ。 */
    fun newToken(): String {
        TODO("P1-A")
    }

    /** 形だけ見る検査（タイミンセーフ比較の手前で落とす用。null は false）。22 字・字母 `[A-Za-z0-9-_]`。 */
    fun isTokenShape(s: String?): Boolean {
        TODO("P1-A")
    }

    /** `c_xxxxxxxxxxxx` 形式の短い id。6 バイトを 1 バイト 2 桁 base36（padStart）で並べた 12 字・字母 `[0-9a-z]`。 */
    fun newId(prefix: String): String {
        TODO("P1-A")
    }
}
