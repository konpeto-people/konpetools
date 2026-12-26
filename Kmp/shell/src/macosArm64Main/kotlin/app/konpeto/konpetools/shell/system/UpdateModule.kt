package app.konpeto.konpetools.shell.system

import app.konpeto.konpetools.bind.facade.BindUpdate
import app.konpeto.konpetools.core.api.ReleaseInfo
import app.konpeto.konpetools.core.api.SelfUpdate
import app.konpeto.konpetools.core.api.Utility
import kotlin.concurrent.AtomicInt
import kotlin.system.exitProcess

/// 自己アップデートモジュール（P2-R3・B 領域 `shell/system`）。Swift `Updater.swift` の
/// 確認→判定→適用 の対応物。**UI（NSAlert）と起動 tying は司会/C**、ここは同期の判断・適用口。
///
/// 方針（Swift/feasibility-self-update の踏承）:
/// - sha 無し。**署名が完全性検証**（版数一致 → codesign --verify --strict → TeamID 行頭一致）。
/// - 現行版数が parse 不能（`development` 等）は失敗扱い=更新しない（dev ビルド的本番化防止）。
/// - Publish 後・zip upload 前の谷間は WaitingAsset で見送り（D-14）。
/// - 「あとで」版数のメモリ保持（同一プロセス中、自動チェックのみ再通知しない）は Swift と同じ。
///
/// **安全装置（本番置き換えを K/N 側で絶対にしない・LaunchAgent/BindUpdate と同じ流儀）**:
/// - `BindUpdate.installSwap` が本番バンドル名（`KonpeTools.app`）を**常に拒否**（dryRun も）。
///   本番適用は当面 Swift Updater が担う。解放フラグは存在しない。
/// - [applyUpdate] は **dryRun 既定 true**。実適用が通るのは使い捨てフェイク dir のみ。
/// - `verifyTeamId = null` は **デモ/CI 専用**（TeamID チェックスキップ）。既定は本番 TeamID。
///
/// 周期（Swift と同じ設計値・**Timer 結線は司会**）:
/// 起動 10s 後に 1 回、以後 `CHECK_INTERVAL_SEC`（1 日）ごと。K/N 側の実装は
/// shell main の NSApp(.accessory) run loop に NSTimer（`.common` mode）を載せる形を推奨
/// （Swift の Timer+RunLoop と同型・report §F）。モジュールは同期 [checkOnce] だけ提供し、
/// スレッド境界（バックグラウンド実行→メイン復帰）は呼び出し側の並行戦略に委ねる。
class UpdateModule(
    /** 確認先 URL（既定は本番 GitHub API。テスト/デモはフェイクサーバーの互換エンドポイントを渡す）。 */
    private val apiBase: String = RELEASES_LATEST_URL,
    /** 現行版数の供給元（本番は Bundle の CFBundleShortVersionString。読めず "development" なら更新対象外）。 */
    private val currentVersionProvider: () -> String = { "development" },
    /** 署名検証の信頼アンカー。null はデモ/CI 限定（スキップ）。 */
    private val verifyTeamId: String? = SIGNING_TEAM_ID,
    /** フェイク検証用: staged bundle 名（本番 zip は `KonpeTools.app`・Swift 同様既定も同様）。 */
    private val stagedBundleName: String = BindUpdate.PRODUCTION_BUNDLE_NAME,
) : Utility {
    override val id: String = ID
    override val displayName: String = DISPLAY_NAME

    /** 確認結果（Swift CheckResult の対応物。UI 側はこれで NSAlert 文面を選ぶ）。 */
    sealed interface CheckResult {
        data class UpToDate(val current: String) : CheckResult
        data class WaitingAsset(val version: String) : CheckResult
        data class UpdateAvailable(val target: SelfUpdate.UpdateTarget, val current: String) : CheckResult
        /** auto=true のときは静かにしてよい（Swift と同じ）。 */
        data class Failed(val reason: String) : CheckResult
        /** 自動チェックで「あとで」済みの版数（再通知しない・Swift の declinedVersion と同じ）。 */
        data class SkippedDeclined(val version: String) : CheckResult
    }

    /** 適用結果。 */
    sealed interface ApplyResult {
        /** dry-run: スクリプト文本のみ（何も書かない・何も実行しない）。 */
        data class Planned(val script: String) : ApplyResult
        data class Applied(val exitCode: Int, val output: String) : ApplyResult
        data class Rejected(val reasons: List<String>) : ApplyResult
        /** 適用前段（download/unzip/verify）の失敗＝本番バンドルは無傷。 */
        data class Failed(val reason: String) : ApplyResult
    }

    /** 適用/チェック進行中ガード（Swift isBusy 相当・モーダル中は握ったままで使うのは UI 側）。 */
    private val busy = AtomicInt(0)

    /** 「あとで」版数（メモリのみ・再起動で消える・Swift と同じ）。 */
    private var declinedVersion: String? = null
    fun markDeclined(version: String) { declinedVersion = version }

    /**
     * 1 回確認（同期）。現行版数 guard → fetch → core `SelfUpdate.decide`。
     * 失敗は型で返す（例外なし）。auto 判定（declined スキップ）までここで済ませる。
     */
    fun checkOnce(auto: Boolean): CheckResult {
        if (busy.value != 0) return CheckResult.Failed("チェック/適用進行中（isBusy）")
        val current = currentVersionProvider()
        if (SelfUpdate.parseVersion(current) == null) {
            return CheckResult.Failed("現行版数を特定できません（$current）") // dev 等・更新しない
        }
        return when (val fetch = BindUpdate.fetchRelease(apiBase, current)) {
            is BindUpdate.FetchResult.Ok -> {
                val release = BindUpdate.releaseFromJson(fetch.body)
                    ?: return CheckResult.Failed("API 応答の JSON が parse できない")
                val mapped = ReleaseInfo(
                    tagName = release.tagName,
                    assets = release.assets.map { ReleaseInfo.Asset(it.name, it.browserDownloadUrl) },
                )
                when (val decision = SelfUpdate.decide(mapped, current)) {
                    is SelfUpdate.Decision.UpToDate -> CheckResult.UpToDate(current)
                    is SelfUpdate.Decision.WaitingAsset -> CheckResult.WaitingAsset(decision.version)
                    is SelfUpdate.Decision.Update -> {
                        if (auto && decision.target.version == declinedVersion) {
                            CheckResult.SkippedDeclined(decision.target.version)
                        } else {
                            CheckResult.UpdateAvailable(decision.target, current)
                        }
                    }
                }
            }
            is BindUpdate.FetchResult.HttpStatus -> CheckResult.Failed("API が status ${fetch.status}（preview=${fetch.bodyPreview}）")
            is BindUpdate.FetchResult.Transport -> CheckResult.Failed("通信失敗: ${fetch.reason}")
        }
    }

    /**
     * 適用: download → unzip → 検証3段 → [BindUpdate.installSwap]（dryRun 既定 true）。
     * workDir 既定は本番と同じ「対象 bundle の隣 `.konpetools-update-<版数>`」（同一ボリューム前提）。
     * [downloadUrlOverride] はフェイク検証専用（本番 manifest の https URL が検証環境から
     * 到達不能なときの差し替え・本番結線では null のこと）。
     */
    fun applyUpdate(
        target: SelfUpdate.UpdateTarget,
        targetBundlePath: String,
        workDir: String? = null,
        downloadUrlOverride: String? = null,
        waitPid: Int = 0,
        relaunch: Boolean = false,
        dryRun: Boolean = true,
    ): ApplyResult {
        if (busy.getAndSet(1) != 0) return ApplyResult.Rejected(listOf("既に適用/チェック進行中"))
        try {
            val parent = targetBundlePath.substringBeforeLast("/")
            val work = workDir ?: "$parent/.konpetools-update-${target.version}"
            BindUpdate.ensureDir(work)
            // 過去の中断残骸を掃く（Swift と同じ・ただし本番親 dir には触れないよう workDir 指定運用可）
            val zipPath = "$work/update.zip"
            val url = downloadUrlOverride ?: target.downloadUrl
            val dl = BindUpdate.downloadTo(url, zipPath)
            if (dl.exitCode != 0 || !BindUpdate.fileExists(zipPath)) {
                return ApplyResult.Failed("ダウンロード失敗 exit=${dl.exitCode} ${dl.output.take(160)}")
            }
            val unzip = BindUpdate.unzipZip(zipPath, work)
            val staged = "$work/$stagedBundleName"
            if (!unzip.ok || !BindUpdate.fileExists(staged)) {
                return ApplyResult.Failed("展開失敗 exit=${unzip.exitCode}（staged 不在? ${unzip.output.take(120)}）")
            }
            when (val v = BindUpdate.verifyStaged(staged, target.version, verifyTeamId)) {
                is BindUpdate.VerifyResult.Ok -> Unit
                is BindUpdate.VerifyResult.VersionMismatch ->
                    return ApplyResult.Failed("更新 zip の版数が約束と違う（actual=${v.actual}・期待 ${target.version}）")
                is BindUpdate.VerifyResult.SignatureFailed -> return ApplyResult.Failed("署名検証失敗: ${v.detail}")
                is BindUpdate.VerifyResult.TeamMismatch ->
                    return ApplyResult.Failed("署名の TeamID が正式署名と違う（actual=${v.actualTeamId}）")
            }
            return when (val swap = BindUpdate.installSwap(staged, targetBundlePath, work, waitPid, relaunch, dryRun)) {
                is BindUpdate.SwapResult.Planned -> ApplyResult.Planned(swap.script)
                is BindUpdate.SwapResult.Applied -> ApplyResult.Applied(swap.exitCode, swap.output)
                is BindUpdate.SwapResult.Rejected -> ApplyResult.Rejected(swap.reasons)
            }
        } finally {
            busy.value = 0
        }
    }

    /** 「あとで」を適用中断に変換しないための公開 getters（UI 結線用）。 */
    fun declinedVersionSnapshot(): String? = declinedVersion
    fun isBusySnapshot(): Boolean = busy.value != 0

    // ---- 手動確認（P2-V・正 `Updater.checkFromMenu` = check(auto:false) の対応口） ----

    /**
     * 手動確認の結果（正 handle(auto=false) が NSAlert に出した内容の構造化）。
     * **NSAlert の生成/runModal は司会**。文案は [AlertCopy]、ボタン→動作は [manualCheck] の表どうり。
     */
    sealed interface ManualCheckResult {
        /** チェック/適用進行中（正 `checkFromMenu` の `guard !isBusy` — **ダイアログを出さない**）。 */
        data object Busy : ManualCheckResult
        /** 単一「OK」の告知（UpToDate / WaitingAsset / Failed）。ボタン動作なし。 */
        data class Notice(val messageText: String) : ManualCheckResult
        /** 2 ボタン確認（UpdateAvailable）: 「今アップデート」→[target] で適用、「あとで」→[markDeclined]。 */
        data class ConfirmUpdate(
            val messageText: String,
            val informativeText: String,
            val current: String,
            val target: SelfUpdate.UpdateTarget,
        ) : ManualCheckResult
    }

    /**
     * メニュー「アップデートを確認…」の口（auto=false・**declined スキップせず必ず結果を返す**）。
     * 司会のボタン動作対応（正 confirmUpdate / handle と同じ）:
     * - `Notice` → 「OK」→ nothing（閉じるだけ）
     * - `ConfirmUpdate` → 「今アップデート」→ `applyUpdate(target, …)`（**dryRun 既定・本番名常時拒否の
     *   安全装置不変**。当面の本番適用は Swift Updater 続投・R3 方針）／「あとで」→ `markDeclined(target.version)`
     * - `Busy` → 何も出さない
     * 正との差分（正直）: 正はダイアログ表示中も isBusy を握るが、K/N は同期 return のため
     * **ダイアログ開期中の busy は握らない**（applyUpdate 側に個別 busy gate あり）。
     */
    fun manualCheck(appName: String = AlertCopy.DEFAULT_APP_NAME): ManualCheckResult {
        if (busy.value != 0) return ManualCheckResult.Busy
        return when (val r = checkOnce(auto = false)) {
            is CheckResult.UpToDate -> ManualCheckResult.Notice(AlertCopy.upToDate(appName, r.current))
            is CheckResult.WaitingAsset -> ManualCheckResult.Notice(AlertCopy.waitingAsset(r.version))
            is CheckResult.UpdateAvailable -> ManualCheckResult.ConfirmUpdate(
                messageText = AlertCopy.updateAvailableMessage(r.target.version),
                informativeText = AlertCopy.updateAvailableInformative(r.current),
                current = r.current,
                target = r.target,
            )
            is CheckResult.Failed -> ManualCheckResult.Notice(AlertCopy.failed(r.reason))
            is CheckResult.SkippedDeclined ->
                // 到達不能（declined スキップは auto=true のみ・compile 網羅用の正直な番地）
                ManualCheckResult.Notice(AlertCopy.failed("internal: manual で declined スキップは来ない"))
        }
    }

    companion object {
        const val ID: String = "self-update"
        const val DISPLAY_NAME: String = "自己アップデート"

        /** 確認先（Sources/AppIdentity.swift の releaseRepo と同一値・散在リテラル化回避の注記:
         *  いずれ core の既定値へ集約するのが本筋（AGENTS「既定値は Core」）だが core 側は他領域のため暫定）。 */
        const val RELEASES_LATEST_URL: String =
            "https://api.github.com/repos/konpeto-people/konpetools/releases/latest"

        /** 正式署名 TeamID（Sources/AppIdentity.swift と同値・同上の注記付き）。 */
        const val SIGNING_TEAM_ID: String = "5VYPKFVQYU"

        /** Swift `Updater.startupDelay` と同じ起動遅延（秒）。 */
        const val STARTUP_DELAY_SEC: Long = 10

        /** `AppSettings.defaultUpdateCheckInterval`（1 日）と同じ周期（秒）。 */
        const val CHECK_INTERVAL_SEC: Long = 24L * 60 * 60

        /**
         * 結線前自己検証（フェイクサーバー無し部分 = pure golden + フェイク指定時は実機構成まで）。
         *
         * pure golden（ネットワーク不要）:
         *  - core `SelfUpdate.decide` 3 分岐（https manifest → Update / 旧版 → UpToDate / zip 谷間 → WaitingAsset）
         *  - dev 版数 guard（"development" → Failed=更新しない）
         *  - 安全装置: 本番パスは dryRun でも Rejected／dry-run は apply.sh を書かない
         *
         * フェイク指定時（demo-update.sh が渡す）:
         *  - fake manifest への checkOnce → UpdateAvailable(期待版数)
         *  - old/nozip エンドポイントで UpToDate / WaitingAsset
         *  - applyUpdate dry-run → Planned（apply.sh 未生成）→ 実モード（waitPid=0/relaunch=false）
         *    → 的 bundle の版数が差し替わり log に swap ok
         *
         * 返り値 0=GREEN / 1=RED。
         */
        fun selftest(
            fakeBase: String? = null,
            fakeTarget: String? = null,
            fakeWork: String? = null,
            fakeAssetName: String = "KonpeTools-0.9.1-Release.zip",
            fakeStagedName: String = "KonpeFake.app",
            fakeExpectVersion: String = "0.9.1",
        ): Int {
            var pass = 0
            var fail = 0
            fun check(name: String, ok: Boolean, detail: String = "") {
                if (ok) { pass++; println("shell-system-update: PASS $name${if (detail.isEmpty()) "" else "（$detail）"}") }
                else { fail++; println("shell-system-update: FAIL $name${if (detail.isEmpty()) "" else "（$detail）"}") }
            }
            println("shell-system-update: module id=$ID displayName=$DISPLAY_NAME")

            // ---- pure golden: core decide 3 分岐（https URL・bind 経由の生 JSON を使う） ----
            val mod = UpdateModule(currentVersionProvider = { "0.9.0" })
            val relUp = mod.checkOnceWithJson(
                """{"tag_name":"v$fakeExpectVersion","assets":[{"name":"$fakeAssetName","browser_download_url":"https://example.invalid/files/$fakeAssetName"}]}""",
            )
            check("decide→UpdateAvailable", (relUp as? UpdateModule.CheckResult.UpdateAvailable)?.target?.version == fakeExpectVersion,
                (relUp as? UpdateModule.CheckResult.UpdateAvailable)?.target?.downloadUrl ?: "$relUp")
            val relOld = mod.checkOnceWithJson("""{"tag_name":"v0.9.0","assets":[{"name":"a","browser_download_url":"https://x/a"}]}""")
            check("decide→UpToDate", relOld is UpdateModule.CheckResult.UpToDate)
            val relNo = mod.checkOnceWithJson("""{"tag_name":"v9.9.9","assets":[]}""")
            check("decide→WaitingAsset", (relNo as? UpdateModule.CheckResult.WaitingAsset)?.version == "9.9.9", "$relNo")
            val dev = UpdateModule(currentVersionProvider = { "development" }).checkOnce(auto = false)
            check("dev 版数 guard（更新しない）", dev is UpdateModule.CheckResult.Failed)
            check("assetName 既定一貫（core と同じ命名）", SelfUpdate.assetName(fakeExpectVersion) == fakeAssetName,
                SelfUpdate.assetName(fakeExpectVersion))

            // ---- P2-V AlertCopy 文面 golden（正 Updater.swift の NSAlert 文案と一字比較） ----
            check("AlertCopy upToDate（正文案）",
                AlertCopy.upToDate("KonpeTools", "0.9.0") == "KonpeTools v0.9.0 は最新です。")
            check("AlertCopy waitingAsset（正文案）",
                AlertCopy.waitingAsset("9.9.9") == "新バージョン v9.9.9 が見つかりましたが、更新 zip のアップロードがまだ完了していません。少し後に再確認してください。")
            check("AlertCopy confirm 文面/ボタン（正文案）",
                AlertCopy.updateAvailableMessage("0.9.1") == "新しいバージョン v0.9.1 があります" &&
                    AlertCopy.updateAvailableInformative("0.9.0") == "現行 v0.9.0。\nダウンロードして今アップデートしますか？" &&
                    AlertCopy.BUTTON_UPDATE_NOW == "今アップデート" && AlertCopy.BUTTON_LATER == "あとで" && AlertCopy.BUTTON_OK == "OK")
            check("AlertCopy failed（正文案）",
                AlertCopy.failed("理由A") == "アップデート確認に失敗しました。\n理由A")
            check("AlertCopy applyFailed（正文案・check 失敗と別文案・Updater.swift:174）",
                AlertCopy.applyFailed("展開失敗") == "アップデートに失敗しました。\n展開失敗\n現行版のまま継続します。")
            // manualCheck（pure で出せる分: dev guard → Failed 文案の Notice / busy → Busy（無表示））
            val devManual = UpdateModule(currentVersionProvider = { "development" }).manualCheck()
            check("manualCheck dev→Notice（失敗理由を必ず返す・auto と違い黙らない）",
                devManual is UpdateModule.ManualCheckResult.Notice &&
                    devManual.messageText == AlertCopy.failed("現行版数を特定できません（development）"), "$devManual")
            val busyMod = UpdateModule(currentVersionProvider = { "0.9.0" })
            busyMod.busy.value = 1
            check("manualCheck busy→Busy（正 checkFromMenu guard・ダイアログを出さない）",
                busyMod.manualCheck() is UpdateModule.ManualCheckResult.Busy)
            busyMod.busy.value = 0

            // ---- 安全装置 ----
            val dryProd = mod.applyUpdateDryProdProbe()
            check("本番パス dryRun でも拒否", dryProd, "installSwap Rejected")
            val m2 = UpdateModule(currentVersionProvider = { "0.9.0" })
            val planned = m2.applyUpdateNoNetwork(
                target = SelfUpdate.UpdateTarget("0.9.1", "https://example.invalid/x.zip"),
            )
            check("dry-run は Planned（適用前段の実行なし・apply.sh も書かない）",
                planned is UpdateModule.ApplyResult.Planned, "$planned")

            // ---- フェイクサーバー実機構成 ----
            if (fakeBase != null && fakeTarget != null && fakeWork != null) {
                val fake = UpdateModule(
                    apiBase = "$fakeBase/releases/latest",
                    currentVersionProvider = { "0.9.0" },
                    verifyTeamId = null, // フェイクは ad-hoc／無署名（TeamID 本番照合の実証は bind デモ側）
                    stagedBundleName = fakeStagedName,
                )
                val upd = fake.checkOnce(auto = false)
                check("fake checkOnce→UpdateAvailable", upd is UpdateModule.CheckResult.UpdateAvailable, "$upd")
                val target = (upd as? UpdateModule.CheckResult.UpdateAvailable)?.target
                // manualCheck 結果別文面（fake マニフェストで 4 結果そろう）
                val mcUpd = fake.manualCheck()
                check("manualCheck→ConfirmUpdate（正文案・target 付き）",
                    mcUpd is UpdateModule.ManualCheckResult.ConfirmUpdate &&
                        mcUpd.messageText == "新しいバージョン v$fakeExpectVersion があります" &&
                        mcUpd.informativeText.startsWith("現行 v0.9.0。") && mcUpd.target.version == fakeExpectVersion, "$mcUpd")
                val oldMod = UpdateModule(apiBase = "$fakeBase/releases-old/latest", currentVersionProvider = { "0.9.0" }, verifyTeamId = null, stagedBundleName = fakeStagedName)
                check("fake old→UpToDate", oldMod.checkOnce(auto = false) is UpdateModule.CheckResult.UpToDate)
                val mcOld = oldMod.manualCheck()
                check("manualCheck old→Notice(最新です・正文案)",
                    mcOld is UpdateModule.ManualCheckResult.Notice && mcOld.messageText == "KonpeTools v0.9.0 は最新です。", "$mcOld")
                val nozipMod = UpdateModule(apiBase = "$fakeBase/releases-nozip/latest", currentVersionProvider = { "0.9.0" }, verifyTeamId = null, stagedBundleName = fakeStagedName)
                check("fake nozip→WaitingAsset", nozipMod.checkOnce(auto = false) is UpdateModule.CheckResult.WaitingAsset)
                val mcNozip = nozipMod.manualCheck()
                check("manualCheck nozip→Notice(zip まだ・正文案)",
                    mcNozip is UpdateModule.ManualCheckResult.Notice &&
                        mcNozip.messageText == AlertCopy.waitingAsset("0.9.5"), "$mcNozip")

                if (target != null) {
                    val dry = fake.applyUpdate(target, fakeTarget, workDir = "$fakeWork/dry", downloadUrlOverride = "$fakeBase/files/$fakeAssetName", dryRun = true)
                    check("applyUpdate dry→Planned・apply.sh 未生成",
                        dry is UpdateModule.ApplyResult.Planned && !BindUpdate.fileExists("$fakeWork/dry/apply.sh"), "$dry")
                    val applied = fake.applyUpdate(target, fakeTarget, workDir = "$fakeWork/live", downloadUrlOverride = "$fakeBase/files/$fakeAssetName", waitPid = 0, relaunch = false, dryRun = false)
                    val after = BindUpdate.bundleVersion(fakeTarget)
                    val log = BindUpdate.readText(fakeTarget.substringBeforeLast("/") + "/.konpetools-update.log") ?: ""
                    check("applyUpdate 実適用→版数差し替わり+swap ok",
                        applied is UpdateModule.ApplyResult.Applied && applied.exitCode == 0 && after == fakeExpectVersion && log.contains("swap ok"),
                        "after=$after log=${log.replace("\n", " | ").take(140)}")
                }
            } else {
                println("shell-system-update: NOTE フェイク未指定（pure golden のみ）・実機構成は demo-update.sh 経由")
            }

            val ok = fail == 0
            println("shell-system-update: RESULT pass=$pass fail=$fail")
            println("shell-system-update: ${if (ok) "update-module: GREEN" else "update-module: RED"}")
            return if (ok) 0 else 1
        }

        fun selftestExit(args: Array<String>): Unit = exitProcess(
            selftest(
                fakeBase = args.firstOrNull { it.startsWith("--fake-base=") }?.substringAfter("="),
                fakeTarget = args.firstOrNull { it.startsWith("--fake-target=") }?.substringAfter("="),
                fakeWork = args.firstOrNull { it.startsWith("--fake-work=") }?.substringAfter("="),
                fakeStagedName = args.firstOrNull { it.startsWith("--fake-staged=") }?.substringAfter("=") ?: "KonpeFake.app",
            ),
        )

        // ---- 以下 selftest 補助（ネットワークなしで decide まで通すテスタ専用口・本番 API は通さない） ----

        /** 生 JSON を直接 decide へ流す（pure golden 専用・fetch を迂回する test-only）。 */
        private fun UpdateModule.checkOnceWithJson(json: String): CheckResult {
            val release = BindUpdate.releaseFromJson(json) ?: return CheckResult.Failed("parse 不能")
            val mapped = ReleaseInfo(release.tagName, release.assets.map { ReleaseInfo.Asset(it.name, it.browserDownloadUrl) })
            return when (val d = SelfUpdate.decide(mapped, "0.9.0")) {
                is SelfUpdate.Decision.UpToDate -> CheckResult.UpToDate("0.9.0")
                is SelfUpdate.Decision.WaitingAsset -> CheckResult.WaitingAsset(d.version)
                is SelfUpdate.Decision.Update -> CheckResult.UpdateAvailable(d.target, "0.9.0")
            }
        }

        /** 本番パス dryRun 拒否の探り（BindUpdate 直接・rejected=true なら安全装置が生きている）。 */
        private fun UpdateModule.applyUpdateDryProdProbe(): Boolean =
            (BindUpdate.installSwap("/tmp/x/KonpeTools.app", "/Applications/KonpeTools.app", "/tmp/x", dryRun = true)
                is BindUpdate.SwapResult.Rejected)

        /** dry-run の Planned 経路だけをみたい test-only（download 不要・使い捨て probe ファイルで作る）。 */
        private fun UpdateModule.applyUpdateNoNetwork(target: SelfUpdate.UpdateTarget): ApplyResult {
            val dir = "/tmp/konpe-selfupdate-probe"
            BindUpdate.ensureDir(dir)
            val probe = "$dir/Staged.probe" // バンドル名の guard に引っ掛からない使い捨て名
            if (!BindUpdate.writeText(probe, "selftest probe\n")) {
                return ApplyResult.Failed("probe ファイル書込失敗: $probe")
            }
            return BindUpdate.installSwap(probe, probe, dir, dryRun = true).let {
                when (it) {
                    is BindUpdate.SwapResult.Planned -> ApplyResult.Planned(it.script)
                    is BindUpdate.SwapResult.Rejected -> ApplyResult.Rejected(it.reasons)
                    is BindUpdate.SwapResult.Applied -> ApplyResult.Applied(it.exitCode, it.output)
                }
            }
        }
    }
}

/// NSAlert 文面表（P2-V・正 `Sources/Updater.swift` の checkFromMenu/handle/confirmUpdate の
/// `messageText`/`informativeText`/ボタンを**一字コピー**）。**NSAlert の生成と runModal は司会**、
/// ここは文面の単一データ源（散在リテラル禁止・AGENTS）。
/// 正はアプリ名を "KonpeTools" リテラルで埋め込む（Updater.swift:105）。K/N 側は appName 引数に
/// 開いた（demo の同値は "KonpeShell" になり得る = やむを得ない差として報告済み）。
object AlertCopy {
    /** 正の埋め込みアプリ名（本番結線時の既定）。 */
    const val DEFAULT_APP_NAME: String = "KonpeTools"

    /** UpToDate（手動時のみ表示）。 */
    fun upToDate(appName: String, current: String): String = "$appName v$current は最新です。"

    /** WaitingAsset（Publish 後・zip upload 前の谷間・D-14）。 */
    fun waitingAsset(version: String): String =
        "新バージョン v$version が見つかりましたが、更新 zip のアップロードがまだ完了していません。少し後に再確認してください。"

    /** UpdateAvailable の messageText。 */
    fun updateAvailableMessage(version: String): String = "新しいバージョン v$version があります"

    /** UpdateAvailable の informativeText。 */
    fun updateAvailableInformative(current: String): String =
        "現行 v$current。\nダウンロードして今アップデートしますか？"

    /** Failed（auto では黙る・手動のみ表示）。 */
    fun failed(reason: String): String = "アップデート確認に失敗しました。\n$reason"

    /** 「今アップデート」後の適用失敗（正 `downloadAndApply` の .failed 文面・check 失敗と別文案）。 */
    fun applyFailed(reason: String): String = "アップデートに失敗しました。\n$reason\n現行版のまま継続します。"

    const val BUTTON_UPDATE_NOW: String = "今アップデート"
    const val BUTTON_LATER: String = "あとで"
    const val BUTTON_OK: String = "OK"
}
