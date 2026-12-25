package app.konpeto.konpetools.core.api

/**
 * GitHub Releases API（`/releases/latest`）応答の最小フィールド（R6 自己アップデート。
 * Swift `ReleaseInfo` の契約写し）。JSON キーは `tag_name` / `browser_download_url`
 * （デコードはシェル側の HTTP 層。ここでは純データだけ）。
 */
data class ReleaseInfo(
    /** リリースタグ（例 `v0.7.0`）。JSON キー `tag_name`。 */
    val tagName: String,
    /** 配布アセット一覧。キー `assets`。 */
    val assets: List<Asset>,
) {
    /** リリースアセット。名前で配布 zip を完全一致選出する。 */
    data class Asset(
        val name: String,
        /** JSON キー `browser_download_url`。https のものだけ信用する。 */
        val browserDownloadUrl: String,
    )
}

/**
 * 「今のアプリ版数」と「最新リリース」から更新の可否を決める判定（R6・Swift `SelfUpdate` の契約写し）。
 * ネットワークと bundle 差し替えはシェル責任で、ここでは純関数だけ持つ。
 */
object SelfUpdate {
    /** 更新の判定結果。 */
    sealed interface Decision {
        /** 更新なし（最新リリースが現行以下）。 */
        data object UpToDate : Decision

        /** 新しいタグは立っているが配布 zip がまだ無い（Publish と zip upload の谷間）。見送り。 */
        data class WaitingAsset(val version: String) : Decision

        /** この版数・この URL に更新できる。 */
        data class Update(val target: UpdateTarget) : Decision
    }

    /** 更新先。 */
    data class UpdateTarget(val version: String, val downloadUrl: String)

    /**
     * 配布 zip アセット名の単一データ源。**ビルドスクリプトの出力名と一致させ続けること**
     * （散在リテラル禁止・AGENTS.md）。
     */
    fun assetName(version: String): String = "KonpeTools-$version-Release.zip"

    /**
     * `"v0.4.1"` → `[0, 4, 1]`。数値ドット区切りでないもの（`development`・プレリリース等）は
     * null = **更新対象外扱い**（フェイルセーフ: dev ビルドが本番 zip で上書きされる事故を防ぐ）。
     */
    fun parseVersion(raw: String): List<Int>? {
        TODO("P1-A")
    }

    /** 数値比較（短い側を 0 補完: `0.4` == `0.4.0`）。どちらか parse 不能なら false。 */
    fun isVersion(candidate: String, newerThan: String): Boolean {
        TODO("P1-A")
    }

    /** 最新リリース応答と現行版数から更新判定を決める。zip アセット欠落は [Decision.WaitingAsset]。 */
    fun decide(release: ReleaseInfo, currentVersion: String): Decision {
        TODO("P1-A")
    }
}
