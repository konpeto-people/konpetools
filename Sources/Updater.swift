import AppKit
import KonpeToolsCore

/// 自己アップデートモジュール（R6）。public repo の GitHub Releases API を定期的に確認し、
/// 新しい配布 zip が上がっていたら「ダウンロード → 署名検証 → bundle 差し替え → 再起動」を
/// ユーザー確認の上で実行する。方針の根拠は `doc/feasibility-self-update.md` / `doc/plan-self-update.md`。
///
/// - 未公証配布なので **署名がそのまま完全性検証**（`codesign --verify --strict` +
///   TeamIdentifier 一致）。digest 添付はしない（`kb-signing-tcc.md`）
/// - URLSession 自前ダウンロードは quarantine を付けないので Gatekeeper に弾かれない。
///   bundle ID + TeamID 不変の差し替えなので TCC 権限もそのまま（D-2）
/// - メインスレッドからのみ触る（`ClipboardHistoryModule` と同じ設計）。
///   ネットワークと展開・検証は `Task.detached` の背景でやり、結果だけメインへ戻す
final class Updater: Utility, @unchecked Sendable {
    let id = "self-update"
    let displayName = "自己アップデート"

    /// ダウンロード・確認ダイアログ中の重入ガード（メニュー連打と自動チェックの重複防止）。
    private var isBusy = false

    /// 「あとで」を押した版数。**メモリのみ・再起動で消える**。
    /// 同一プロセスの生存中は同じ版数を自動で再通知しない（手動確認は常に答える）。
    private var declinedVersion: String?

    // MARK: - 起動

    /// 起動 10s 後に 1 回自動確認し、以後 `defaultUpdateCheckInterval`（1 日）ごと。
    func start() {
        let first = Timer(timeInterval: Self.startupDelay, repeats: false) { [weak self] _ in
            self?.check(auto: true)
        }
        RunLoop.main.add(first, forMode: .common)
        let daily = Timer(timeInterval: AppSettings.defaultUpdateCheckInterval, repeats: true) { [weak self] _ in
            self?.check(auto: true)
        }
        RunLoop.main.add(daily, forMode: .common)
    }

    private static let startupDelay: TimeInterval = 10

    /// メニュー「アップデートを確認…」。最新・失敗もメッセージで答える（自動確認は静か）。
    func checkFromMenu() {
        check(auto: false)
    }

    // MARK: - 確認

    private enum CheckResult {
        case upToDate
        case waitingAsset(String)
        case update(SelfUpdate.UpdateTarget)
        case failed(String)
    }

    private func check(auto: Bool) {
        guard !isBusy else { return }
        isBusy = true
        let current = Self.currentVersion
        Task.detached(priority: .background) { [weak self] in
            let result = await Self.fetchDecision(currentVersion: current)
            await MainActor.run {
                self?.isBusy = false
                self?.handle(result, current: current, auto: auto)
            }
        }
    }

    /// `/releases/latest` を GET して Core の `SelfUpdate.decide` にかける。
    /// 認証なし・ETag なし（1 日 1 回 + 手動確認で rate limit 60/h は消費し尽くせない）。
    private static func fetchDecision(currentVersion: String) async -> CheckResult {
        // dev ビルド等非標準 bundle（版数文字列が parse 不能）は更新そのものを対象外にする
        guard SelfUpdate.parseVersion(currentVersion) != nil else {
            return .failed("現行版数を特定できません（\(currentVersion)）")
        }
        guard let url = URL(string: "https://api.github.com/repos/\(AppIdentity.releaseRepo)/releases/latest") else {
            return .failed("確認先 URL を組み立てできません")
        }
        var request = URLRequest(url: url)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.setValue("KonpeTools/\(currentVersion)", forHTTPHeaderField: "User-Agent")
        request.timeoutInterval = 30
        do {
            let (data, response) = try await URLSession(configuration: .ephemeral).data(for: request)
            guard let http = response as? HTTPURLResponse else { return .failed("HTTP 以外の応答でした") }
            guard http.statusCode == 200 else { return .failed("GitHub API が status \(http.statusCode) を返しました") }
            let release = try JSONDecoder().decode(ReleaseInfo.self, from: data)
            switch SelfUpdate.decide(release: release, currentVersion: currentVersion) {
            case .upToDate: return .upToDate
            case .waitingAsset(let version): return .waitingAsset(version)
            case .update(let target): return .update(target)
            }
        } catch {
            return .failed(error.localizedDescription)
        }
    }

    private func handle(_ result: CheckResult, current: String, auto: Bool) {
        switch result {
        case .upToDate:
            if !auto { presentNotice("KonpeTools v\(current) は最新です。") }
        case .waitingAsset(let version):
            // Publish 後・zip upload 前の谷間（D-14 のリリースフロー）。次回確認まで見送り。
            DiagLog.log("update: v\(version) が見つかったが zip はまだ。見送り")
            if !auto {
                presentNotice("新バージョン v\(version) が見つかりましたが、更新 zip のアップロードがまだ完了していません。少し後に再確認してください。")
            }
        case .update(let target):
            DiagLog.log("update: v\(current) → v\(target.version)")
            // 同一プロセスで「あとで」済みの版数は自動チェックでは再通知しない
            if auto, target.version == declinedVersion { return }
            confirmUpdate(target, current: current)
        case .failed(let reason):
            DiagLog.log("update check failed: \(reason)")
            if !auto { presentNotice("アップデート確認に失敗しました。\n\(reason)") }
        }
    }

    /// 更新のユーザー確認。「あとで」はその版数をメモリ保持し、自動チェックでは再通知しない。
    private func confirmUpdate(_ target: SelfUpdate.UpdateTarget, current: String) {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = "新しいバージョン v\(target.version) があります"
        alert.informativeText = "現行 v\(current)。\nダウンロードして今アップデートしますか？"
        alert.addButton(withTitle: "今アップデート")
        alert.addButton(withTitle: "あとで")
        if alert.runModal() == .alertFirstButtonReturn {
            downloadAndApply(target)
        } else {
            declinedVersion = target.version
        }
    }

    // MARK: - 適用

    private enum ApplyOutcome {
        case relaunching
        case failed(String)
    }

    /// 適用中のユーザ向け失敗文言（内部詳細は DiagLog に残して現状維持を明示する）。
    private struct ApplyError: LocalizedError {
        let message: String
        var errorDescription: String? { message }
    }

    private func downloadAndApply(_ target: SelfUpdate.UpdateTarget) {
        isBusy = true
        Task.detached(priority: .userInitiated) { [weak self] in
            let outcome = await Self.apply(target)
            await MainActor.run {
                guard let self else { return }
                self.isBusy = false
                switch outcome {
                case .relaunching:
                    // 差し替えスクリプトが旧プロセスの終了を待って再起動する。ここでは terminate するだけ。
                    DiagLog.log("update: swap script spawned. terminating")
                    NSApp.terminate(nil)
                case .failed(let reason):
                    DiagLog.log("update failed: \(reason)")
                    self.presentNotice("アップデートに失敗しました。\n\(reason)\n現行版のまま継続します。")
                }
            }
        }
    }

    /// ダウンロード → 展開 → 検証 → 差し替えスクリプト発火。**すべて背景**（メインを止めない）。
    /// 検証を通らなかったら差し替え前に必ず中断する（フェイルセーフ）。
    private static func apply(_ target: SelfUpdate.UpdateTarget) async -> ApplyOutcome {
        let fm = FileManager.default
        let bundle = Bundle.main.bundleURL
        // 展開先は bundle と**同一ボリューム**の隠しディレクトリ。mv（rename）で差し替えるため、
        // 巻跨ぎコピーの「無い状態」窓を作らない。
        let work = bundle.deletingLastPathComponent()
            .appendingPathComponent(".konpetools-update-\(target.version)", isDirectory: true)
        // パスがスクリプトのシングルクォートを壊す場所（`it's` 等）なら着手しない
        if [bundle.path, work.path].contains(where: { $0.contains("'") }) {
            return .failed("アプリのパスにクォート文字が含まれるため自動更新できません")
        }
        do {
            try? fm.removeItem(at: work) // 前回失敗残骸
            try fm.createDirectory(at: work, withIntermediateDirectories: true)
            var request = URLRequest(url: target.downloadURL)
            request.timeoutInterval = 120
            let (downloaded, _) = try await URLSession(configuration: .ephemeral).download(for: request)
            let zip = work.appendingPathComponent("update.zip")
            try fm.moveItem(at: downloaded, to: zip)

            // build.sh が --keepParent で作るので top level に KonpeTools.app 1 個
            let staged = work.appendingPathComponent("KonpeTools.app", isDirectory: true)
            try runTool("/usr/bin/ditto", ["-x", "-k", zip.path, work.path])

            // 検証 1: zip の中身が約束どおりの版数か（取り違え防止）
            let plistURL = staged.appendingPathComponent("Contents/Info.plist")
            guard let plist = NSDictionary(contentsOf: plistURL),
                  let stagedVersion = plist["CFBundleShortVersionString"] as? String,
                  stagedVersion == target.version else {
                throw ApplyError(message: "更新 zip の版数が約束と違います（v\(target.version) のはず）")
            }
            // 検証 2: 署名。未公証配布ではこれが信頼アンカー（kb-signing-tcc の機械検証と同じ口）
            try runTool("/usr/bin/codesign", ["--verify", "--strict", staged.path])
            let signatureInfo = try runTool("/usr/bin/codesign", ["-dvv", staged.path])
            guard signatureInfo.contains("TeamIdentifier=\(AppIdentity.signingTeamID)") else {
                throw ApplyError(message: "署名の TeamID が正式署名（\(AppIdentity.signingTeamID)）と一致しません")
            }

            try spawnSwapScript(staged: staged, bundle: bundle, work: work)
            return .relaunching
        } catch {
            try? fm.removeItem(at: work)
            return .failed(error.localizedDescription)
        }
    }

    /// 使い捨ての差し替えスクリプトを書いて切り離し実行する。
    /// 手順: 旧プロセス終了待ち → 同一ボリューム mv 二段（失敗時 mv で旧を復元）→ `open` 再起動。
    /// `mv` なので「bundle が無い状態」の実質窓は 2 つの mv の間の短時間だけ。
    private static func spawnSwapScript(staged: URL, bundle: URL, work: URL) throws {
        let old = bundle.deletingLastPathComponent()
            .appendingPathComponent(".konpetools-old-\(getpid()).app", isDirectory: true)
        let scriptURL = work.appendingPathComponent("apply.sh")
        let script = """
        #!/bin/sh
        # KonpeTools 自己アップデート差し替え（Updater.swift 生成・使い捨て）
        while kill -0 \(getpid()) 2>/dev/null; do sleep 0.2; done
        rm -rf '\(old.path)'
        if mv '\(bundle.path)' '\(old.path)' && mv '\(staged.path)' '\(bundle.path)'; then
          rm -rf '\(old.path)'
        else
          rm -rf '\(bundle.path)' 2>/dev/null
          mv '\(old.path)' '\(bundle.path)' 2>/dev/null
        fi
        xattr -dr com.apple.quarantine '\(bundle.path)' 2>/dev/null
        /usr/bin/open '\(bundle.path)'
        rm -rf '\(work.path)'
        rm -f "$0"
        """
        try script.write(to: scriptURL, atomically: true, encoding: .utf8)
        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/bin/sh")
        process.arguments = [scriptURL.path]
        // wait しない — アプリ終了後も launchd 継承で走り続ける（切り離し）
        try process.run()
    }

    /// 指定実行ファイル・引数で待って、stdout+stderr を返す。非 0 終了は失敗 throw。
    /// ponytail: `LaunchAgent` の private runLaunchctl と同型。3 つ目の使い手が現れたら共通ヘルパへ
    @discardableResult
    private static func runTool(_ executable: String, _ arguments: [String]) throws -> String {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: executable)
        process.arguments = arguments
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = pipe
        try process.run()
        process.waitUntilExit()
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        let output = String(data: data, encoding: .utf8) ?? ""
        guard process.terminationStatus == 0 else {
            throw ApplyError(message: "\(executable) が失敗しました（status \(process.terminationStatus)）: \(output)")
        }
        return output
    }

    // MARK: - 補助

    /// Info.plist の MARKETING_VERSION（読めず "development" なら更新対象外になる）。
    private static var currentVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "development"
    }

    /// LSUIElement なので、ダイアログを出すときだけフロントに持ってくる。
    private func presentNotice(_ text: String) {
        NSApp.activate(ignoringOtherApps: true)
        let alert = NSAlert()
        alert.messageText = text
        alert.addButton(withTitle: "OK")
        alert.runModal()
    }
}
