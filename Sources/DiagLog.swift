import Foundation
import KonpeToolsCore

/// 実機切り分け診断ログ。`~/Library/Application Support/KonpeTools/diag.log` へ
/// 素の追記書き込みする（M11 で恒久化）。統一ログ（NSLog/log stream）は実機で
/// 引数マスキング・検索不能・書式化崩れが再現し診断路として信用ならなかった
/// （2026-12-20・kb-window-tiling）ため、ファイル直書きにして外部から読めるようにする。
/// 設定 UI「ヘルプ」タブのデバッグスイッチ（`AppSettings.debugLogEnabled`）で
/// ON の間だけ書く。読み取りは呼ばれる度 — 遷移時のみ呼ばれる低頻度なので素読みで足りる。
enum DiagLog {
    private static let settings = AppSettings()

    /// ログファイルパス（`AppSettings.defaultSupportDirectory` 集約に従う）。
    static var fileURL: URL {
        AppSettings.defaultSupportDirectory().appendingPathComponent("diag.log")
    }

    /// 1 行追記（タイムスタンプ付き）。スイッチ OFF のときは何もしない。
    /// 失敗してもアプリ動作には影響させない。
    static func log(_ message: String) {
        guard settings.debugLogEnabled else { return }
        let stamp = ISO8601DateFormatter().string(from: Date())
        guard let data = "\(stamp) \(message)\n".data(using: .utf8) else { return }
        if let handle = FileHandle(forWritingAtPath: fileURL.path) {
            defer { try? handle.close() }
            handle.seekToEndOfFile()
            handle.write(data)
        } else {
            try? FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(),
                                                     withIntermediateDirectories: true)
            try? data.write(to: fileURL)
        }
    }
}
