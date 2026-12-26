@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fputs
import platform.posix.getenv
import platform.posix.getuid
import platform.posix.mkdir
import platform.posix.unlink

/// 製品化 facade ④（P2-R1）: LaunchAgent の plist 生成・検証・（明示時のみ）ファイル書込。
/// Swift `LaunchAgent`（M3・D-12）の対応物。
///
/// 設計（D-12 を踏襲）:
/// - plist は `~/Library/LaunchAgents/<label>.plist`。**RunAtLoad=true / KeepAlive なし**
///   （落ちていたら止まる。無限再起動モンスターにしない）。
/// - **[validate] は問題一覧を返すだけ**（書かない・叩かない）。**[install] は既定 dry-run**
///   （レンダリング結果と置き場所を返すだけ。実ファイルを書かない）。
/// - 実ファイルを書くのは `dryRun=false` を**明示したときだけ**。
///
/// ══ TCC / 常駐安全の絶対ガード（本タスクの约束）══
/// 本 facade は**本番 ID `app.konpeto.konpetools` の plist を生成/インストールしない**。
/// [validate]/[install]/[uninstall] は本番 label を**常に拒否**する（コードとして書かない指令を含む）。
/// 本番の常駐化は、正式署名 .app 同梱で司会が P2-R2/P3 で行う（そのとき本 facade の
/// ガードを外す設計変更は司会承認の下・本番経路を分離して行うこと）。
/// デモで書いてよいのは **demo label（例 `app.konpeto.konpetools.axdemo`）だけ**。
///
/// launchctl 実行は本 facade では**しない**（[launchctlBootstrapArgs] が引数列を返すだけ）。
/// 実際の `launchctl bootstrap/bootout gui/<uid>` 実行は呼び出し側（シェル）の判断に委ねる
/// （R1 の検証で実セッションの常駐状態を変えないため）。

/// 本番 label（**生成/インストール拒否対象**。流用事故防止のため名前で持つ）。
const val PRODUCTION_LAUNCH_LABEL: String = "app.konpeto.konpetools"

/// LaunchAgent の設定（1 本）。Swift の plist dict 相当。
data class LaunchAgentSpec(
    /** label（bundle ID と同値にするのが本番流儀・D-12。demo は demo ID を使う）。 */
    val label: String,
    /** ProgramArguments（要素 0 は絶対パスの実行ファイル）。 */
    val programArguments: List<String>,
    val runAtLoad: Boolean = true,
    /** 意図的に false のまま使う（true は [validate] が問題として弾く・D-12）。 */
    val keepAlive: Boolean = false,
)

/// install / uninstall の結果（dry-run では [wrote]=false、[plistXml] に中身が見える）。
data class LaunchAgentResult(
    val dryRun: Boolean,
    val plistPath: String,
    val plistXml: String?,
    /** 実行しなかった/できなかった理由（校验問題・拒否・書込失敗）。空なら成功相当。 */
    val problems: List<String>,
) {
    val ok: Boolean get() = problems.isEmpty()
}

/// LaunchAgent facade。
object BindLaunchAgent {
    /** plist の置き場所（HOME は環境変数から展開）。 */
    fun plistPath(label: String): String {
        val home = getenv("HOME")?.toKString() ?: "~"
        return "$home/Library/LaunchAgents/$label.plist"
    }

    /** plist が実在するか（launchctl 状態ではなくファイル存在・Swift 版と同じ定義）。 */
    fun isInstalled(label: String): Boolean {
        val f = fopen(plistPath(label), "r") ?: return false
        fclose(f)
        return true
    }

    /** 静的校验のみ（ファイルも launchctl も触らない）。問題一覧を返す（空 = OK）。 */
    fun validate(spec: LaunchAgentSpec): List<String> {
        val problems = mutableListOf<String>()
        if (spec.label == PRODUCTION_LAUNCH_LABEL) {
            problems += "本番 ID $PRODUCTION_LAUNCH_LABEL の plist は生成/インストール不可（demo ID のみ可）"
        }
        if (spec.label.isBlank() || !spec.label.matches(Regex("[A-Za-z0-9.-]+(\\.[A-Za-z0-9-]+)+"))) {
            problems += "label が reverse-DNS 形式ではない: '${spec.label}'"
        }
        if (spec.programArguments.isEmpty()) problems += "ProgramArguments が空"
        if (spec.programArguments.isNotEmpty() && !spec.programArguments.first().startsWith("/")) {
            problems += "ProgramArguments[0] は絶対パスである必要がある: '${spec.programArguments.first()}'"
        }
        if (spec.keepAlive) problems += "KeepAlive=true は禁止（D-12: 落ちていたら止まる設計。無限再起動防止）"
        return problems
    }

    /** XML plist をレンダリング（[validate] は呼ばない — 呼び出し側で先に校验すること）。 */
    fun renderPlistXml(spec: LaunchAgentSpec): String {
        val args = spec.programArguments.joinToString("\n") { "\t\t<string>${xmlEscape(it)}</string>" }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" \"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n")
            append("<plist version=\"1.0\">\n")
            append("<dict>\n")
            append("\t<key>Label</key>\n\t<string>${xmlEscape(spec.label)}</string>\n")
            append("\t<key>ProgramArguments</key>\n\t<array>\n$args\n\t</array>\n")
            append("\t<key>RunAtLoad</key>\n\t<${if (spec.runAtLoad) "true" else "false"}/>\n")
            if (spec.keepAlive) append("\t<key>KeepAlive</key>\n\t<true/>\n")
            append("</dict>\n")
            append("</plist>\n")
        }
    }

    /**
     * plist を「インストール」する。**既定 dry-run**（[LaunchAgentResult] にレンダリング結果と
     * 置き場所だけ返し、ファイルは触らない）。[dryRun]=false のときだけ実ファイルを書く。
     *
     * 本番 label は [validate] 経由で**常に拒否**（dry-run でも problems に入る）。
     * launchctl 登録は行わない（[launchctlBootstrapArgs] 参照）。
     */
    fun install(spec: LaunchAgentSpec, dryRun: Boolean = true): LaunchAgentResult {
        val path = plistPath(spec.label)
        val problems = validate(spec).toMutableList()
        if (problems.isNotEmpty()) {
            return LaunchAgentResult(dryRun, path, null, problems)
        }
        val xml = renderPlistXml(spec)
        if (dryRun) {
            return LaunchAgentResult(true, path, xml, emptyList())
        }
        // ディレクトリ確保（~/Library と ~/Library/LaunchAgents。既存は無視）。
        val home = getenv("HOME")?.toKString()
            ?: return LaunchAgentResult(false, path, xml, listOf("HOME が取れない"))
        mkdir("$home/Library", 0x1EDu)          // 0755
        mkdir("$home/Library/LaunchAgents", 0x1EDu)
        val file = fopen(path, "w")
            ?: return LaunchAgentResult(false, path, xml, listOf("plist の書き込みに失敗: $path"))
        fputs(xml, file)
        fclose(file)
        return LaunchAgentResult(false, path, xml, emptyList())
    }

    /**
     * plist を「アンインストール」する。**既定 dry-run**（存在確認のみ・削除しない）。
     * 本番 label は常に拒否。launchctl bootout は実行しない（[launchctlBootoutArgs] 参照）。
     */
    fun uninstall(label: String, dryRun: Boolean = true): LaunchAgentResult {
        val path = plistPath(label)
        if (label == PRODUCTION_LAUNCH_LABEL) {
            return LaunchAgentResult(dryRun, path, null, listOf("本番 ID の LaunchAgent 操作は不可"))
        }
        if (!isInstalled(label)) {
            return LaunchAgentResult(dryRun, path, null, emptyList()) // 無い = 目的達成（冪等）
        }
        if (dryRun) return LaunchAgentResult(true, path, null, emptyList())
        val rc = unlink(path)
        val problems = if (rc != 0) listOf("plist 削除に失敗: $path (errno)") else emptyList()
        return LaunchAgentResult(false, path, null, problems)
    }

    /// `launchctl bootstrap` の引数列（**実行はしない** — シェル側で Process を叩くときの足場）。
    /// Swift 版 install() は bootout→bootstrap を実行していたが、R1 の検証で実セッションの
    /// 常駐状態を変えないため、facade は引数生成まで。
    fun launchctlBootstrapArgs(plistPath: String): List<String> =
        listOf("bootstrap", "gui/${getuid()}", plistPath)

    /// `launchctl bootout` の引数列（同上・実行しない）。
    fun launchctlBootoutArgs(label: String): List<String> =
        listOf("bootout", "gui/${getuid()}", label)

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}
