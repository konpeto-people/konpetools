import Foundation

/// 保存場所・件数上限・ポーリング間隔などの既定値。散在リテラルにしないための集約置き
/// （AGENTS.md 設計規則）。UserDefaults によるユーザー上書きは M3（設定 UI）で拡張予定。
public enum AppSettings {
    /// 履歴件数上限の既定値。JSON 全書き換え（D-4）が苦しくならない程度の余裕。
    public static let defaultMaxHistoryCount = 200

    /// ペーストボードポーリング間隔の既定値（D-5。実証済みの 0.5s）。
    public static let defaultPollInterval: TimeInterval = 0.5

    /// 履歴ファイル名（JSON 1 ファイル。D-4）。
    public static let historyFileName = "history.json"

    /// アプリデータ標準ディレクトリ `~/Library/Application Support/KonpeTools`。
    /// テストでは専用の一時ディレクトリを注入してここは使わない。
    public static func defaultSupportDirectory(fileManager: FileManager = .default) -> URL {
        let base = fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fileManager.homeDirectoryForCurrentUser
        return base.appendingPathComponent("KonpeTools", isDirectory: true)
    }
}
