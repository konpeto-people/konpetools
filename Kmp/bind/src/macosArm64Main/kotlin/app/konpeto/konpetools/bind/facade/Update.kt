@file:OptIn(ExperimentalForeignApi::class) // fopen/stat 等の cinterop 使用（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import platform.posix.F_OK
import platform.posix.access
import platform.posix.closedir
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.fgets
import platform.posix.mkdir
import platform.posix.opendir
import platform.posix.readdir

/// 自己アップデート実行口（R6 Swift `Updater.swift` の bind 対応物・P2-R3）。
///
/// Swift との対応（正は `Sources/Updater.swift`・読み取り専用）:
/// - 確認: `GET {api}/releases/latest`（curl。Swift は URLSession。K/N の Foundation klib は
///   NSURLSession の生成が薄く NSTask が使えないため、本番 Swift と同じ**macOS ネイティブ CLI**
///   （curl/ditto/codesign/PlistBuddy）を `runToolImpl`（popen）で叩く。外部依存は増やさない）
/// - 検証: **sha は無い**（本番方針「署名がそのまま完全性検証」・feasibility-self-update）。
///   zip 内 bundle の `CFBundleShortVersionString` == 約束版数 → `codesign --verify --strict`
///   → `codesign -dvv` の **行頭一致で TeamIdentifier** 照合（Swift と同じ 3 段）。
/// - 適用: Swift の使い捨て swap スクリプト（旧 process 終了待ち → 同一ボリューム mv 二段 →
///   復元フォールバック → open 再起動 → `.konpetools-update.log`）を [renderSwapScript] で再現。
///
/// **安全装置（本番置き換えをデモで絶対に実行しない・BindLaunchAgent と同じ流儀）**:
/// - [installSwap] は **dryRun 既定 true**（true の間は apply.sh を生成も実行もしない・文言返却のみ）
/// - 対象 bundle が**本番パス（名前に依存せず末尾 `/KonpeTools.app` を常に拒否**）なら
///   dryRun でも実モードでも**常に拒否**。解放フラグのようなものは作らない（LaunchAgent の
///   本番 ID 拒否と同じ）。本番適用経路は当面 Swift Updater が担い、K/N 側が本番パスを
///   書き換える日は来ない設計にする（R3 方針・司会報告 §）。
/// - パスに `'` を含む場合は拒否（Swift と同じ。スクリプトのシングルクォート壊れ防止）
object BindUpdate {

    /** 本番アプリバンドルの末端名（この名前の先を [installSwap] は常に拒否する）。 */
    const val PRODUCTION_BUNDLE_NAME: String = "KonpeTools.app"

    /** GitHub Releases API の最新リリース応答から取れた最小情報（core `ReleaseInfo` への写し元）。 */
    data class AssetRef(val name: String, val browserDownloadUrl: String)
    data class Release(val tagName: String, val assets: List<AssetRef>)

    /** API 取得結果。HTTP 状態とトランスポート失敗を型で分岐できる（Swift の .failed 系相当）。 */
    sealed interface FetchResult {
        /** 200 + body（JSON 文字列）。 */
        data class Ok(val body: String) : FetchResult
        /** 200 以外の HTTP（403 rate limit 等）。body は先頭 200 字（診断用）。 */
        data class HttpStatus(val status: Int, val bodyPreview: String) : FetchResult
        /** 通信自体の失敗（DNS/接続/タイムアウト/curl 不在）。 */
        data class Transport(val reason: String) : FetchResult
    }

    /** 検証結果（Swift apply の throw 分岐の対応物）。 */
    sealed interface VerifyResult {
        data object Ok : VerifyResult
        /** zip 内 bundle の版数が約束と違う（取り違え防止・Swift 検証 1）。 */
        data class VersionMismatch(val actual: String?) : VerifyResult
        /** codesign --verify --strict 失敗（署名なし/壊れ・Swift 検証 2）。 */
        data class SignatureFailed(val detail: String) : VerifyResult
        /** TeamIdentifier が正式署名と不一致（Swift 検証 3）。 */
        data class TeamMismatch(val actualTeamId: String?) : VerifyResult
    }

    /** スワップ実行結果。 */
    sealed interface SwapResult {
        /** 安全装置による拒否（理由を必ず列挙。dryRun でも本番パスはここ）。 */
        data class Rejected(val reasons: List<String>) : SwapResult
        /** dry-run: 生成されるスクリプト文本のみ返却（ファイルも一切書かない）。 */
        data class Planned(val script: String, val reasons: List<String> = emptyList()) : SwapResult
        /** 実モード（非本番のみ到達可）: apply.sh を書き同期実行した結果。 */
        data class Applied(val exitCode: Int, val output: String, val scriptPath: String) : SwapResult
    }

    /** 本番パスか（`KonpeTools.app` を名前で常に拒否・場所を問わない）。 */
    fun isProductionBundlePath(bundlePath: String): Boolean =
        bundlePath.removeSuffix("/").endsWith("/$PRODUCTION_BUNDLE_NAME") ||
            bundlePath == PRODUCTION_BUNDLE_NAME

    // ---- 1) リリース確認（GitHub API 互換 JSON を GET） ----

    /**
     * `GET url`（curl・`--max-time` 既定 30s）。`Accept`/`User-Agent` ヘッダは Swift と同形。
     * 末尾行に HTTP code を付けて返す（curl `-w '%{http_code}'`）。
     */
    fun fetchRelease(url: String, currentVersion: String, timeoutSec: Int = 30): FetchResult {
        val run = runToolImpl(
            "/usr/bin/curl",
            listOf(
                "-sS", "--max-time", timeoutSec.toString(),
                "-H", "Accept: application/vnd.github+json",
                "-H", "User-Agent: KonpeTools/$currentVersion",
                "-w", "\n%{http_code}",
                url,
            ),
        )
        if (run.output.isBlank()) {
            return FetchResult.Transport("curl exit=${run.exitCode}: 応答なし")
        }
        // curl 失敗（6=DNS/7=接続/28=timeout）は exitCode 非 0 + stderr に理由。
        val nl = run.output.lastIndexOf('\n')
        val statusToken = if (nl >= 0) run.output.substring(nl + 1).trim() else run.output.trim()
        val body = if (nl >= 0) run.output.substring(0, nl) else ""
        val status = statusToken.toIntOrNull()
        if (status == null) {
            return FetchResult.Transport(run.output.trim().ifBlank { "curl exit=${run.exitCode}" })
        }
        return when (status) {
            200 -> FetchResult.Ok(body)
            0 -> FetchResult.Transport("接続失敗（curl status 0・exit=${run.exitCode}）: ${run.output.trim()}")
            else -> FetchResult.HttpStatus(status, body.take(200))
        }
    }

    /** API JSON 文字列 → [Release]（MiniJson・失敗 null＝更新しない側へ倒す）。 */
    fun releaseFromJson(text: String): Release? {
        val root = parseJson(text) as? Json.Obj ?: return null
        val tag = root.string("tag_name") ?: return null
        val assets = root.array("assets").mapNotNull { item ->
            val o = item as? Json.Obj ?: return@mapNotNull null
            val name = o.string("name") ?: return@mapNotNull null
            val url = o.string("browser_download_url") ?: return@mapNotNull null
            AssetRef(name, url)
        }
        return Release(tag, assets)
    }

    // ---- 2) ダウンロード / 展開 ----

    /** zip を destPath へダウンロード（curl -L・既定 120s）。成否=exit0 && 実体あり && 0 バイトでない。 */
    fun downloadTo(url: String, destPath: String, timeoutSec: Int = 120): ToolRun {
        val run = runToolImpl("/usr/bin/curl", listOf("-sS", "-L", "--max-time", timeoutSec.toString(), "-o", destPath, url))
        val exists = fileExists(destPath) && fileSize(destPath) > 0
        return if (run.exitCode == 0 && !exists) ToolRun(-1, "curl exit=0 だがダウンロード実体なし: $destPath") else run
    }

    /** zip 展開（`/usr/bin/ditto -x -k`・Swift と同じ。top level の bundle をそのまま destDir に出す）。 */
    fun unzipZip(zipPath: String, destDir: String): ToolRun =
        runToolImpl("/usr/bin/ditto", listOf("-x", "-k", zipPath, destDir))

    // ---- 3) 検証（版数 → codesign strict → TeamID 行頭一致） ----

    /** bundle の `CFBundleShortVersionString`（PlistBuddy・読めず null）。 */
    fun bundleVersion(appPath: String): String? {
        val run = runToolImpl("/usr/libexec/PlistBuddy",
            listOf("-c", "Print :CFBundleShortVersionString", "$appPath/Contents/Info.plist"))
        return if (run.ok) run.output.trim().ifEmpty { null } else null
    }

    /** `codesign -dvv` 出力から TeamIdentifier を行頭一致で抽出（化け防止は Swift と同じ思想）。 */
    fun codesignTeamId(appPath: String): String? {
        val run = runToolImpl("/usr/bin/codesign", listOf("-dvv", appPath))
        val line = run.output.lineSequence().firstOrNull { it.startsWith("TeamIdentifier=") } ?: return null
        return line.removePrefix("TeamIdentifier=").trim()
    }

    /**
     * staged bundle の 3 段検証（Swift apply の検証 1/2/3 と同じ順）。
     * [expectTeamId] null は **TeamID チェックスキップ（デモ/CI 専用・本番結線は必ず TeamID を渡す）**。
     * ad-hoc 署名の bundle は TeamIdentifier が "not set" になるため本番 TeamID を渡せば弾かれる
     * （= フェイルセーフが効いている実証を demo-update.sh の golden にする）。
     */
    fun verifyStaged(appPath: String, expectVersion: String, expectTeamId: String? = null): VerifyResult {
        val version = bundleVersion(appPath)
        if (version != expectVersion) return VerifyResult.VersionMismatch(version)
        val verify = runToolImpl("/usr/bin/codesign", listOf("--verify", "--strict", appPath))
        if (!verify.ok) return VerifyResult.SignatureFailed("status ${verify.exitCode}: ${verify.output.take(200)}")
        if (expectTeamId != null) {
            val team = codesignTeamId(appPath)
            if (team?.startsWith(expectTeamId) != true) return VerifyResult.TeamMismatch(team)
        }
        return VerifyResult.Ok
    }

    // ---- 4) swap スクリプト（Swift spawnSwapScript の再現・安全装置付き） ----

    /**
     * 使い捨て差し替えスクリプト文本（Swift と同じ論理: 旧 pid 終了待ち→rm 残骸→mv 二段→
     * 失敗時「退避に成功した場合だけ」復元→`com.apple.quarantine` 除去→open 再起動→log 常時）。
     *
     * デモ安全のための差分（本番 Swift との意図的差異・司会報告済み）:
     * - [waitPid] <= 0 なら「旧プロセス終了待ち」を入れない（デモは同期検証・待ち不要）
     * - [relaunch]=false なら `open` を入れない（**フェイク .app を open 起動しない**）
     */
    fun renderSwapScript(stagedPath: String, bundlePath: String, workDir: String, waitPid: Int, relaunch: Boolean): String {
        val parent = bundlePath.substringBeforeLast("/")
        val old = "$parent/.konpetools-old-swap.app"
        val waitBlock = if (waitPid > 0) {
            """i=0
            |while kill -0 $waitPid 2>/dev/null && [ ${'$'}i -lt 300 ]; do sleep 0.2; i=${'$'}((i+1)); done""".trimMargin()
        } else {
            "# wait スキップ（waitPid<=0・デモ同期実行）"
        }
        val relaunchBlock = if (relaunch) "/usr/bin/open '$bundlePath' 2>>\"\$LOG\" && say \"relaunch ok\" || say \"relaunch FAILED\"" else "say \"relaunch skipped（デモ）\""
        return """
            |#!/bin/sh
            |# KonpeTools 自己アップデート差し替え（BindUpdate 生成・使い捨て・Swift Updater 準拠）
            |LOG='$parent/.konpetools-update.log'
            |say() { echo "${'$'}(date -u '+%Y-%m-%dT%H:%M:%SZ') ${'$'}1" >>"${'$'}LOG"; }
            |say "swap begin (staged=$stagedPath bundle=$bundlePath)"
            |$waitBlock
            |rm -rf '$old'
            |if mv '$bundlePath' '$old' && mv '$stagedPath' '$bundlePath'; then
            |  say "swap ok"
            |  rm -rf '$old' '$workDir'
            |elif [ -d '${'$'}old' ] || [ -d '$old' ]; then
            |  # 二段目の mv が落ちた状態。退避済みの旧を戻す
            |  rm -rf '$bundlePath' 2>/dev/null
            |  if mv '$old' '$bundlePath'; then say "swap failed, old bundle restored"; else say "swap failed, RESTORE FAILED (staged kept at $workDir)"; fi
            |else
            |  # 第一段の mv が失敗。live bundle は無傷。検証済み staged は work に残す
            |  say "swap failed before evict. live bundle untouched (staged kept at $workDir)"
            |fi
            |xattr -dr com.apple.quarantine '$bundlePath' 2>/dev/null
            |$relaunchBlock
            """.trimMargin()
    }

    /**
     * スワップ適用。**dryRun 既定 true**（生成されるスクリプトを返すだけで何も書かない）。
     * 実モードは「非本番パス + パスに `'` なし + staged 実在 + work 配下」のみ。
     * 本番パス（`KonpeTools.app`）は dryRun でも**常に拒否**（解放パラメータは存在しない）。
     *
     * 実モードは同期実行（demo 検証用・popen）。本番形状（切り離し実行 + 親 terminate）は
     * 当面 Swift Updater が担うため意図的に未実装（R3 方針・報告 §D）。
     */
    fun installSwap(
        stagedPath: String,
        bundlePath: String,
        workDir: String,
        waitPid: Int = 0,
        relaunch: Boolean = false,
        dryRun: Boolean = true,
    ): SwapResult {
        val reasons = mutableListOf<String>()
        if (isProductionBundlePath(bundlePath)) reasons += "本番バンドルパス（$PRODUCTION_BUNDLE_NAME）への適用は常に拒否（demo 領域外）"
        if (listOf(stagedPath, bundlePath, workDir).any { it.contains("'") }) reasons += "パスにクォート文字（スクリプト壊れ防止・Swift と同じ）"
        if (!fileExists(stagedPath)) reasons += "staged が存在しない: $stagedPath"
        if (reasons.isNotEmpty()) return SwapResult.Rejected(reasons)

        val script = renderSwapScript(stagedPath, bundlePath, workDir, waitPid, relaunch)
        if (dryRun) return SwapResult.Planned(script)

        ensureDir(workDir)
        val scriptPath = "$workDir/apply.sh"
        if (!writeText(scriptPath, script)) return SwapResult.Rejected(listOf("apply.sh 書込失敗: $scriptPath"))
        val run = runToolImpl("/bin/sh", listOf(scriptPath))
        return SwapResult.Applied(run.exitCode, run.output, scriptPath)
    }

    // ---- ファイル小道具（LaunchAgent と同じ fopen/fputs 系） ----

    /** パス存在（access F_OK）。 */
    fun fileExists(path: String): Boolean = access(path, F_OK) == 0

    /** サイズ（fopen+fseek/ftell。`stat` は型/関数名衝突が K/N で読みにくいためこちらを選んだ。読めず -1）。 */
    fun fileSize(path: String): Long {
        val f = fopen(path, "r") ?: return -1L
        val size = if (platform.posix.fseek(f, 0, platform.posix.SEEK_END) != 0) -1L else platform.posix.ftell(f).toLong()
        fclose(f)
        return size
    }

    /** ディレクトリ作成（親も順次・ LaunchAgent の mkdir 系と同様 0755）。 */
    fun ensureDir(dirPath: String) {
        var prefix = if (dirPath.startsWith("/")) "" else "."
        for (seg in dirPath.split("/")) {
            if (seg.isEmpty()) continue
            prefix = "$prefix/$seg"
            mkdir(prefix, 0x1EDu)
        }
    }

    /** テキスト書き出し（親ディレクトリは作らない・fopen/fputs・LaunchAgent 同型）。 */
    fun writeText(path: String, text: String): Boolean {
        val f = fopen(path, "w") ?: return false
        fputs(text, f)
        fclose(f)
        return true
    }

    /** テキスト読み込み（無ければ null）。 */
    fun readText(path: String): String? {
        val f = fopen(path, "r") ?: return null
        val sb = StringBuilder()
        memScoped {
            val buf = allocArray<kotlinx.cinterop.ByteVar>(4096)
            while (platform.posix.fgets(buf, 4096, f) != null) sb.append(buf.toKString())
        }
        fclose(f)
        return sb.toString()
    }

    // ---- 中断残骸掃引の原語（D-5・正 Updater.swift:194-199 の contentsOfDirectory+removeItem 対応） ----

    /**
     * ディレクトリ直下の一覧（`.`/`..` 除く・読めなければ空リスト）。`opendir/readdir`（posix）。
     * 掃引側は [DEBRIS_PREFIX] フィルタと併用すること（接頭辞外を消さない二重防御の片側）。
     */
    fun listDirNames(dirPath: String): List<String> {
        val names = mutableListOf<String>()
        val dir = opendir(dirPath) ?: return names
        while (true) {
            val entry = readdir(dir) ?: break
            val name = entry.pointed.d_name.toKString()
            if (name != "." && name != "..") names.add(name)
        }
        closedir(dir)
        return names
    }

    /**
     * 更新残骸の再帰削除（`/bin/rm -rf`・runToolImpl の引数クォートでインジェクション安全）。
     * **三重ガード**: ①絶対パスであること ②最終要素が [DEBRIS_PREFIX] 接頭辞（呼び出し側フィルタの
     * 再確認・接頭辞外は絶対に消さない）③ルート直下（`/x` 形）拒否。違反は false で何もしない。
     */
    fun removeUpdateDebris(path: String): Boolean {
        if (!path.startsWith("/") || path.count { it == '/' } < 2) return false
        if (!path.substringAfterLast("/").startsWith(DEBRIS_PREFIX)) return false
        return runToolImpl("/bin/rm", listOf("-rf", path)).exitCode == 0
    }

    /** 更新作業 dir の接頭辞（正 Updater と同値。work 生成・掃引・削除ガードの単一データ源）。 */
    const val DEBRIS_PREFIX: String = ".konpetools-update-"
}
