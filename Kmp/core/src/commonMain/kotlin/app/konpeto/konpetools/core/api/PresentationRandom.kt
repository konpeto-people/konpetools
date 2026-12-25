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

    /** CSPRNG バイト列（注入された [source] 経由）。既定 = platform の arc4random_buf（承認済み特例）。 */
    var source: SecureRandomSource = SecureRandomSource { count -> platformSecureBytes(count) }

    /** 4 ロール URL のトークン。base64url（パディング除去）。TS `newToken()` と同じ字母・長さ。 */
    fun newToken(): String =
        base64EncodeStandard(source.fill(TOKEN_BYTES))
            .replace('+', '-')
            .replace('/', '_')
            .replace("=", "") // base6url non-padding（TS と同じ。Swift の置換連鎖と同じ建て方）

    /** 形だけ見る検査（タイミンセーフ比較の手前で落とす用。null は false）。22 字・字母 `[A-Za-z0-9-_]`。 */
    fun isTokenShape(s: String?): Boolean {
        if (s == null || s.length != 22) return false // 字母チェックが ASCII のみなので UTF-16 長 == コードポイント数
        return s.all { it in TOKEN_ALPHABET }
    }

    /** `c_xxxxxxxxxxxx` 形式の短い id。6 バイトを 1 バイト 2 桁 base36（padStart）で並べた 12 字・字母 `[0-9a-z]`。 */
    fun newId(prefix: String): String {
        val out = StringBuilder(prefix).append('_')
        for (b in source.fill(6)) {
            out.append(b.toInt().and(0xFF).toString(36).padStart(2, '0'))
        }
        return out.toString()
    }

    private val TOKEN_ALPHABET: Set<Char> =
        ('A'..'Z').toSet() + ('a'..'z').toSet() + ('0'..'9').toSet() + setOf('-', '_')

    /** 標準 base64（パディング付き）。Swift `base64EncodedString()` と同じ出力（common に安定口が無いため自前）。 */
    private fun base64EncodeStandard(bytes: ByteArray): String {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val out = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i + 3 <= bytes.size) {
            val n = (bytes[i].toInt().and(0xFF) shl 16) or
                (bytes[i + 1].toInt().and(0xFF) shl 8) or
                (bytes[i + 2].toInt().and(0xFF))
            out.append(chars[n shr 18 and 63]).append(chars[n shr 12 and 63])
                .append(chars[n shr 6 and 63]).append(chars[n and 63])
            i += 3
        }
        when (bytes.size - i) {
            1 -> {
                val n = bytes[i].toInt().and(0xFF) shl 16
                out.append(chars[n shr 18 and 63]).append(chars[n shr 12 and 63]).append("==")
            }
            2 -> {
                val n = (bytes[i].toInt().and(0xFF) shl 16) or (bytes[i + 1].toInt().and(0xFF) shl 8)
                out.append(chars[n shr 18 and 63]).append(chars[n shr 12 and 63]).append(chars[n shr 6 and 63]).append('=')
            }
        }
        return out.toString()
    }
}
