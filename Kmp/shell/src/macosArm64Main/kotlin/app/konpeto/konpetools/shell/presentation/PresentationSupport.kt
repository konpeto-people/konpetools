@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.PresentationDefaults
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSUserDefaults
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.F_OK
import platform.posix.access
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.SEEK_END
import platform.posix.mkdir
import platform.posix.rename
import platform.posix.rewind
import platform.posix.strerror
import platform.posix.write
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import platform.posix.__error

// presentation パッケージ共通の素朴ヘルパ（`--lt-serve`（PresentationServe）と常駐ランタイム
// （PresentationRuntime）が**同じ byte 契約**で読む書き込み・パス解決・LAN IP を 1 本に集めた
// （P2-V A の常駐移植時に散在を避ける）。表示文言（out/err/banner）は各呼び出し側のまま。

// MARK: - パス解決（autosave / resume）

/** ホーム（env `HOME` 無ければ "." — CLI と常駐で同じ読み方）。 */
internal fun presentationHome(): String = getenv("HOME")?.toKString() ?: "."

/** 相対パスをホームから解決（絶対パスはそのまま）。 */
internal fun presentationResolveRelative(path: String): String =
    if (path.startsWith("/")) path else "${presentationHome()}/$path"

/** 既定の autosave ファイル（`PresentationDefaults.AUTOSAVE_RELATIVE_PATH` をホームから解決）。 */
fun presentationDefaultAutosaveFile(): String =
    presentationResolveRelative(PresentationDefaults.AUTOSAVE_RELATIVE_PATH)

// MARK: - ファイル I/O（同期・atomic。core の internal はモジュール境界で跨げないため shell 側）

/** ファイルを text で読む（存在しない・読めないなら null）。 */
internal fun presentationReadText(path: String): String? =
    presentationReadFileBytes(path)?.decodeToString()

/** ファイルを byte 列で読む（存在しない・読めないなら null）。 */
internal fun presentationReadFileBytes(path: String): ByteArray? {
    val fp = fopen(path, "rb") ?: return null
    try {
        if (fseek(fp, 0, SEEK_END) != 0) return null
        val size = ftell(fp)
        if (size < 0) return null
        rewind(fp)
        if (size == 0L) return ByteArray(0)
        val bytes = ByteArray(size.toInt())
        val n = bytes.usePinned { fread(it.addressOf(0), 1.convert(), size.convert(), fp) }.convert<Long>()
        if (n != size) return null
        return bytes
    } finally {
        fclose(fp)
    }
}

/** 成功時 null、失敗時「なぜ失敗したか」（Swift の throw の代わりに文言を返す）。 */
internal fun presentationWriteTextAtomic(path: String, text: String): String? {
    val dir = path.substringBeforeLast('/', "")
    if (dir.isNotEmpty() && access(dir, F_OK) != 0 && !presentationMkdirs(dir)) {
        return "ディレクトリを作れない: $dir"
    }
    val tmp = "$path.tmp"
    val bytes = text.encodeToByteArray()
    val fp = fopen(tmp, "wb") ?: return presentationIoError("fopen $tmp")
    try {
        val n = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), fp) }.convert<Int>()
        if (n != bytes.size) return presentationIoError("fwrite $tmp")
    } finally {
        fclose(fp)
    }
    if (rename(tmp, path) != 0) return presentationIoError("rename $tmp → $path")
    return null
}

/** mkdir -p（途中分込み。mode 0700 — autosave は司会トークンを含むので他ユーザーに読ませない）。 */
internal fun presentationMkdirs(path: String): Boolean {
    var current = if (path.startsWith("/")) "" else "."
    for (part in path.split("/")) {
        if (part.isEmpty()) continue
        current = "$current/$part"
        if (access(current, F_OK) != 0 && mkdir(current, 0x1c0.convert()) != 0 && access(current, F_OK) != 0) {
            return false
        }
    }
    return true
}

/** errno を「action（errno N: 文言）」形に（Swift の throw message 相当の調査可能性）。 */
internal fun presentationIoError(action: String): String {
    val e = __error()?.pointed?.value ?: 0
    val text = strerror(e)?.toKString()
    return "$action（errno $e${if (text != null) ": $text" else ""}）"
}

/** stderr に直接書く（K/N の print 経路は stdout 専用。終了報告の順序保証）。 */
internal fun presentationWriteStderr(s: String) {
    val bytes = s.encodeToByteArray()
    bytes.usePinned { write(2, it.addressOf(0), bytes.size.convert()) }
}

// MARK: - LAN IP

/**
 * LAN の IPv4。`en0` 優先、無ければ非 loopback IPv4 の fallback 選択（Swift `lanIPv4()` と同じ「1 個目」精神）。
 * `getifaddrs` は platform.darwin、IPv4 は byte 手書き整形（inet_ntop は klib 生成済みだが
 * AF_INET 専用なので engine と同じやり方で揃える）。IFF_UP/IFF_LOOPBACK は net/if.h の ABI 値
 * （platform klib に定数が生成されないためここに書く — 値は macOS ABI で固定）。
 */
internal fun presentationLanIPv4(): String? {
    memScoped {
        val holder = alloc<CPointerVar<ifaddrs>>()
        if (getifaddrs(holder.ptr) != 0) return null
        var fallback: String? = null
        var cur = holder.value
        while (cur != null) {
            val entry = cur.pointed
            val addr = entry.ifa_addr
            val flags = entry.ifa_flags.toULong()
            val name = entry.ifa_name?.toKString() ?: ""
            if (addr != null && addr.pointed.sa_family.toInt() == AF_INET &&
                flags and IFF_UP.toULong() != 0UL && flags and IFF_LOOPBACK.toULong() == 0UL
            ) {
                val b = addr.reinterpret<sockaddr_in>().pointed.sin_addr.s_addr.toInt()
                val ip = "${b and 0xff}.${(b shr 8) and 0xff}.${(b shr 16) and 0xff}.${(b ushr 24) and 0xff}"
                if (name == "en0") {
                    freeifaddrs(holder.value)
                    return ip // 有線/主インターフェース優先
                }
                if (fallback == null || ((name.startsWith("en") || name.startsWith("awdl")) && fallback.startsWith("utun"))) {
                    fallback = ip
                }
            }
            cur = entry.ifa_next
        }
        freeifaddrs(holder.value)
        return fallback
    }
}

/** net/if.h の ABI 定数（platform klib に生成されないため自前。macOS ABI で固定値）。 */
private const val IFF_UP = 0x1
private const val IFF_LOOPBACK = 0x8

// MARK: - funnel 証跡（presentationFunnelAttempted）

/**
 * funnel を「開けた試み」の証跡 plist（Swift `PresentationRuntime.funnelAttemptKey` と同名・同一 plist、
 * R3 で `--lt-serve` 側に導入済みの実装を常駐と共有に引き上げたもの）。
 * kill -9 / クラッシュでは stop() を通らず true が残る → **次回起動時に警告 + reset 提案**
 * （このフラグが唯一の公共安全側）。閉じた確認が取れたときだけ false にする（レビュー#2 の契約）。
 */
object PresentationFunnelEvidence {
    /** 証跡キー（Swift と同名。`--lt-serve` と常駐が同じ plist を読む）。 */
    private const val KEY = "presentationFunnelAttempted"

    /** 証跡の置き先。Swift 版 `UserDefaults.standard`（= bundle ID ドメイン）と同じ plist。 */
    private const val SUITE = "app.konpeto.konpetools"

    /** funnel を開いた試みが閉じられずに残っているか（起動時 checkFunnelLeak の読み取り）。 */
    fun leaked(): Boolean = NSUserDefaults(suiteName = SUITE).boolForKey(KEY)

    /** 証跡を付ける/消す。消すのは**閉じた確認が取れたときだけ**（閉じ損ないで消すと取り残しが無監視になる）。 */
    fun mark(tried: Boolean) {
        NSUserDefaults(suiteName = SUITE).setBool(tried, forKey = KEY)
    }
}
