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

    /// 確認・適用フロー進行中のガード。**ダイアログを開んでいる間も true のまま**
    /// （モーダル中に自動チェックが走って確認ダイアログが多重表示 → 二重適用になるのを防ぐ）。
    /// 解くのは「結果をユーザーに伝え終わった後」か「適用失敗」のときだけ（`handle` が持つ）。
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
                // isBusy は handle が解く（ダイアログ表示中は握ったままにする）
                self?.handle(result, current: current, auto: auto)
            }
        }
    }

    /// `/releases/latest` を GET して Core の `SelfUpdate.decide` にかける。
    /// 認証なし・ETag なし（1 日 1 回 + 手動確認で rate limit 60/h は消費し尽くせない）。
    private static func fetchDecision(currentVersion: String) async -> CheckResult {
        // dev ビルド等非標準 bundle（版数文字列が parse 不能）は更新しない。
        // 「失敗」として扱う = 手動確認では理由を表示、自動確認は黙る（フェイルセーフ）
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

    /// 確認結果の分岐。**すべての終端で isBusy を解く**（適用に進んだ時を除く —
    /// それは適用失敗か terminate まで true のまま）。
    private func handle(_ result: CheckResult, current: String, auto: Bool) {
        switch result {
        case .upToDate:
            if !auto { presentNotice("KonpeTools v\(current) は最新です。") }
            isBusy = false
        case .waitingAsset(let version):
            // Publish 後・zip upload 前の谷間（D-14 のリリースフロー）。次回確認まで見送り。
            DiagLog.log("update: v\(version) が見つかったが zip はまだ。見送り")
            if !auto {
                presentNotice("新バージョン v\(version) が見つかりましたが、更新 zip のアップロードがまだ完了していません。少し後に再確認してください。")
            }
            isBusy = false
        case .update(let target):
            DiagLog.log("update: v\(current) → v\(target.version)")
            // 同一プロセスで「あとで」済みの版数は自動チェックでは再通知しない
            if auto, target.version == declinedVersion {
                isBusy = false
                return
            }
            confirmUpdate(target, current: current)
        case .failed(let reason):
            DiagLog.log("update check failed: \(reason)")
            if !auto { presentNotice("アップデート確認に失敗しました。\n\(reason)") }
            isBusy = false
        }
    }

    /// 更新のユーザー確認。「あとで」はその版数をメモリ保持し、自動チェックでは再通知しない。
    /// 「今アップデート」は isBusy を握ったまま適用へ進む（ terminate まで他フロー不可）。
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
            isBusy = false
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

    /// `confirmUpdate` の「今アップデート」からのみ呼ばれる（isBusy は既に true）。
    private func downloadAndApply(_ target: SelfUpdate.UpdateTarget) {
        Task.detached(priority: .userInitiated) { [weak self] in
            let outcome = await Self.apply(target)
            await MainActor.run {
                guard let self else { return }
                switch outcome {
                case .relaunching:
                    // 差し替えスクリプトが旧プロセスの終了を待って再起動する。ここでは terminate するだけ。
                    // isBusy はtrue のまま終了する（再起動まで他フローを受け付けない）
                    DiagLog.log("update: swap script spawned. terminating")
                    NSApp.terminate(nil)
                case .failed(let reason):
                    DiagLog.log("update failed: \(reason)")
                    self.isBusy = false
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
        let parent = bundle.deletingLastPathComponent()
        let work = parent.appendingPathComponent(".konpetools-update-\(target.version)", isDirectory: true)
        // パスがスクリプトのシングルクォートを壊す場所（`it's` 等）なら着手しない
        if [bundle.path, work.path].contains(where: { $0.contains("'") }) {
            return .failed("アプリのパスにクォート文字が含まれるため自動更新できません")
        }
        do {
            // 過去の中断残骸を接頭辞で掃く（対象版数が移ると個別の名前は二度と消えない）
            if let siblings = try? fm.contentsOfDirectory(atPath: parent.path) {
                for name in siblings where name.hasPrefix(".konpetools-update-") {
                    try? fm.removeItem(at: parent.appendingPathComponent(name))
                }
            }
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
            // 行頭一致で判定する（他の行に混入した文字列での化け防止）
            guard signatureInfo.split(separator: "\n").contains(where: {
                $0.hasPrefix("TeamIdentifier=\(AppIdentity.signingTeamID)")
            }) else {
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
    /// 手順: 旧プロセス終了待ち（最大 60s）→ 同一ボリューム mv 二段 → `open` 再起動。
    /// 失敗時は「退避に成功した場合だけ」旧を復元する（最初の mv が失敗しているとき
    /// bundle を触ったら復元物もなくアプリが消える）。成否は必ず
    /// `.konpetools-update.log`（bundle 隣）へ残す — DiagLog はデバッグログ ON のとき
    /// しか書けないので、差し替え失敗の事後調査にこの経路が要る。
    private static func spawnSwapScript(staged: URL, bundle: URL, work: URL) throws {
        let parent = bundle.deletingLastPathComponent()
        let old = parent.appendingPathComponent(".konpetools-old-\(getpid()).app", isDirectory: true)
        let scriptURL = work.appendingPathComponent("apply.sh")
        let script = """
        #!/bin/sh
        # KonpeTools 自己アップデート差し替え（Updater.swift 生成・使い捨て・アプリの外で走る）
        LOG='\(parent.path)/.konpetools-update.log'
        say() { echo "$(date -u '+%Y-%m-%dT%H:%M:%SZ') $1" >>"$LOG"; }
        say "swap begin (pid \(getpid()))"
        # 旧プロセス終了待ち。最大 60s（同一 uid の PID 再利用等で無限待ちにならないよう上限）
        i=0
        while kill -0 \(getpid()) 2>/dev/null && [ $i -lt 300 ]; do sleep 0.2; i=$((i+1)); done
        rm -rf '\(old.path)'
        if mv '\(bundle.path)' '\(old.path)' && mv '\(staged.path)' '\(bundle.path)'; then
          say "swap ok"
          rm -rf '\(old.path)' '\(work.path)'
        elif [ -d '\(old.path)' ]; then
          # 二段目の mv が落ちた状態。退避済みの旧を戻す
          rm -rf '\(bundle.path)' 2>/dev/null
          if mv '\(old.path)' '\(bundle.path)'; then say "swap failed, old bundle restored"; \\
          else say "swap failed, RESTORE FAILED (staged kept at \(work.path))"; fi
        else
          # 第一段の mv が失敗。live bundle は無傷。検証済み staged は work に残す
          say "swap failed before evict. live bundle untouched (staged kept at \(work.path))"
        fi
        xattr -dr com.apple.quarantine '\(bundle.path)' 2>/dev/null
        if /usr/bin/open '\(bundle.path)' 2>>"$LOG"; then say "relaunch ok"; else say "relaunch FAILED"; fi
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

    /// Info.plist の MARKETING_VERSION（読めず "development" ならチェック失敗扱いにして更新しない）。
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
