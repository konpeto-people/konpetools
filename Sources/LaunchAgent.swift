import Foundation

/// LaunchAgent のインストール/アンインストール（M3・常駐化）。
///
/// `~/Library/LaunchAgents/app.konpeto.konpetools.plist` を書き、
/// `launchctl bootstrap/bootout gui/<uid>` で現在の Aqua セッションに登録する（D-12）。
/// RunAtLoad=true / KeepAlive=false — 落ちていたら止まる。無限再起動モンスターにしない。
/// 実行は `/bin/launchctl` を Process で叩くだけ（追加依存なし）。
enum LaunchAgent {
    /// ラベルは bundle ID と同値（D-12。TCC と同じ軸で追えるように）。
    static let label = AppIdentity.bundleID

    /// plist の置き場所。
    static var plistURL: URL {
        FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/LaunchAgents/\(label).plist")
    }

    /// ログイン時起動が有効か（plist が実在するか）。launchctl の状態ではなく、ファイルとして存在しているかを見る。
    static var isInstalled: Bool {
        FileManager.default.fileExists(atPath: plistURL.path)
    }

    /// plist を書き、現在の GUI ドメインに登録する。冪等 — 既存登録は bootout してから bootstrap。
    /// - Returns: ユーザー向け結果メッセージ（ nil = 成功 相当の成功文言 ）。失敗は文言を返す。
    @discardableResult
    static func install() -> String? {
        guard let executablePath = Bundle.main.executablePath else {
            return "実行ファイルのパスを取得できませんでした"
        }
        let plist: [String: Any] = [
            "Label": label,
            "ProgramArguments": [executablePath],
            "RunAtLoad": true,
            // KeepAlive は意図的に入れない（D-12）。
        ]
        do {
            let directory = plistURL.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let data = try PropertyListSerialization.data(
                fromPropertyList: plist, format: .xml, options: 0
            )
            try data.write(to: plistURL, options: .atomic)
        } catch {
            return "plist の書き込みに失敗: \(error.localizedDescription)"
        }

        // 再インストール（.app を動かした等）に備え、既存登録は先に外す。失敗しても無視。
        _ = runLaunchctl(["bootout", guiDomain(), label])
        let result = runLaunchctl(["bootstrap", guiDomain(), plistURL.path])
        if let status = result.status, status != 0 {
            return "launchctl bootstrap 失敗 (status \(status)): \(result.output)"
        }
        return nil
    }

    /// 現在の GUI ドメインから登録を外し、plist を削除する。
    /// - Returns: 失敗文言（ nil = 成功 ）。
    @discardableResult
    static func uninstall() -> String? {
        // 未登録でも bootout は失敗してよい（その後 plist を消すので結果は同じ）。
        _ = runLaunchctl(["bootout", guiDomain(), label])
        do {
            if FileManager.default.fileExists(atPath: plistURL.path) {
                try FileManager.default.removeItem(at: plistURL)
            }
        } catch {
            return "plist の削除に失敗: \(error.localizedDescription)"
        }
        return nil
    }

    /// `gui/<uid>` — アプリ自身が動いているユーザーの GUI ドメイン。
    private static func guiDomain() -> String {
        "gui/\(getuid())"
    }

    /// launchctl を実行して (status, 標準出力+エラー)。起動失敗は status nil。
    private static func runLaunchctl(_ arguments: [String]) -> (status: Int32?, output: String) {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/launchctl")
        process.arguments = arguments
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = pipe
        do {
            try process.run()
            process.waitUntilExit()
            let data = pipe.fileHandleForReading.readDataToEndOfFile()
            let output = String(data: data, encoding: .utf8)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
            return (process.terminationStatus, output)
        } catch {
            return (nil, error.localizedDescription)
        }
    }
}
