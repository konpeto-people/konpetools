@file:OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class) // resident 計測の cinterop 使用（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.bind.updatedemo

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.fflush
import platform.posix.getpid
import app.konpeto.konpetools.bind.facade.BindUpdate
import app.konpeto.konpetools.bind.facade.parseJson
import app.konpeto.konpetools.bind.facade.string

/// デモ（P2-R3・Updater③）: 自己アップデートの**機構検証**（本番バンドルには一切触らない）。
///
/// 検証はフェイク環境で乾いた緑を出す（demo-update.sh が用意する）:
/// - フェイク HTTP サーバー（python3 http.server・127.0.0.1）に
///   `releases/latest`（GitHub API 互換 JSON）と配布 zip を置く
/// - 使い捨てアプリディレクトリ（/tmp…）の `KonpeFake.app` を**本番に見立てた的**にする
///   （本番 guard は名前で発火するのでフェイク名 `KonpeFake.app` でなければ最初の一歩で拒否）
///
/// golden 一覧（すべて自動・exit 0 で GREEN）:
/// 1. 安全装置: 本番パス `/Applications/KonpeTools.app` は **dryRun でも実モードでも常に拒否**
/// 2. 安全装置: パスに `'` / staged 実在チェック
/// 3. fetchRelease + releaseFromJson（MiniJson）: フェイク API JSON を正しく読む
/// 4. downloadTo → unzipZip（ditto）: zip を展開し staged bundle を得る
/// 5. verifyStaged: 版数一致（期待 0.9.1）+ codesign strict 緑（ad-hoc でも通る）
///    ／ TeamID=5VYPKFVQYU を渡すと**フェイルセーフで弾かれる**（ad-hoc の TeamIdentifier は
///    "not set" — 本番結線では TeamID を必ず渡すことで化け zip を止められる実証）
///    ／ 誤った期待版数は VersionMismatch
/// 6. installSwap dry-run 既定: apply.sh を**生成も実行もしない**（Planned の文本のみ）
/// 7. installSwap 実モード（フェイク的のみ・waitPid=0/relaunch=false）: mv 二段スワップが走り
///    的の版数が 0.9.0 → 0.9.1 になり `.konpetools-update.log` に "swap ok"
/// 8. リーク検査: parseJson/releaseFromJson を 200 loop（resident 増分 <4MB）
///
/// 使い方: bindUpdateDemo --base=<http://127.0.0.1:PORT> --work=<作業dir> --target=<.../KonpeFake.app>
private const val TAG = "bind-update"

private var pass = 0
private var fail = 0

private fun check(name: String, ok: Boolean, detail: String = "") {
    if (ok) {
        pass++
        println("$TAG PASS $name${if (detail.isEmpty()) "" else "（$detail）"}")
    } else {
        fail++
        println("$TAG FAIL $name${if (detail.isEmpty()) "" else "（$detail）"}")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun residentSize(): Long = memScoped {
    val info = alloc<proc_taskinfo>()
    val rc = proc_pidinfo(getpid(), PROC_PIDTASKINFO, 0uL, info.ptr, sizeOf<proc_taskinfo>().toInt())
    if (rc <= 0) -1L else info.pti_resident_size.toLong()
}

fun main(args: Array<String>) {
    val base = args.firstOrNull { it.startsWith("--base=") }?.substringAfter("=")
    val work = args.firstOrNull { it.startsWith("--work=") }?.substringAfter("=")
    val target = args.firstOrNull { it.startsWith("--target=") }?.substringAfter("=")
    val stagedName = args.firstOrNull { it.startsWith("--staged=") }?.substringAfter("=") ?: "KonpeFake.app"
    val assetName = args.firstOrNull { it.startsWith("--asset=") }?.substringAfter("=") ?: "KonpeTools-0.9.1-Release.zip"
    val expectVersion = args.firstOrNull { it.startsWith("--expect-version=") }?.substringAfter("=") ?: "0.9.1"
    if (base == null || work == null || target == null) {
        println("$TAG 使い方: bindUpdateDemo --base=http://127.0.0.1:PORT --work=DIR --target=DIR/KonpeFake.app")
        println("$TAG 通常は bash Kmp/bind/scripts/demo-update.sh 経由")
        exitProcess(2)
    }
    println("$TAG demo start base=$base work=$work target=$target（本番バンドルには触らない構成）")

    // ---- 1/2. 安全装置 golden（ネットワーク不要・最初に固める） ----
    val prodDry = BindUpdate.installSwap("/tmp/staged/KonpeTools.app", "/Applications/KonpeTools.app", "/tmp/work", dryRun = true)
    check("安全装置: 本番パスは dryRun でも拒否", prodDry is BindUpdate.SwapResult.Rejected, (prodDry as? BindUpdate.SwapResult.Rejected)?.reasons?.firstOrNull() ?: "!!拒否されていない")
    val prodReal = BindUpdate.installSwap("/tmp/staged/KonpeTools.app", "/Applications/KonpeTools.app", "/tmp/work", dryRun = false)
    check("安全装置: 本番パスは実モードでも拒否", prodReal is BindUpdate.SwapResult.Rejected)
    val quoted = BindUpdate.installSwap("/tmp/it's/staged.app", "/tmp/target/Fake.app", "/tmp/work", dryRun = false)
    check("安全装置: パス内クォート拒否", quoted is BindUpdate.SwapResult.Rejected)
    val noStaged = BindUpdate.installSwap("/tmp/definitely-missing-app/Staged.app", "/tmp/target/Fake.app", "/tmp/work", dryRun = false)
    check("安全装置: staged 不在拒否", noStaged is BindUpdate.SwapResult.Rejected)

    // ---- 3. フェイク API JSON を fetch+parse ----
    val fetch = BindUpdate.fetchRelease("$base/releases/latest", "0.9.0")
    val body = (fetch as? BindUpdate.FetchResult.Ok)?.body
    check("fetchRelease 200", body != null, when (fetch) {
        is BindUpdate.FetchResult.HttpStatus -> "status=${fetch.status} ${fetch.bodyPreview}"
        is BindUpdate.FetchResult.Transport -> fetch.reason
        else -> "ok"
    })
    val release = body?.let { BindUpdate.releaseFromJson(it) }
    check("releaseFromJson tag", release?.tagName == "v$expectVersion", release?.tagName ?: "parse 不能")
    val asset = release?.assets?.firstOrNull { it.name == assetName }
    check("asset 名一致選出", asset != null, release?.assets?.joinToString { it.name } ?: "")
    check("browser_download_url 読取", asset?.browserDownloadUrl?.startsWith("https://") == true, asset?.browserDownloadUrl ?: "")
    // MiniJson の別 golden（WaitingAsset 谷間と UpToDate 用 manifest も読む）
    val nozip = (BindUpdate.fetchRelease("$base/releases-nozip/latest", "0.9.0") as? BindUpdate.FetchResult.Ok)?.body
    check("nozip manifest assets=[]", nozip != null && BindUpdate.releaseFromJson(nozip)?.assets?.isEmpty() == true)
    val old = (BindUpdate.fetchRelease("$base/releases-old/latest", "0.9.0") as? BindUpdate.FetchResult.Ok)?.body
    check("old manifest tag=v0.9.0", old != null && BindUpdate.releaseFromJson(old)?.tagName == "v0.9.0")
    // MiniJson 金型（"e" はリテラルの \u0041 をパーサへ渡す＝Kotlin 通常文字列のバックスラッシュ表記）
    val j = parseJson("{\"a\":\"x\\\"y\",\"b\":[1,\"2\"],\"c\":{\"d\":true},\"e\":\"\\u0041\"}") as? app.konpeto.konpetools.bind.facade.Json.Obj
    val cObj = j?.fields?.get("c") as? app.konpeto.konpetools.bind.facade.Json.Obj
    val bArr = j?.fields?.get("b") as? app.konpeto.konpetools.bind.facade.Json.Arr
    check("MiniJson エスケープ/配列/ネスト/Bool", j?.string("a") == "x\"y" && j.string("e") == "A" &&
        bArr?.items?.size == 2 && (cObj?.fields?.get("d") as? app.konpeto.konpetools.bind.facade.Json.Bool)?.value == true)

    // ---- 4. ダウンロード → 展開 ----
    val swapWork = "$work/swapwork"
    BindUpdate.ensureDir(swapWork)
    val zipPath = "$swapWork/update.zip"
    val dl = BindUpdate.downloadTo("$base/files/$assetName", zipPath)
    check("downloadTo 実体あり", dl.exitCode == 0 && BindUpdate.fileSize(zipPath) > 0, "exit=${dl.exitCode} size=${BindUpdate.fileSize(zipPath)}")
    val unzip = BindUpdate.unzipZip(zipPath, swapWork)
    val staged = "$swapWork/$stagedName"
    check("unzipZip staged 実体", unzip.ok && BindUpdate.fileExists(staged), "exit=${unzip.exitCode} ${unzip.output.take(120)}")

    // ---- 5. 検証 3 段 ----
    val skipTeam = BindUpdate.verifyStaged(staged, expectVersion, expectTeamId = null)
    check("verify 版数一致+codesign strict", skipTeam is BindUpdate.VerifyResult.Ok, when (skipTeam) {
        is BindUpdate.VerifyResult.VersionMismatch -> "version=${skipTeam.actual}"
        is BindUpdate.VerifyResult.SignatureFailed -> skipTeam.detail
        else -> "ok"
    })
    val teamGate = BindUpdate.verifyStaged(staged, expectVersion, expectTeamId = "5VYPKFVQYU")
    check("verify 本番 TeamID でフェイルセーフ発火",
        teamGate is BindUpdate.VerifyResult.TeamMismatch || teamGate is BindUpdate.VerifyResult.SignatureFailed,
        (teamGate as? BindUpdate.VerifyResult.TeamMismatch)?.actualTeamId ?: "signature-failed でも可")
    val wrongVer = BindUpdate.verifyStaged(staged, "9.9.9", expectTeamId = null)
    check("verify 誤版数は VersionMismatch", wrongVer is BindUpdate.VerifyResult.VersionMismatch, (wrongVer as? BindUpdate.VerifyResult.VersionMismatch)?.actual ?: "")

    // ---- 6. dry-run 既定: 何も書かない/実行しない ----
    val dry = BindUpdate.installSwap(staged, target, swapWork, dryRun = true)
    val planned = (dry as? BindUpdate.SwapResult.Planned)?.script ?: ""
    check("dry-run Planned + apply.sh 未生成", dry is BindUpdate.SwapResult.Planned && !BindUpdate.fileExists("$swapWork/apply.sh"))
    check("dry-run script に mv 二段/復元分岐/ログ", planned.contains("swap ok") && planned.contains("old bundle restored") && planned.contains(".konpetools-update.log"))

    // ---- 7. 実モード（フェイク的のみ・同期・relaunch なし） ----
    val applied = BindUpdate.installSwap(staged, target, swapWork, waitPid = 0, relaunch = false, dryRun = false)
    val afterVersion = BindUpdate.bundleVersion(target)
    val logPath = target.substringBeforeLast("/") + "/.konpetools-update.log" // renderSwapScript の親 dir と同じ組み立て
    val logText = BindUpdate.readText(logPath) ?: ""
    check("実モードスワップ Applied + swap ok", applied is BindUpdate.SwapResult.Applied && afterVersion == expectVersion && logText.contains("swap ok"),
        "afterVersion=$afterVersion log=${logText.replace("\n", " | ").take(160)}")
    check("スワップ後 target が新 bundle", afterVersion == expectVersion)

    // ---- 8. リーク検査（MiniJson 200 loop） ----
    val sample = body ?: "{}"
    repeat(50) { BindUpdate.releaseFromJson(sample) }
    GC.collect()
    val r0 = residentSize()
    repeat(200) { BindUpdate.releaseFromJson(sample) }
    GC.collect()
    val r1 = residentSize()
    val diffKb = (r1 - r0) / 1024
    check("リーク検査 loops=200 <4MB", r1 - r0 < 4L * 1024 * 1024, "diffKB=$diffKb")

    println("$TAG RESULT pass=$pass fail=$fail")
    if (fail == 0) {
        println("$TAG update-demo: GREEN")
        fflush(null)
        exitProcess(0)
    } else {
        println("$TAG update-demo: RED")
        fflush(null)
        exitProcess(1)
    }
}
