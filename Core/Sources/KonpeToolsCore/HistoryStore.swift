import Foundation

/// クリップボード履歴の保存庫。`HistoryItem` の追記・件数頭打ち・JSON 1 ファイル保存（D-4）。
///
/// 列は新しい順（先頭が最新）。M1 ではシェル側のメインスレッド（ポーリング Timer）からのみ
/// 触る前提。スレッド安全は担保しない（常駐アプリだが入口を 1 本に絞る方が安定）。
public final class HistoryStore {
    /// 現在の履歴。新しい順。
    public private(set) var items: [HistoryItem] = []

    /// JSON 1 ファイルの置き場所（親ディレクトリ）。
    private let directory: URL

    /// 件数上限。超過で古い尾を落とす。
    private let maxCount: Int

    /// 保存ファイルの完全パス。
    public var fileURL: URL { directory.appendingPathComponent(AppSettings.historyFileName) }

    /// 現在の件数。
    public var count: Int { items.count }

    /// - Parameters:
    ///   - directory: 保存ディレクトリ。既定は `AppSettings.defaultSupportDirectory()`。
    ///     テストでは一時ディレクトリを注入する。
    ///   - maxCount: 件数上限。既定は `AppSettings.defaultMaxHistoryCount`。
    public init(
        directory: URL = AppSettings.defaultSupportDirectory(),
        maxCount: Int = AppSettings.defaultMaxHistoryCount
    ) {
        self.directory = directory
        self.maxCount = maxCount
    }

    /// 保存済み履歴を読み込む。**失敗・JSON 壊れは空で開始**（常駐アプリは起動が最優先）。
    public func load() {
        guard let data = try? Data(contentsOf: fileURL),
              let decoded = try? Self.decoder.decode([HistoryItem].self, from: data) else {
            items = []
            return
        }
        items = Array(decoded.prefix(maxCount))
    }

    /// テキストを履歴に追加する。追加したら即 save。
    ///
    /// 除外ルール（追加せず false）:
    /// - 空 / 空白のみ
    /// - 直前（最新）と同じテキスト — 重複寄せ。編集を繰り返して同じ物が戻るノイズを防ぐ
    ///
    /// - Returns: 実際に追加されたら true。
    @discardableResult
    public func add(_ text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }
        if items.first?.text == trimmed { return false }

        items.insert(HistoryItem(text: trimmed), at: 0)
        if items.count > maxCount {
            items.removeLast(items.count - maxCount)
        }
        save()
        return true
    }

    /// 全件を JSON に書き出す。書き込み失敗（権限・ディスク）は握りつぶす
    /// — 常駐を止めないことが優先。次回 add で再試行される。
    @discardableResult
    public func save() -> Bool {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try Self.encoder.encode(items).write(to: fileURL, options: .atomic)
            return true
        } catch {
            return false
        }
    }

    /// 保存と読込で日付フォーマットを共有する（ズレる静かな空開始になる）。
    private static let encoder: JSONEncoder = {
        let encoder = JSONEncoder()
        encoder.dateEncodingStrategy = .iso8601
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return encoder
    }()

    private static let decoder: JSONDecoder = {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return decoder
    }()
}
