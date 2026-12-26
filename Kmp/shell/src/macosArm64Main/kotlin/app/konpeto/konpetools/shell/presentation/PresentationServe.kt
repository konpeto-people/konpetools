@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell.presentation

import app.konpeto.konpetools.core.api.HttpListenException
import app.konpeto.konpetools.core.api.PRESENTATION_CMD_TIMEOUT_MS
import app.konpeto.konpetools.core.api.PresentationApi
import app.konpeto.konpetools.core.api.PresentationDefaults
import app.konpeto.konpetools.core.api.PresentationHTTPReply
import app.konpeto.konpetools.core.api.PresentationReplyBody
import app.konpeto.konpetools.core.api.PresentationState
import app.konpeto.konpetools.core.api.PresentationStaticProvider
import app.konpeto.konpetools.core.api.PresentationURLString
import app.konpeto.konpetools.core.api.parsePresentationJSON
import app.konpeto.konpetools.core.api.presentationBatteryWarning
import app.konpeto.konpetools.core.api.presentationCloseFunnel
import app.konpeto.konpetools.core.api.presentationOpenFunnel
import app.konpeto.konpetools.core.api.presentationRun
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSBundle
import platform.Foundation.NSUserDefaults
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.F_OK
import platform.posix.SIGINT
import platform.posix.SIGTERM
import platform.posix.SEEK_END
import platform.posix.__error
import platform.posix.access
import platform.posix.fclose
import platform.posix.fflush
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseek
import platform.posix.ftell
import platform.posix.fwrite
import platform.posix.getenv
import platform.posix.mkdir
import platform.posix.rename
import platform.posix.rewind
import platform.posix.signal
import platform.posix.strerror
import platform.posix.usleep
import platform.posix.write
import platform.posix.sockaddr
import platform.posix.sockaddr_in
import kotlin.concurrent.AtomicInt
import kotlin.system.exitProcess

// `konpeShell --lt-serve` — プレゼンサーバのヘッドレスモード（Swift `PresentationServe.swift` の R1/R3 ポート）。
// banner / 終了時文言は **Swift と byte 一致**（scripts/lt-check が stdout を検査する契約）。
// R3 で `--funnel`（tailscale 子プロセス）・バッテリー警告（pmset）・`--open`（ブラウザ起動）を移植した。
// 残る差分は設定タブフォールバックのみ（kexe に設定 UI が無い。env PUBLIC_BASE_URL で同じことができる）。
//
// 契約（Swift と同じ）: 終了時に必ず (1) autosave を 1 個書く。(2) 終了は SIGINT/SIGTERM の 1 経路。
// (3) funnel を試みた回は終了時に必ず閉じに行き、**閉じた確認が取れたときだけ**証跡フラグを消す
//     （kill -9 で死んだら次回 GUI 起動時に Swift 側 checkFunnelLeak が同じフラグから警告する）。
// R8 の教訓: bind 失敗は同期 throw → 「プレゼンツールサーバ起動失敗」を出して exit 1
// （起動できた顔で死んでいる状態を作らない）。

/** funnel 開試行の証跡キ（Swift `PresentationRuntime.funnelAttemptKey` と同名・同一 plist）。 */
private const val FUNNEL_ATTEMPT_KEY = "presentationFunnelAttempted"

/** 証跡の置き先。Swift 版 `UserDefaults.standard`（= bundle ID ドメイン）と同じ plist（uimods PreferencesStore と同じ狙い）。 */
private const val PREFS_SUITE = "app.konpeto.konpetools"

/** 証跡: funnel を開いた試みがあるか。閉じた確認が取れたときだけ false にする（レビュー#2 の契約）。 */
private fun markFunnelAttempt(tried: Boolean) {
    NSUserDefaults(suiteName = PREFS_SUITE).setBool(tried, forKey = FUNNEL_ATTEMPT_KEY)
}

/** シグナル受け取り（staticCFunction はキャプチャ不可なのでファイルスコープの共有セルに書く）。 */
private val serveSignal = AtomicInt(0)

private val serveSignalTrap = staticCFunction { sig: Int ->
    serveSignal.value = sig
}

/**
 * ヘッドレスモードの入口。返さない（exitProcess で終わる）。
 * 結線例（Main.kt・司会作業）: `if ("--lt-serve" in args) PresentationServe.run(args)`
 */
object PresentationServe {
    fun run(args: List<String>): Nothing {
        // 設定は CLI でも効く（env > 引数 > 既定）。検査は env で全既定を上書くので不変
        val port = resolvePort(args)

        // 当日の保険: 電源（caffeinate -s が効かない条件を正直に叫ぶ）。pmset 不在の環境では沈黙
        val notices = mutableListOf<String>()
        presentationBatteryWarning(::presentationRun)?.let { notices.add(it) }

        // funnel は `--funnel` のときだけ。**失敗しても落とさない**（開会 5 分前に落ちるのが一番痛い）
        val wantFunnel = args.contains("--funnel")
        var funnelURL: String? = null
        if (wantFunnel) {
            markFunnelAttempt(true) // 証跡: kill -9 で死んだら次回 GUI 起動時に警告（Swift と同 plist）
            val opened = presentationOpenFunnel(::presentationRun, port)
            funnelURL = opened.url
            if (funnelURL == null) {
                markFunnelAttempt(false) // 開けていない
                out("\n⚠ --funnel: funnel を開けなかったので LAN IP のまま続けます\n   ${opened.reason}\n")
            }
        }

        // base: `--funnel` > PUBLIC_BASE_URL > LAN IP 自動（kexe は設定タブを持たないため設定フォールバック無し）
        val base = resolveBase(port, env("PUBLIC_BASE_URL"), funnelURL)

        val state = PresentationState(base.url)
        resumePath(args)?.let { resume(state, it, base.url) }

        // 空値・非数は既定に落ちる（Swift `Int(env ?? "") ?? 10` と同じ読み方）
        val server = PresentationServer(
            state, port, BundleWebStaticProvider(),
            ratePerMin = env("RATE_LIMIT_PER_MIN")?.toIntOrNull() ?: PresentationApi.RATE_PER_MIN_DEFAULT,
            subtitleRatePerMin = env("SUBTITLE_RATE_PER_MIN")?.toIntOrNull() ?: PresentationApi.SUBTITLE_RATE_PER_MIN_DEFAULT,
        )

        // 60 秒ごとの autosave（唯一の保存。終了と同じ経路・同じファイル）。
        // env AUTOSAVE があればそれが絶対（0 で off / <path> で書き先）。
        // 注意: addTimer はサーバスレッド起動時に確定するため **start() 前**に積むこと
        // （PresentationServer.addTimer の不変条件。P2 実走スモークでクラッシュ確認済みの再発防止）
        val autosaveFile = autosavePath()
        if (autosaveFile != null) {
            server.addTimer(PresentationDefaults.AUTOSAVE_EVERY_MS) { save(state, autosaveFile) }
        }

        try {
            server.start()
        } catch (e: HttpListenException) {
            err("プレゼンツールサーバ起動失敗: ${e.message}\n")
            exitProcess(1)
        } catch (e: Throwable) {
            err("プレゼンツールサーバ起動失敗: ${e.message ?: e}\n")
            exitProcess(1)
        }

        // SIGINT / SIGTERM 受け付け（K/N には DispatchSource が無いので signal() + 輪番起床で拾う）
        signal(SIGINT, serveSignalTrap)
        signal(SIGTERM, serveSignalTrap)

        banner(state, port, base, notices, wantFunnel, funnelURL, autosaveFile, openRequested(args))

        // dispatchMain 相当: シグナルまで sleep 輪番（fflush 済みの stdout に BASE 行を足す — 検査の入口）
        out("BASE=http://localhost:$port\n")
        while (serveSignal.value == 0) {
            usleep(200_000u)
        }

        // 終了（1 経路）: サーバ停止 → 保存（同期・無言）→ funnel 確認 → 報告 → exit。
        // Swift と同じ順序: funnel の報告行が先、保存した行が後。司会 URL をもう一度出さない
        server.stop()
        val saved = save(state, autosaveFile)
        // 外部公開（試みたなら必ず確認しに行く）。証跡は**閉じた確認が取れたときだけ**消す
        // （閉じ損ないで消すと開いたままの funnel が次回起動警告から消える — レビュー#2）
        if (wantFunnel) {
            val closed = presentationCloseFunnel(::presentationRun)
            out("  ${closed.report}\n")
            if (closed.closed) markFunnelAttempt(false)
        }
        out(if (saved != null) "\n保存した: $saved\n" else "\n保存しませんでした（AUTOSAVE=0）\n")
        exitProcess(0)
    }

    // MARK: - 引数・環境

    private fun env(name: String): String? = getenv(name)?.toKString()

    private fun resolvePort(args: List<String>): Int {
        env("PORT")?.toIntOrNull()?.let { return it.coerceIn(PresentationDefaults.PORT_RANGE) }
        val i = args.indexOf("--port")
        if (i >= 0 && i + 1 < args.size && !args[i + 1].startsWith("--")) {
            args[i + 1].toIntOrNull()?.let { return it.coerceIn(PresentationDefaults.PORT_RANGE) }
        }
        return PresentationDefaults.PORT
    }

    // MARK: - 保存

    /** `AUTOSAVE=0` で無効 / `AUTOSAVE=<path>` で書き先。空値は既定（TS/Swift と同じ方向）。 */
    private fun autosavePath(): String? {
        val raw = env("AUTOSAVE") ?: return defaultAutosaveFile()
        if (raw == "0") return null
        if (raw.isEmpty()) return defaultAutosaveFile()
        return resolveRelative(raw)
    }

    private fun defaultAutosaveFile(): String =
        resolveRelative(PresentationDefaults.AUTOSAVE_RELATIVE_PATH)

    private fun resolveRelative(path: String): String =
        if (path.startsWith("/")) path else "${home()}/$path"

    private fun home(): String = env("HOME") ?: "."

    /** 同期で 1 個書く。**非同期書き込みは exit に間に合わず嘘の成功報告になる**（TS 実測の回帰） */
    private fun save(state: PresentationState, file: String?): String? {
        if (file == null) return null
        val error = writeTextAtomic(file, state.autosaveJSON())
        if (error != null) {
            err("  ✗ 保存に失敗した: $file（$error）\n")
            return null
        }
        return file
    }

    // MARK: - resume

    /** `--resume <path>`（次トークンが `--` で始まるなら無視）または env `RESUME` */
    private fun resumePath(args: List<String>): String? {
        val i = args.indexOf("--resume")
        if (i >= 0 && i + 1 < args.size && !args[i + 1].startsWith("--")) return resolveRelative(args[i + 1])
        val raw = env("RESUME")
        if (!raw.isNullOrEmpty()) return resolveRelative(raw)
        return null
    }

    /** 復旧。**base はその回のものへ差し替える**（会場が変わればホストも変わる。昨日の QR は配れない）。 */
    private fun resume(state: PresentationState, path: String, baseURL: String) {
        if (access(path, F_OK) != 0) {
            err("resume ファイルが見つからない: $path\n")
            exitProcess(1)
        }
        val text = readText(path)
        val restored = text?.let { parsePresentationJSON(it) }?.let { state.fromSnapshot(it) }
        if (restored == null) {
            err("resume できない（form が違うか壊れている）: $path\n")
            exitProcess(1)
        }
        state.setSession(restored.copy(baseUrl = baseURL))
        val moved = restored.baseUrl.isNotEmpty() && restored.baseUrl != baseURL
        out("resume: $path  (seq ${restored.seq}, items ${restored.items.size})" +
            (if (moved) "  (base は ${restored.baseUrl} → $baseURL)" else "") + "\n")
    }

    // MARK: - base URL（Swift resolveBase の R1 版 — 設定フォールバックなし）

    private class Base(val url: String, val label: String, val warnings: List<String>)

    private val localPattern = Regex("^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?$")

    private fun resolveBase(port: Int, rawEnv: String?, funnelURL: String? = null): Base {
        // funnel が開けていればそれが base（会場外からも開ける唯一の形。他の候補より勝る）
        if (funnelURL != null) return Base(funnelURL, "--funnel が開いた URL", emptyList())
        val envValue = PresentationURLString.normalizedBase(rawEnv ?: "")
        if (envValue.isEmpty()) {
            val ip = lanIPv4()
            if (ip != null) {
                return Base("http://$ip:$port", "自動（LAN IP）。同じ WiFi の参加者向け", emptyList())
            }
            return Base(
                "http://localhost:$port",
                "自動。**LAN IP が取れない**のでスマホからは開けません",
                listOf("⚠ LAN IP が取れません。環境変数 PUBLIC_BASE_URL で手入力ができます"),
            )
        }
        val secure = envValue.startsWith("https://")
        val tsnet = envValue.endsWith(".ts.net")
        val local = localPattern.containsMatchIn(envValue)
        val warnings = mutableListOf<String>()
        if (!secure && !local) {
            warnings.add(
                "⚠ base が http の外部アドレスです（$envValue）。この URL で開いた画面は\n" +
                    "    コピーと画面共有が動きません（ブラウザの secure context、つまり https か\n" +
                    "    localhost でしか許可されない）。司会だけは http://localhost:$port/h/… を開いてください",
            )
        }
        if (tsnet) {
            warnings.add(
                if (secure) {
                    "⚠ ts.net を base にしています。これは **Tailscale の名前**です。会場の普通のスマホに出すなら\n" +
                        "     `--funnel` を付けてください（外部に公開します）。tailnet 加入者だけならこのままで開けられます"
                } else {
                    "⚠ ts.net は https で書いてください（`https://${envValue.replace(Regex("^https?://"), "")}`）。Funnel が TLS を終端します"
                },
            )
        }
        return Base(envValue, "環境変数 の PUBLIC_BASE_URL", warnings)
    }

    /** 司会画面をブラウザで開く指定。`--no-open` が `--open` に勝つ（ssh・ヘッドレス・検査が押さえられる） */
    private fun openRequested(args: List<String>): Boolean =
        !args.contains("--no-open") && args.contains("--open")

    // MARK: - 起動 banner（Swift banner() の byte 写し）

    private fun banner(
        state: PresentationState,
        port: Int,
        base: Base,
        notices: List<String>,
        funnelWanted: Boolean,
        funnelURL: String?,
        autosaveFile: String?,
        open: Boolean,
    ) {
        val t = state.session.tokens
        val participant = "${base.url}/p/${t.p}"

        var text = "\n" +
            "座談会サーバ  http://localhost:$port/\n" +
            "\n" +
            "  base    ${base.url}     ← ${base.label}"
        val all = base.warnings + notices
        if (all.isNotEmpty()) {
            text += "\n\n" + all.joinToString("\n") { "  $it" }
        }
        text += "\n  参加者  $participant     ← ★QR はこれ。開会直前にこの場で撮ってもらう（URL は毎回変わる）" +
            "\n  上映    ${base.url}/d/${t.d}" +
            "\n  司会    ${base.url}/h/${t.h}     ← ★これだけは画面にも他人にも出さない"
        out(text + "\n")

        // open は banner の後（banner 本文を先に Flush して open の実行時間を待たせない）。
        // 開くのは **司会 URL を localhost** で。base が LAN IP の http でも localhost
        // （コピーと画面共有は secure context 限定、LAN IP の http だとボタンが黙って死む）。
        // `open` コマンドが無ければ落ちず手で開く URL を出す
        if (open) {
            val hostLocal = "http://localhost:$port/h/${t.h}"
            val opened = presentationRun(listOf("open", hostLocal), PRESENTATION_CMD_TIMEOUT_MS).code == 0
            out(if (opened) {
                "          ✔ localhost で開いた（ウィンドウに出なければ上の URL をブラウザへ）\n"
            } else {
                "          ⚠ ブラウザを開けなかった。$hostLocal を手で開いて\n"
            })
        }

        val funnelLine = if (funnelURL != null) {
            "funnel: 開いています $funnelURL（Ctrl-C で閉じます）"
        } else if (funnelWanted) {
            "funnel: 開けませんでした（上の警告を見て）。今は LAN IP 版で運用できます"
        } else {
            "funnel: 閉じています（外部に公開するときだけ `--funnel`）"
        }
        val saveLine = autosaveFile?.let { "60 秒ごとに $it へ自動保存。Ctrl-C でも同じファイルを書きます" }
            ?: "自動保存は off（AUTOSAVE=0）"
        out(
            "  マイク  ${base.url}/m/${t.m}     ← 字幕をつけるならここで開く（マイクは https か localhost でしか開けない）\n" +
                "\n" +
                "  $funnelLine\n" +
                "  $saveLine\n" +
                "  蓋を閉じるとスリープします。AC 電源 + 蓋を開けたまま。開発でブラウザを別に開くなら http://localhost:$port\n" +
                "\n",
        )
    }

    // MARK: - I/O 小道具（shell 側の穴 — core の internal は跨げない）

    /** stdout はリダイレクト時にブロック buffered。検査が待てるように each line でフラッシュする。 */
    private fun out(s: String) {
        print(s)
        fflush(null)
    }

    /** stderr は write(2) に直接書く（K/N の print 経路は stdout 専用。終了報告の順序保証）。 */
    private fun err(s: String) {
        val bytes = s.encodeToByteArray()
        bytes.usePinned { write(2, it.addressOf(0), bytes.size.convert()) }
        fflush(null)
    }

    // MARK: - ファイル I/O（同期・atomic。core の internal ヘルパはモジュール境界で跨げないため shell 側）

    private fun readText(path: String): String? {
        val fp = fopen(path, "rb") ?: return null
        try {
            if (fseek(fp, 0, SEEK_END) != 0) return null
            val size = ftell(fp)
            if (size < 0) return null
            rewind(fp)
            if (size == 0L) return ""
            val bytes = ByteArray(size.toInt())
            val n = bytes.usePinned { fread(it.addressOf(0), 1.convert(), size.convert(), fp) }.convert<Long>()
            if (n != size) return null
            return bytes.decodeToString()
        } finally {
            fclose(fp)
        }
    }

    /** 成功時 null、失敗時「なぜ失敗したか」（Swift の throw の代わりに文言を返す）。 */
    private fun writeTextAtomic(path: String, text: String): String? {
        val dir = path.substringBeforeLast('/', "")
        if (dir.isNotEmpty() && access(dir, F_OK) != 0 && !mkdirs(dir)) {
            return "ディレクトリを作れない: $dir"
        }
        val tmp = "$path.tmp"
        val bytes = text.encodeToByteArray()
        val fp = fopen(tmp, "wb") ?: return ioError("fopen $tmp")
        try {
            val n = bytes.usePinned { fwrite(it.addressOf(0), 1.convert(), bytes.size.convert(), fp) }.convert<Int>()
            if (n != bytes.size) return ioError("fwrite $tmp")
        } finally {
            fclose(fp)
        }
        if (rename(tmp, path) != 0) return ioError("rename $tmp → $path")
        return null
    }

    /** mkdir -p（途中分込み。mode 0700 — autosave は司会トークンを含むので他ユーザーに読ませない）。 */
    private fun mkdirs(path: String): Boolean {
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

    private fun ioError(action: String): String {
        val e = __error()?.pointed?.value ?: 0
        val text = strerror(e)?.toKString()
        return "$action（errno $e${if (text != null) ": $text" else ""}）"
    }

    // MARK: - LAN IP

    /**
     * LAN の IPv4。`en0` 優先、無ければ非 loopback IPv4 の fallback 選択（Swift `lanIPv4()` と同じ「1 個目」精神）。
     * `getifaddrs` は platform.darwin、IPv4 は byte 手書き整形（inet_ntop は klib 生成済みだが
     * AF_INET 専用なので engine と同じやり方で揃える）。IFF_UP/IFF_LOOPBACK は net/if.h の ABI 値
     * （platform klib に定数が生成されないためここに書く — 値は macOS ABI で固定）。
     */
    @OptIn(ExperimentalForeignApi::class)
    private fun lanIPv4(): String? {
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
                    if (fallback == null || ((name.startsWith("en") || name.startsWith("awdl")) && fallback!!.startsWith("utun"))) {
                        fallback = ip
                    }
                }
                cur = entry.ifa_next
            }
            freeifaddrs(holder.value)
            return fallback
        }
    }
}

/** kexe/app bundle の `PresentationWeb/` からページと静的ファイルを配る提供者（Swift serveStatic 対応）。 */
@OptIn(ExperimentalForeignApi::class)
private class BundleWebStaticProvider : PresentationStaticProvider {
    /** bundle の Resources 配下。素の kexe 実行（バンドル外）なら null → 501 を返す。 */
    private val webRoot: String? = NSBundle.mainBundle.resourcePath?.let { "$it/PresentationWeb" }

    override fun indexPage(): PresentationHTTPReply {
        val root = webRoot
        val data = root?.let { readFileBytes("$it/index.html") }
        if (data == null) return missingBuild()
        return PresentationHTTPReply(
            200, listOf("content-type" to "text/html; charset=utf-8"),
            PresentationReplyBody.Bytes(data),
        )
    }

    override fun asset(parts: List<String>): PresentationHTTPReply {
        val relative = parts.drop(1) // parts[0] == "assets"
        if (relative.isEmpty() || relative.any { it == "." || it == ".." || it.startsWith("/") }) return notFound()
        val root = webRoot ?: return missingBuild()
        val file = "$root/assets/${relative.joinToString("/")}"
        // 解決後のパスが PresentationWeb の配下であることを確認（名前に `..` を含むファイルの保険 — Swift と同じ）
        if (!file.startsWith("$root/assets/")) return notFound()
        val data = readFileBytes(file) ?: return notFound()
        val ext = relative.last().substringAfterLast('.', "")
        return PresentationHTTPReply(
            200,
            listOf("content-type" to contentType(ext), "cache-control" to "no-cache"),
            PresentationReplyBody.Bytes(data),
        )
    }

    private fun notFound(): PresentationHTTPReply = PresentationHTTPReply(
        404, listOf("content-type" to "text/plain; charset=UTF-8"),
        PresentationReplyBody.Bytes(PresentationApi.NOT_FOUND_BODY.encodeToByteArray()),
    )

    private fun missingBuild(): PresentationHTTPReply {
        val path = webRoot?.let { "$it/index.html" } ?: "PresentationWeb/index.html"
        return PresentationHTTPReply(
            501, listOf("content-type" to "text/plain; charset=UTF-8"),
            PresentationReplyBody.Bytes("ビルドが見つからない（$path）\n".encodeToByteArray()),
        )
    }

    /** 拡張子 → content-type（Swift contentType(for:) の 1:1）。 */
    private fun contentType(ext: String): String = when (ext.lowercase()) {
        "html" -> "text/html; charset=utf-8"
        "js", "mjs" -> "text/javascript; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "ico" -> "image/x-icon"
        "json" -> "application/json; charset=utf-8"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }

}

// --- ファイルスコープのヘルパ ---------------------------------------------------------------

/** ファイルを byte 列で読む（存在しない・読めないなら null）。 */
@OptIn(ExperimentalForeignApi::class)
private fun readFileBytes(path: String): ByteArray? {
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

/** net/if.h の ABI 定数（platform klib に生成されないため自前。macOS ABI で固定値）。 */
private const val IFF_UP = 0x1
private const val IFF_LOOPBACK = 0x8
