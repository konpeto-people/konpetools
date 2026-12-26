@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.shell

import app.konpeto.konpetools.bind.facade.BindLaunchAgent
import app.konpeto.konpetools.bind.facade.LaunchAgentSpec
import app.konpeto.konpetools.bind.facade.PRODUCTION_LAUNCH_LABEL
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.Foundation.NSBundle
import platform.posix.fgets
import platform.posix.pclose
import platform.posix.popen

/// ログイン時起動の実体化（Swift `Sources/LaunchAgent.swift` の K/N 側・D-12）。
///
/// plist の生成/削除は B の `bind.facade.BindLaunchAgent`（**本番 label は常に拒否**）、
/// `launchctl bootstrap/bootout` の実行はここでやる（facade は引数生成まで・実行しない）。
/// Swift と同じ順序: 書く → bootout（既存登録、失敗無視）→ bootstrap。外すときは
/// bootout → plist 削除。RunAtLoad=true / KeepAlive なし（落ちていたら止まる）。
///
/// **ラベルは実行中バンドルの bundle ID と同値**（Swift の `AppIdentity.bundleID` と同じ思想）。
/// .app 外（kexe 直実行）では bundle ID が取れないので適用不可とみなし、保存された
/// 意図フラグだけ残して noop にする（間違ったパスの LaunchAgent を書かない）。
object KonpeAutostart {

    /** 現在の状態説明（selftest・ログ用）。 */
    data class State(val label: String?, val installed: Boolean, val note: String)

    /** 実行中バンドルの label（.app 外実行なら null）。本番 ID は facade と同じ理由で弾く。 */
    fun currentLabel(): String? {
        val id = NSBundle.mainBundle.bundleIdentifier ?: return null
        if (id == PRODUCTION_LAUNCH_LABEL) return null // 本番差し替え（P3）まで demo 側のみ
        return id
    }

    /** 現状スナップショット（ファイル実在基準 = Swift `isInstalled` と同じ定義）。 */
    fun currentState(): State {
        val label = currentLabel() ?: return State(null, false, ".app 外実行（label 無し）— noop")
        return State(label, BindLaunchAgent.isInstalled(label), "")
    }

    /**
     * ON/OFF を実体化する。返り値はユーザー向け結果文言（null = 成功相当）。
     * 設定窓の即時反映（OK ボタン無し）から呼ばれることを想定。
     */
    fun apply(enabled: Boolean): String? {
        val label = currentLabel() ?: return "この起動では利用できません（.app にして起動してください）"
        if (enabled) {
            val exe = NSBundle.mainBundle.executablePath
                ?: return "実行ファイルのパスを取得できませんでした"
            val spec = LaunchAgentSpec(label = label, programArguments = listOf(exe))
            val res = BindLaunchAgent.install(spec, dryRun = false)
            if (!res.ok) return res.problems.joinToString(" / ")
            // 再インストールに備え既存登録は先に外す（Swift と同じ・失敗無視）
            runLaunchctl(BindLaunchAgent.launchctlBootoutArgs(label))
            val out = runLaunchctl(BindLaunchAgent.launchctlBootstrapArgs(res.plistPath))
            if (out.first != 0) return "launchctl bootstrap 失敗 (status ${out.first}): ${out.second}"
            return null
        }
        runLaunchctl(BindLaunchAgent.launchctlBootoutArgs(label))
        val res = BindLaunchAgent.uninstall(label, dryRun = false)
        return if (res.ok) null else res.problems.joinToString(" / ")
    }

    /**
     * `/bin/launchctl` を 1 発叩いて (status, 出力) を返す。Swift は Process を使っていたが、
     * K/N 側は popen で十分（短い同期呼び出し・launchd 相手なので待って良い）。
     * 出力は stderr も 2>&1 で一同に集める（bootstrap 失敗理由をそのまま見たい）。
     */
    private fun runLaunchctl(args: List<String>): Pair<Int, String> {
        val cmd = "/bin/launchctl " + args.joinToString(" ") { "'$it'" } + " 2>&1"
        val buf = ByteArray(4096)
        return memScoped {
            val fp = popen(cmd, "r") ?: return@memScoped -1 to "popen 失敗"
            val sb = StringBuilder()
            buf.usePinned { pin ->
                while (fgets(pin.addressOf(0), buf.size, fp) != null) {
                    // fgets は行末 \n の後に \0 を書く。以降は前回の残骸なので NUL 手前まで only
                    val end = buf.indexOf(0).let { if (it < 0) buf.size else it }
                    if (end > 0) sb.append(buf.decodeToString(0, end))
                }
            }
            val rc = pclose(fp)
            rc to sb.toString().trim()
        }
    }
}
