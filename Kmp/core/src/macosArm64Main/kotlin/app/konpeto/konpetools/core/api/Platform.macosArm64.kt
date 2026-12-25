package app.konpeto.konpetools.core.api

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.F_OK
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.access
import platform.posix.arc4random_buf
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.system

// macOS 側の actual 実装（D-7 境界: platform.* を import してよいのはこのソースセットだけ。
// OS の穴は BSD 標準（posix stdio / mkdir / rename）だけを叩き、OS 固有型を common 側へ漏らさない）。

/** `$HOME` 環境変数をそのまま返す。未設定なら null。 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun defaultUserHome(): String? = getenv("HOME")?.toKString()

/**
 * `arc4random_buf`（CSPRNG 認証済み・司会承認済み特例）。
 * 全バイトを関数が埋め切る（部分充填は起きない）ため、成功失敗の戻り値はない —
 * Swift 側の `SecRandomCopyBytes` precondition と同じく「呼べば埋まる」前提で使う。
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun platformSecureBytes(count: Int): ByteArray {
    require(count >= 0) { "count は非負でなければならない: $count" }
    val bytes = ByteArray(count)
    if (count == 0) return bytes
    bytes.usePinned { pinned ->
        arc4random_buf(pinned.addressOf(0), count.convert())
    }
    return bytes
}

/** 途中分込みでディレクトリを作る（mkdir -p 相当）。既に存在すれば成功として true。 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun makeDirectories(path: String): Boolean {
    val segments = path.split("/").filter { it.isNotEmpty() }
    if (segments.isEmpty()) return pathExists(path)
    val absolute = path.startsWith("/")
    var current = if (absolute) "" else segments.first()
    val rest = if (absolute) segments else segments.drop(1)
    if (!absolute) {
        // 相対パスの先頭分（"." 等）は存在前提で素通し
        if (!pathExists(current) && mkdir(current, 0x1FFu.convert()) != 0 && !pathExists(current)) return false
    }
    for (seg in rest) {
        current = "$current/$seg"
        if (pathExists(current)) continue
        // mkdir 失敗でも後から存在する（競合作成）なら許す
        if (mkdir(current, 0x1FFu.convert()) != 0 && !pathExists(current)) return false
    }
    return pathExists(path)
}

@OptIn(ExperimentalForeignApi::class)
private fun pathExists(path: String): Boolean = access(path, F_OK) == 0

@OptIn(ExperimentalForeignApi::class)
internal actual fun readFileBytes(path: String): ByteArray? {
    val file = fopen(path, "rb") ?: return null
    try {
        if (fseek(file, 0, SEEK_END) != 0) return null
        val size = ftell(file)
        if (size < 0) return null
        if (fseek(file, 0, SEEK_SET) != 0) return null
        val out = ByteArray(size.toInt())
        if (out.isEmpty()) return out
        val read = out.usePinned { fread(it.addressOf(0), 1.convert(), size.convert(), file) }
        return if (read.convert<Long>() == size) out else null
    } finally {
        fclose(file)
    }
}

/** 一時ファイルへ書いて rename（Swift `.atomic` 書き込み相当。半成品を残さない）。 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun writeFileBytesAtomic(path: String, bytes: ByteArray): Boolean {
    val tmp = "$path.${tmpSalt}"
    val file = fopen(tmp, "wb") ?: return false
    val ok = try {
        if (bytes.isEmpty()) true
        else {
            val written = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), file) }
            written.convert<Long>() == bytes.size.toLong()
        }
    } finally {
        fclose(file)
    }
    if (!ok) {
        remove(tmp)
        return false
    }
    if (rename(tmp, path) != 0) {
        remove(tmp)
        return false
    }
    return true
}

/** プロセス内で一意な tmp ファイル后缀（同パス連写でも別 tmp になる）。 */
private val tmpSalt: String by lazy {
    platformSecureBytes(4).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}

/** `/tmp/<prefix>-<16hex>` を作る（テスト注入用。tmp なので衝突取りに不去）。 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun makeTempDirectory(prefix: String): String? {
    val hex = platformSecureBytes(8).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    val base = "/tmp/$prefix-$hex"
    if (!makeDirectories(base)) return null
    return base
}

/** ディレクトリを再帰的に消す（テスト後始末用）。失敗しても黙る。 */
internal actual fun removeRecursively(path: String) {
    // 事故防止: 絶対パスの /tmp 配下以外は触らない（テスト注入先は makeTempDirectory のみ）
    if (!path.startsWith("/tmp/")) return
    runCatching { system("/bin/rm -rf " + shellQuote(path)) }
}

private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"
