package app.konpeto.konpetools.core.api

// 補助コマンド実行と funnel / 電源の判定（Swift `PresentationServe.swift` の R3 ポート）。
// 判定（openFunnel / closeFunnel / batteryWarning / which / firstURL）はここで純粋関数にし、
// 子プロセス実行そのものは macosArm64Main の actual（fork/exec + poll）に置く。
// 判定はコマンド実行関数を注入受ける — 検査は偽 tailscale/pmset（check-start.ts と同じ台場）を
// here のテストに直接差し込める。
//
// Swift と揃える不文律（実測事故の回帰）:
//  - tailscale は **失敗でも exit 0** を返すことがある → 成功判定は exit 0 + **URL 実在**。
//    逆に成功出力に "error" の語が上がるので成功パスで文言検索してはいけない
//  - 旧 `funnel --reset` は tailscale 1.52+ で消えた（黙って閉じられない＝取り残しの真犯人）。
//    第一選択は `funnel reset`、旧 CLI には文言を見てフォールバック
//  - 補助コマンドは「無い・壊れている」が日常。throw せず (-1, "ENOENT: …") を返すだけ

/** 補助コマンド 1 回の結果（Swift `run()` の `(code, out)` 1:1。stdout+stderr は 1 つのパイプに合成済み）。 */
public data class PresentationCmdResult(
    /** 終了ステータス。**-1 = 実行ファイルが無い/起動できない・-2 = タイムアウト**（Swift と同じ約束） */
    public val code: Int,
    /** 合成出力（前後の空白・改行 trim 済み） */
    public val out: String,
)

/** コマンド実行関数。本番は [presentationRun]、検査と here のテストは偽コマンドを差し込む。 */
public typealias PresentationCmdRun = (cmd: List<String>, timeoutMs: Long) -> PresentationCmdResult

/** tailscale 1 コマンド待ちの上限（Swift `run(timeout: 20)` の既定。終了フックも同じ値）。 */
public const val PRESENTATION_CMD_TIMEOUT_MS: Long = 20_000L

/** SIGTERM 後の猶予（Swift の grace 2 秒）。これを過ぎた子プロセスは SIGKILL で止める最后の手。 */
public const val PRESENTATION_CMD_GRACE_MS: Long = 2_000L

/** GUI 起動（Finder/LaunchAgent）に見える最小 PATH（Swift `systemMinimalPath`）。 */
internal const val PRESENTATION_SYSTEM_MINIMAL_PATH = "/usr/bin:/bin:/usr/sbin:/sbin"

/** GUI 起動の app には見えないが tailscale がいる場所（Swift と同じ 2 個を後ろに足す）。 */
internal val PRESENTATION_EXTRA_PATH_DIRS = listOf("/usr/local/bin", "/opt/homebrew/bin")

/**
 * PATH を自力で引いて実行ファイルの絶対パスを返す（無ければ null）。
 * 親 env の PATH をそのまま見るので検査の偽バイナリ差し替えが効く。**例外: 既定最小 PATH か
 * PATH 空のときだけ** [PRESENTATION_EXTRA_PATH_DIRS] を足す（Swift と同じ実測対策）。
 * [isExecutable] 注入式（common では fs を触れないため。macOS actual は access(X_OK)+通常ファイル判定）。
 */
internal fun presentationWhich(
    name: String,
    pathEnv: String,
    isExecutable: (String) -> Boolean,
): String? {
    var dirs = pathEnv.split(":").filter { it.isNotEmpty() }
    if (pathEnv == PRESENTATION_SYSTEM_MINIMAL_PATH || dirs.isEmpty()) dirs += PRESENTATION_EXTRA_PATH_DIRS
    for (dir in dirs) {
        val candidate = "$dir/$name"
        if (isExecutable(candidate)) return candidate
    }
    return null
}

/** タイムアウト時の out 文言（Swift 写し。pmset/open のハングでも tailscale と書く癖まで 1:1）。 */
internal fun presentationTimeoutOutText(text: String, timeoutMs: Long): String =
    if (text.isEmpty()) "タイムアウト（${timeoutMs / 1000} 秒）。tailscale が応答しません" else "$text\n(タイムアウト)"

/** 空白区切りトークンの先頭の https:// URL（tailscale の出力は URL を 1 個含む前提）。 */
internal fun presentationFirstURL(text: String): String? =
    text.split(' ', '\n', '\r', '\t').firstOrNull { it.startsWith("https://") }

/** tailscale の出力が「実質失敗」を表す語を含むか（exit 0 の失敗を拾うための文字検査）。 */
internal fun presentationCliFailed(out: String): Boolean {
    val lower = out.lowercase()
    return listOf("fail", "error", "unknown", "not running", "logged out").any { lower.contains(it) }
}

/** funnel 開試行の結果。url は開けたなら末尾 `/` 無し、reason は失敗時の tailscale 1 行目。 */
public data class PresentationFunnelOpen(public val url: String?, public val reason: String)

/** funnel 閉結果。closed が true のときだけ証跡フラグを消してよい（閉じ損ないで消すと取り残しが警告から消える）。 */
public data class PresentationFunnelClose(public val closed: Boolean, public val report: String)

/**
 * funnel を開ける（`tailscale funnel --bg <port>` — 1.52+ 公式構文。--bg 無しは前景で返らない実測あり）。
 * 成功は **exit 0 + URL 実在**。末尾 `/` を残すと `${base}/p/` が `//p/` になり QR が読めないため落とす。
 */
public fun presentationOpenFunnel(
    run: PresentationCmdRun,
    port: Int,
    timeoutMs: Long = PRESENTATION_CMD_TIMEOUT_MS,
): PresentationFunnelOpen {
    val res = run(listOf("tailscale", "funnel", "--bg", port.toString()), timeoutMs)
    val found = presentationFirstURL(res.out)
    if (found != null && res.code == 0) {
        return PresentationFunnelOpen(PresentationURLString.normalizedBase(found), "")
    }
    // Swift と同じく「空でない行の先頭」（split が空要素を落とす挙動を寄せる）
    val firstLine = res.out.split("\n").firstOrNull { it.isNotEmpty() }
    if (res.code == 0 && found == null) {
        return PresentationFunnelOpen(null, firstLine ?: "出力に URL が無い（exit 0 の失敗）")
    }
    return PresentationFunnelOpen(null, firstLine ?: "tailscale exit ${res.code}")
}

/**
 * funnel を閉じる（`tailscale funnel reset`。旧 CLI の "not defined" 系エラーにのみ `--reset` へ退避）。
 * [timeoutMs] は 1 コマンド待ちの上限 — 終了フックでは短く呼ぶ運用（Swift レビュー#5）だが CLI は既定で待つ。
 */
public fun presentationCloseFunnel(
    run: PresentationCmdRun,
    timeoutMs: Long = PRESENTATION_CMD_TIMEOUT_MS,
): PresentationFunnelClose {
    var res = run(listOf("tailscale", "funnel", "reset"), timeoutMs)
    val lower = res.out.lowercase()
    if (res.code != 0 && (lower.contains("not defined") || lower.contains("unknown command") || lower.contains("unrecognized"))) {
        res = run(listOf("tailscale", "funnel", "--reset"), timeoutMs) // 1.52 より前のための互済
    }
    val ok = res.code == 0 && !presentationCliFailed(res.out)
    return PresentationFunnelClose(
        ok,
        if (ok) "funnel を閉じた"
        else "⚠ funnel を閉じられません。`tailscale funnel reset` を手で実行してください（外部に開いたままの可能性があります）",
    )
}

/**
 * 電源警告（caffeinate -s は AC 電源のときだけ効く。一番安い保険）。
 * pmset が無い/失敗は null（macOS 以外・壊れた環境では鳴らさない）。AC 給電中も null。
 */
public fun presentationBatteryWarning(
    run: PresentationCmdRun,
    timeoutMs: Long = PRESENTATION_CMD_TIMEOUT_MS,
): String? {
    val res = run(listOf("pmset", "-g", "batt"), timeoutMs)
    if (res.code != 0) return null
    return if (res.out.contains("AC Power")) null
    else "⚠ 電源ケーブルが接続されていません（バッテリー駆動）。caffeinate -s は効かず、蓋を閉じるとスリープします"
}

/**
 * 補助コマンドを実行して (終了コード, 合成出力) を返す純粋な実行口。
 * 失敗系は例外にせず結果で返す（funnel 目的で起動ごと落とさないため）。
 * 実穴は macosArm64Main（fork/exec + pipe + poll・ハング対策の terminate→SIGKILL 付き）。
 */
public expect fun presentationRun(cmd: List<String>, timeoutMs: Long): PresentationCmdResult
