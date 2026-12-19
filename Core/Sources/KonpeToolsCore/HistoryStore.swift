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

    /// 件数上限。超過で古い尾を落とす。M3 で後から変更可（`updateMaxCount`）。
    public private(set) var maxCount: Int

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
        // 過去に重複込みで保存していたファイルも、読込時に最初の出現（= 最新）だけ残して整える。
        var seen = Set<String>()
        items = decoded.filter { seen.insert($0.text).inserted }.prefix(maxCount).map { $0 }
    }

    /// テキストを履歴に追加する（**グローバル一意・move-to-front**）。追加したら即 save。
    ///
    /// 挙動（2026-12-17 ユーザー要望。選んだ項目が重複して並ぶのが不快だった）:
    /// - 空 / 空白のみ → 追加しない（false）
    /// - すでに先頭に同じテキスト → 何もしない（false）— 直後重複のノイズもこれで消える
    /// - リスト中に同じテキスト → 古い位置を消して先頭に移動（true）
    /// - どちらもでない → 先頭に挿入（true）
    ///
    /// - Returns: リストが実際に変わったとき true。
    @discardableResult
    public func add(_ text: String) -> Bool {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return false }

        if let existing = items.firstIndex(where: { $0.text == trimmed }) {
            if existing == 0 { return false }
            items.remove(at: existing)
        }
        items.insert(HistoryItem(text: trimmed), at: 0)
        trimToMax()
        save()
        return true
    }

    /// 上限を変更する（設定 UI からのその場反映用）。縮小時は超過分を落として save。
    public func updateMaxCount(_ newMax: Int) {
        maxCount = max(1, newMax)
        if trimToMax() { save() }
    }

    /// 件数超過なら尾（最古）を落として上限に収める。実際にリストが変わったか返す
    /// （`add` は無条件 save、`updateMaxCount` は変化時のみ save — 現行挙動のまま共用）。
    @discardableResult
    private func trimToMax() -> Bool {
        guard items.count > maxCount else { return false }
        items.removeLast(items.count - maxCount)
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
