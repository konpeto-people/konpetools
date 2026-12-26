package app.konpeto.konpetools.core.api

// base URL 解決の集約（Swift `PresentationServe.resolveBase` の契約写し・P2-V A で常駐移植に伴う共有化）。
// `--lt-serve` banner に出るラベル・警告文は **Swift と byte 一致の検査契約**（scripts/lt-check）。
// 常駐ランタイム（shell/presentation）は同じ関数を `origin` 差し替えで使う
// （Swift でも CLI と PresentationRuntime が同一 resolveBase を呼んでいた構造の Kotlin 版）。
// LAN IP 取得は Core では触れないため **注入**（shell 側が `::presentationLanIPv4` を渡す — D-7 境界）。

/** base 解決結果。[label] は banner の「← …」に出る実由来、[warnings] は起動時の警告列。 */
class PresentationBase(val url: String, val label: String, val warnings: List<String>)

/** localhost / 127.0.0.1 base（secure context 免除の判定に使う — Swift localPattern と同一）。 */
private val presentationLocalBasePattern = Regex("^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?$")

/**
 * base URL 解決（Swift `PresentationServe.resolveBase` 1:1）。
 * 優先順位: 開いた funnel > [envValue]（CLI は env `PUBLIC_BASE_URL`、常駐は設定タブの base）
 * > 自動 LAN IP > localhost。
 *
 * @param lanIPv4 LAN IPv4 供給（Core はネットワークを触らない。shell 側の実装を注入）。
 * @param origin **値の実由来**（banner の「← …」）。env 空で設定にフォールバックしたのに
 *   「環境変数」ラベルを出す誤表示を防ぐ（Swift 実測の教訓）。
 */
fun presentationResolveBase(
    port: Int,
    envValue: String?,
    lanIPv4: () -> String?,
    funnelURL: String? = null,
    origin: String = "環境変数 の PUBLIC_BASE_URL",
): PresentationBase {
    // funnel が開けていればそれが base（会場外からも開ける唯一の形。他の候補より勝る）
    if (funnelURL != null) return PresentationBase(funnelURL, "--funnel が開いた URL", emptyList())
    val normalized = PresentationURLString.normalizedBase(envValue ?: "")
    if (normalized.isEmpty()) {
        val ip = lanIPv4()
        if (ip != null) {
            return PresentationBase("http://$ip:$port", "自動（LAN IP）。同じ WiFi の参加者向け", emptyList())
        }
        return PresentationBase(
            "http://localhost:$port",
            "自動。**LAN IP が取れない**のでスマホからは開けません",
            listOf("⚠ LAN IP が取れません。環境変数 PUBLIC_BASE_URL で手入力ができます"),
        )
    }
    val secure = normalized.startsWith("https://")
    val tsnet = normalized.endsWith(".ts.net")
    val local = presentationLocalBasePattern.containsMatchIn(normalized)
    val warnings = mutableListOf<String>()
    if (!secure && !local) {
        warnings.add(
            "⚠ base が http の外部アドレスです（$normalized）。この URL で開いた画面は\n" +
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
                "⚠ ts.net は https で書いてください（`https://${normalized.replace(Regex("^https?://"), "")}`）。Funnel が TLS を終端します"
            },
        )
    }
    return PresentationBase(normalized, origin, warnings)
}
