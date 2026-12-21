import Foundation

/// GitHub Releases API（`/releases/latest`）応答の最小フィールドだけのデコード（R6 自己アップデート）。
///
/// `browser_download_url` は String のまま受け、選出時に https を要求して URL 化する
/// （非 TLS の URL は信用しない）。`assets` や `browser_download_url` キーそのものが
/// 無い応答はデコード失敗 → チェック失敗扱い（判定不能なら更新しない。実 GitHub 応答では常に揃う）。
/// 未知の JSON フィールドは Decodable が無視するので、API の拡張に影響されない。
public struct ReleaseInfo: Equatable, Sendable, Decodable {
    /// リリースアセット。名前で配布 zip を完全一致選出する。
    public struct Asset: Equatable, Sendable, Decodable {
        public let name: String
        public let browserDownloadURL: String

        enum CodingKeys: String, CodingKey {
            case name
            case browserDownloadURL = "browser_download_url"
        }
    }

    public let tagName: String
    public let assets: [Asset]

    enum CodingKeys: String, CodingKey {
        case tagName = "tag_name"
        case assets
    }
}

/// 「今のアプリ版数」と「最新リリース」から更新の可否を決める判定（R6）。
///
/// シェル（macOS）も将来の iPad シェルも同じ判定を使う。ネットワークと bundle
/// 差し替えはシェル責任で、ここでは純関数だけ持つ。
public enum SelfUpdate {
    /// 更新の判定結果。
    public enum Decision: Equatable, Sendable {
        /// 更新なし（最新リリースが現行以下）。
        case upToDate
        /// 新しいタグは立っているが配布 zip がまだ無い（Publish と zip upload の谷間）。次回確認まで見送り。
        case waitingAsset(version: String)
        /// この版数・この URL に更新できる。
        case update(UpdateTarget)
    }

    /// 更新先。
    public struct UpdateTarget: Equatable, Sendable {
        public let version: String
        public let downloadURL: URL
    }

    /// 配布 zip アセット名の単一データ源。**`scripts/build.sh` の出力名と一致させ続けること**
    /// （散在リテラル禁止・AGENTS.md）。
    public static func assetName(version: String) -> String {
        "KonpeTools-\(version)-Release.zip"
    }

    /// `"v0.4.1"` → `[0, 4, 1]`。数値ドット区切りでないもの（`development`・
    /// `0.4.0-beta.1` 等のプレリリース）は nil = **更新対象外扱い**（フェイルセーフ:
    /// dev ビルドが本番 zip で上書きされる事故を防ぐ）。
    public static func parseVersion(_ raw: String) -> [Int]? {
        let body: Substring = raw.hasPrefix("v") ? raw.dropFirst() : Substring(raw)
        let parts = body.split(separator: ".")
        guard !parts.isEmpty else { return nil }
        var numbers: [Int] = []
        numbers.reserveCapacity(parts.count)
        for part in parts {
            guard let value = Int(part), value >= 0 else { return nil }
            numbers.append(value)
        }
        return numbers
    }

    /// 数値比較（短い側を 0 補完: `0.4` == `0.4.0`）。どちらか parse 不能なら false。
    public static func isVersion(_ candidate: String, newerThan current: String) -> Bool {
        guard let newer = parseVersion(candidate), let older = parseVersion(current) else { return false }
        let count = max(newer.count, older.count)
        for index in 0..<count {
            let a = index < newer.count ? newer[index] : 0
            let b = index < older.count ? older[index] : 0
            if a != b { return a > b }
        }
        return false
    }

    /// 最新リリース応答と現行版数から更新判定を決める。
    public static func decide(release: ReleaseInfo, currentVersion: String) -> Decision {
        let version = release.tagName.hasPrefix("v") ? String(release.tagName.dropFirst()) : release.tagName
        guard isVersion(version, newerThan: currentVersion) else { return .upToDate }
        // zip アセット必須: タグだけ先行した谷間（D-14 のリリースフロー）は .waitingAsset で見送り。
        let name = assetName(version: version)
        guard let asset = release.assets.first(where: { $0.name == name }),
              let url = URL(string: asset.browserDownloadURL), url.scheme == "https" else {
            return .waitingAsset(version: version)
        }
        return .update(UpdateTarget(version: version, downloadURL: url))
    }
}
