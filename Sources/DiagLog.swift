import Foundation
import KonpeToolsCore

/// 実機切り分け診断ログ（M9 デバッグ期間中のみ）。
/// `~/Library/Application Support/KonpeTools/diag.log` へ素の追記書き込みする。
/// 統一ログ（NSLog/log stream）は実機で引数マスキング・検索不能・書式化崩れが
/// 再現し診断路として信用ならなかった（2026-12-20・kb-window-tiling）ため、
/// ファイル直書きにして開発側（agent シェル）から直接読めるようにする。
/// 役目終了後に呼び出し側ごと外してよい。
enum DiagLog {
    /// ログファイルパス（`AppSettings.defaultSupportDirectory` 集約に従う）。
    static var fileURL: URL {
        AppSettings.defaultSupportDirectory().appendingPathComponent("diag.log")
    }

    /// 1 行追記（タイムスタンプ付き）。失敗してもアプリ動作には影響させない。
    static func log(_ message: String) {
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
