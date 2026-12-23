import Foundation
import Darwin
import KonpeToolsCore

/// `KonpeTools --lt-serve` — プレゼンツールサーバの**ヘッドレスモード**（P23 §2.4 / plan P-D）。
/// メニューバー UI を立てずに HTTP サーバを起こして foreground で待つ。
/// 検査（scripts/lt-check）はこのモードの stdout からトークンを読む。
/// 本来の運用（メニューのトグル）では P-E でこのオーケストレーションを UI 側から呼ぶ。
///
/// 終了時に必ず (1) JSON 1 個書く (2) funnel を閉じる。**外部に開けたまま忘れる**のが最悪の事故
/// （LT-System `main.ts` と同じ契約。文言まで揃えて検査を素通しにする）。
enum PresentationServe {
    // MARK: - 起動

    /// 起動して返らない（exit するまで戻るな）
    static func run() -> Never {
        let env = ProcessInfo.processInfo.environment
        let args = CommandLine.arguments
        // 設定は CLI でも効く（env > 設定 > 既定）。検査は env で全既定を上書くので不変
        let settings = AppSettings()
        let port = UInt16(env["PORT"] ?? "") ?? UInt16(clampPort(settings.presentationPort))

        // 当日の保険: 電源（caffeinate -s が効かない条件を正直に叫ぶ）
        var notices: [String] = []
        if let battery = batteryWarning() { notices.append(battery) }

        // funnel は `--funnel` のときだけ。**失敗しても落とさない**（開会 5 分前に落ちるのが一番痛い）
        let wantFunnel = args.contains("--funnel")
        var funnelURL: String? = nil
        if wantFunnel {
            PresentationRuntime.markFunnelAttempt(true) // 証跡: kill -9 で死んだら次回 GUI 起動時に警告
            let opened = openFunnel(port: port)
            funnelURL = opened.url
            if funnelURL == nil {
                PresentationRuntime.markFunnelAttempt(false) // 開けていない
                out("\n⚠ --funnel: funnel を開けなかったので LAN IP のまま続けます\n   \(opened.reason)\n")
            }
        }

        // base: `--funnel` > PUBLIC_BASE_URL（env が無ければ設定）> LAN IP 自動
        // 値の実由来も決める（banner の「← …」表示。設定に落ちたのに「環境変数」は嘘）
        let rawEnvBase = env["PUBLIC_BASE_URL"] ?? ""
        let envBase: String?
        let baseOrigin: String
        if rawEnvBase.isEmpty {
            envBase = settings.presentationBaseURLOverride
            baseOrigin = "設定タブの base URL"
        } else {
            envBase = env["PUBLIC_BASE_URL"]
            baseOrigin = "環境変数 の PUBLIC_BASE_URL"
        }
        let base = resolveBase(funnelURL: funnelURL, port: port, envValue: envBase, origin: baseOrigin)

        // 状態（`--resume` は base を今日の値へ差し替えて復旧）
        let state = PresentationState(baseUrl: base.url)
        if let resumePath = resumePath(args: args, env: env) { resume(state: state, path: resumePath, baseURL: base.url) }

        let server = PresentationServer(port: port, state: state)
        do {
            try server.start()
        } catch {
            FileHandle.standardError.write(Data("プレゼンツールサーバ起動失敗: \(error)\n".utf8))
            exit(1)
        }

        // 60 秒ごとの autosave（唯一の保存。shutdown と同じ経路・同じファイル）。
        // env AUTOSAVE があればそれが絶対（0 で off / <path> で書き先）
        let autosaveFile = autosavePath(env: env)
        if let file = autosaveFile {
            let timer = DispatchSource.makeTimerSource(queue: server.queue)
            timer.schedule(deadline: .now() + .milliseconds(PresentationDefaults.autosaveEveryMs),
                           repeating: .milliseconds(PresentationDefaults.autosaveEveryMs))
            timer.setEventHandler { save(state: state, to: file) }
            timer.resume()
        }

        // SIGINT / SIGTERM → 保存 → funnel 確認 → exit（`caffeinate` 由来の子は子だけ死ぬ）
        installShutdown(state: state, queue: server.queue, funnelTried: wantFunnel, autosaveFile: autosaveFile)

        banner(state: state, port: port, base: base, notices: notices, funnelWanted: wantFunnel,
               funnelURL: funnelURL, autosaveFile: autosaveFile, open: openRequested(args: args))

        dispatchMain() // 返ってはいけない
    }

    // MARK: - 終了（1 経路）

    private static var closing = false
    private static var signalSources: [DispatchSourceSignal] = []

    private static func installShutdown(state: PresentationState, queue: DispatchQueue, funnelTried: Bool, autosaveFile: String?) {
        signal(SIGINT, SIG_IGN) // DispatchSource で受けるのでデフォルト動作は消す
        signal(SIGTERM, SIG_IGN)
        for sig in [SIGINT, SIGTERM] {
            let source = DispatchSource.makeSignalSource(signal: sig, queue: queue)
            source.setEventHandler {
                if closing { return }
                closing = true
                let saved = save(state: state, to: autosaveFile)       // 1. データ（同期書き込み）
                // 2. 外部公開（試みたなら必ず確認しに行く）。
                // 3. 証跡は**閉じた確認が取れたときだけ**消す。閉じ損ないで消すと
                //    開いたままの funnel が次回起動警告から消える（レビュー#2）。
                //    試みていない回の残骸証跡（別回の取り残し）にも触らない
                if funnelTried {
                    let closed = closeFunnel()
                    out("  " + closed.report + "\n")
                    if closed.closed { PresentationRuntime.markFunnelAttempt(false) }
                }
                out(saved != nil ? "\n保存した: \(saved!)\n" : "\n保存しませんでした（AUTOSAVE=0）\n")
                exit(0) // 司会 URL をもう一度出さない（ターミナルログにトークンを増やさない）
            }
            source.resume()
            signalSources.append(source)
        }
    }

    // MARK: - 保存

    /// 原子的書き込み 1 個（CLI / GUI 共通の byte 契約）。**非同期書き込みは exit に間に合わず
    /// 嘘の成功報告になる**ので同期で書く（TS 実測の回帰）。失敗時の報告先（CLI は stderr、GUI は
    /// DiagLog）は呼び出し側の契約が違うため、ここでは throw するだけにとどめる
    static func writeAtomic(_ text: String, to file: String) throws {
        let url = URL(fileURLWithPath: file)
        try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try Data(text.utf8).write(to: url, options: .atomic)
    }

    /// 同期で 1 個書く。**非同期書き込みは exit に間に合わず嘘の成功報告になる**（TS 実測の回帰）
    private static func save(state: PresentationState, to file: String?) -> String? {
        guard let file else { return nil }
        do {
            try writeAtomic(state.autosaveJSON(), to: file)
            return file
        } catch {
            FileHandle.standardError.write(Data("  ✗ 保存に失敗した: \(file)（\(error.localizedDescription)）\n".utf8))
            return nil
        }
    }

    /// `AUTOSAVE=0` で無効 / `AUTOSAVE=<path>` で書き先。空値は既定（TS の `|| "data/..."` と同じ方向）。
    /// 相対はホームから（既定は `PresentationDefaults`）
    static func autosavePath(env: [String: String]) -> String? {
        guard let raw = env["AUTOSAVE"] else { return defaultAutosaveFile() }
        if raw == "0" { return nil }
        if raw.isEmpty { return defaultAutosaveFile() }
        return resolveRelative(raw, fromHome: true)
    }

    static func defaultAutosaveFile() -> String {
        resolveRelative(PresentationDefaults.autosaveRelativePath, fromHome: true)
    }

    static func resolveRelative(_ path: String, fromHome: Bool) -> String {
        if path.hasPrefix("/") { return path }
        return NSHomeDirectory() + "/" + path
    }

    /// 設定ポートの UInt16 化（Core の clamp 済み値のはずだが、CLI は入力を信ぜず最後に守る）
    static func clampPort(_ value: Int) -> Int {
        min(max(value, PresentationDefaults.portRange.lowerBound), PresentationDefaults.portRange.upperBound)
    }

    // MARK: - resume

    /// `--resume <path>`（次トークンが `--` で始まるなら無視）または env `RESUME`
    private static func resumePath(args: [String], env: [String: String]) -> String? {
        if let i = args.firstIndex(of: "--resume"), i + 1 < args.count, !args[i + 1].hasPrefix("--") {
            return resolveRelative(args[i + 1], fromHome: true)
        }
        if let raw = env["RESUME"], !raw.isEmpty { return resolveRelative(raw, fromHome: true) }
        return nil
    }

    /// 復旧。**base はその回のものへ差し替える**（会場が変わればホストも変わる。昨日の QR は配れない）。
    /// 共有・拍手の幽霊は `fromSnapshot` の側で必ず捨てる
    private static func resume(state: PresentationState, path: String, baseURL: String) {
        guard FileManager.default.fileExists(atPath: path) else {
            FileHandle.standardError.write(Data("resume ファイルが見つからない: \(path)\n".utf8))
            exit(1)
        }
        guard let data = try? Data(contentsOf: URL(fileURLWithPath: path)),
              let restored = state.fromSnapshot(PresentationJSON.parse(data)) else {
            FileHandle.standardError.write(Data("resume できない（form が違うか壊れている）: \(path)\n".utf8))
            exit(1)
        }
        var session = restored
        session.baseUrl = baseURL
        state.setSession(session)
        let moved = !restored.baseUrl.isEmpty && restored.baseUrl != baseURL ? "  (base は \(restored.baseUrl) → \(baseURL))" : ""
        out("resume: \(path)  (seq \(restored.seq), items \(restored.items.count))\(moved)\n")
    }

    // MARK: - base URL

    struct Base { var url: String; var label: String; var warnings: [String] }

    private static let localPattern = "^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?$"

    /// `??` でなく**空は未指定**で読む（`.env.example` をコピーしただけの空値で
    /// QR が `/p/<token>` になった実測の回帰）。`envValue` は CLI が env / 設定から決めて渡す。
    /// `origin` は**値の実由来**（banner の「← …」）。env 空で設定にフォールバックしたのに
    /// 「環境変数」と出すとトラブル時のにせ原因になる（2026-12-22 実環境実測）
    static func resolveBase(funnelURL: String?, port: UInt16, envValue raw: String?,
                            origin: String = "環境変数 の PUBLIC_BASE_URL") -> Base {
        if let funnelURL { return Base(url: funnelURL, label: "--funnel が開いた URL", warnings: []) }
        let envValue = PresentationURLString.normalizedBase(raw ?? "")
        if envValue.isEmpty {
            if let ip = lanIPv4() {
                return Base(url: "http://\(ip):\(port)", label: "自動（LAN IP）。同じ WiFi の参加者向け", warnings: [])
            }
            return Base(url: "http://localhost:\(port)", label: "自動。**LAN IP が取れない**のでスマホからは開けません",
                        warnings: ["⚠ LAN IP が取れません。環境変数 PUBLIC_BASE_URL で手入力ができます"])
        }
        let secure = envValue.hasPrefix("https://")
        let tsnet = envValue.hasSuffix(".ts.net")
        let local = envValue.range(of: localPattern, options: .regularExpression) != nil
        var warnings: [String] = []
        if !secure && !local {
            warnings.append("""
            ⚠ base が http の外部アドレスです（\(envValue)）。この URL で開いた画面は
                コピーと画面共有が動きません（ブラウザの secure context、つまり https か
                localhost でしか許可されない）。司会だけは http://localhost:\(port)/h/… を開いてください
            """)
        }
        if tsnet {
            warnings.append(secure
                ? "⚠ ts.net を base にしています。これは **Tailscale の名前**です。会場の普通のスマホに出すなら\n     `--funnel` を付けてください（外部に公開します）。tailnet 加入者だけならこのままで開けられます"
                : "⚠ ts.net は https で書いてください（`https://\(envValue.replacingOccurrences(of: "^https?://", with: "", options: .regularExpression))`）。Funnel が TLS を終端します")
        }
        return Base(url: envValue, label: origin, warnings: warnings)
    }

    /// LAN の IPv4。`en*` を優先し、無ければ非 loopback の IPv4 を拾う（TS `lanIPv4()` と同じ「1 個目」精神）
    static func lanIPv4() -> String? {
        var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPtr) == 0, let first = ifaddrPtr else { return nil }
        defer { freeifaddrs(ifaddrPtr) }
        var fallback: String?
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let p = ptr {
            let flags = Int32(p.pointee.ifa_flags)
            let name = String(cString: p.pointee.ifa_name)
            if let addr = p.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET),
               (flags & IFF_UP) != 0, (flags & IFF_LOOPBACK) == 0 {
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: host)
                    if name == "en0" { return ip } // 有線/主インターフェース優先
                    if fallback == nil || (name.hasPrefix("en") || name.hasPrefix("awdl")) && fallback!.hasPrefix("utun") { fallback = ip }
                }
            }
            ptr = p.pointee.ifa_next
        }
        return fallback
    }

    // MARK: - 補助コマンド（tailscale / pmset / open）

    /// PATH を自力で引く（親 env の PATH をそのまま見るので、検査の偽バイナリ差し替えが効く）。
    /// **例外: GUI 起動（`open`）の既定最小 PATH のときだけ** `/usr/local/bin` と
    /// `/opt/homebrew/bin` を足す — tailscale はそのどちらかにいるのに、Finder/LaunchAgent 起動の
    /// app にはそれらが見えない（実測: メニューの funnel が ENOENT で「開けませんでした」になった）。
    /// PATH を空・専用ディレクトリに差し替える検査は最小 PATH でないので影響しない
    private static let systemMinimalPath = "/usr/bin:/bin:/usr/sbin:/sbin"
    private static func which(_ name: String) -> String? {
        let envPath = ProcessInfo.processInfo.environment["PATH"] ?? ""
        var dirs = envPath.split(separator: ":").map(String.init)
        if envPath == systemMinimalPath || dirs.isEmpty { dirs += ["/usr/local/bin", "/opt/homebrew/bin"] }
        for dir in dirs {
            let candidate = dir + "/" + name
            if FileManager.default.isExecutableFile(atPath: candidate) { return candidate }
        }
        return nil
    }

    /// 補助コマンドを拾って実行。**無い・壊れている が日常**なので throw を外へ出さない
    /// （これがないと funnel 目的で起動ごと落ちる — TS と同じ理由）。
    /// **ハング対策あり**: tailscale は未ログイン/不通時に返ってこないことがある（実測の freeze 原因）。
    /// `readDataToEndOfFile` を先に呼ぶと無限待ちになるので、終了をポーリングして
    /// タイムアウトで terminate → kill。出力は死んだ後に読む（pipe の書き手はプロセスと死ぬ）
    private static func run(_ cmd: [String], timeout: TimeInterval = 20) -> (code: Int32, out: String) {
        guard let exe = which(cmd[0]) else { return (-1, "ENOENT: \(cmd[0])") }
        let process = Process()
        process.executableURL = URL(fileURLWithPath: exe)
        process.arguments = Array(cmd.dropFirst())
        let pipe = Pipe()
        process.standardOutput = pipe
        process.standardError = pipe
        do { try process.run() } catch { return (-1, error.localizedDescription) }
        var timedOut = false
        let deadline = Date().addingTimeInterval(timeout)
        while process.isRunning {
            if Date() >= deadline { timedOut = true; process.terminate(); break } // SIGTERM
            usleep(50_000)
        }
        if timedOut {
            let grace = Date().addingTimeInterval(2)
            while process.isRunning, Date() < grace { usleep(50_000) }
            if process.isRunning { kill(process.processIdentifier, SIGKILL) } // 最後の手（Darwin kill）
        }
        process.waitUntilExit()
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        let text = String(decoding: data, as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines)
        if timedOut { return (-2, text.isEmpty ? "タイムアウト（\(Int(timeout)) 秒）。tailscale が応答しません" : text + "\n(タイムアウト)") }
        return (process.terminationStatus, text)
    }

    /// tailscale は**失敗しても exit 0** を返すことがある（実測）。`--reset` で「閉じた」と嘘を言うと
    /// 外部に開けたまま終える＝公共安全側。文字列でも確かめる
    private static func cliFailed(_ out: String) -> Bool {
        let lower = out.lowercased()
        return ["fail", "error", "unknown", "not running", "logged out"].contains { lower.contains($0) }
    }

    /// funnel を開ける。**tailscale 1.52+ の公式構文は `funnel --bg <port>`**（公式ドキュメント実読 2026-12-22:
    /// `--bg` 無しは**前景セッションで返ってこない**）。実測事故: 旧構文で呼び続け、1.106 ではハング →
    /// タイムアウトで kill → 「開けませんでした」の嘘 + funnel は取り残された。
    /// 成功判定は **exit 0 + URL 実在**（tailscale は失敗でも exit 0 ことがある＝LT 実測なので URL 必須。
    /// 逆に成功出力に "error" の語があがるため、成功パスで文言検索してはいけない）
    /// - Returns: url（開けたなら末尾 `/` 無し）と reason（失敗時の tailscale 1 行目）
    static func openFunnel(port: UInt16) -> (url: String?, reason: String) {
        let res = run(["tailscale", "funnel", "--bg", String(port)])
        if let found = firstURL(in: res.out), res.code == 0 {
            // 末尾 `/` を残すと `${base}/p/` が `//p/` になり、その QR が読めない（URL は QR に載る）
            return (PresentationURLString.normalizedBase(found), "")
        }
        if res.code == 0 && firstURL(in: res.out) == nil {
            return (nil, res.out.split(separator: "\n").first.map(String.init) ?? "出力に URL が無い（exit 0 の失敗）")
        }
        return (nil, res.out.split(separator: "\n").first.map(String.init) ?? "tailscale exit \(res.code)")
    }

    private static func firstURL(in text: String) -> String? {
        text.split(whereSeparator: { $0 == " " || $0 == "\n" || $0 == "\r" || $0 == "\t" })
            .first(where: { $0.hasPrefix("https://") }).map(String.init)
    }

    /// funnel を閉じる。**tailscale 1.52+ は `funnel reset` サブコマンド**
    /// （旧 `--reset` フラグは消えている — 1.106 実測で "flag provided but not defined: -reset"。
    /// つまり旧実装は新しい tailscale では黙って閉じられていなかった = 取り残しの真犯人）。
    /// 古い tailscale には `--reset` にフォールバックする。報告文を返す（CLI は stdout、GUI は dialog）。
    /// `closed` は**閉じた確認が取れたか**。証跡フラグを消してよいのはここが true のときだけ
    /// （失敗時に証跡を消すと、開いたままの funnel が次回起動警告から消える — レビュー#2）。
    /// `timeout` は tailscale 1 コマンド待ちの上限。**終了フックでは短く**呼ぶ
    /// （既定 20s + grace 2s をメインで待てない — レビュー#5）
    static func closeFunnel(timeout: TimeInterval = 20) -> (closed: Bool, report: String) {
        var res = run(["tailscale", "funnel", "reset"], timeout: timeout)
        let lower = res.out.lowercased()
        if res.code != 0, lower.contains("not defined") || lower.contains("unknown command") || lower.contains("unrecognized") {
            res = run(["tailscale", "funnel", "--reset"], timeout: timeout) // 1.52 より前のための互済
        }
        let ok = res.code == 0 && !cliFailed(res.out)
        return (ok, ok
            ? "funnel を閉じた"
            : "⚠ funnel を閉じられません。`tailscale funnel reset` を手で実行してください（外部に開いたままの可能性があります）")
    }

    /// caffeinate の `-s` は AC 電源のときだけ効く。一番安い保険
    static func batteryWarning() -> String? {
        let res = run(["pmset", "-g", "batt"])
        if res.code != 0 { return nil } // macOS 以外では出さない
        return res.out.contains("AC Power") ? nil
            : "⚠ 電源ケーブルが接続されていません（バッテリー駆動）。caffeinate -s は効かず、蓋を閉じるとスリープします"
    }

    // MARK: - 司会画面をブラウザで開く

    /// 司会運用は常にこの Mac なので **base でなく localhost**（コピーと画面共有は secure context 限定、
    /// LAN IP の http だとボタンが黙って死む）。開けなくても落とさない: URL を出して人が開く
    private static func openRequested(args: [String]) -> Bool {
        // `--no-open` が `--open` に勝つ（ssh・ヘッドレス・検査が押さえられる）
        !args.contains("--no-open") && args.contains("--open")
    }

    // MARK: - 起動 banner

    private static func banner(state: PresentationState, port: UInt16, base: Base, notices: [String],
                               funnelWanted: Bool, funnelURL: String?, autosaveFile: String?, open: Bool) {
        let t = state.session.tokens
        let participant = "\(base.url)/p/\(t.p)"
        let hostLocal = "http://localhost:\(port)/h/\(t.h)"

        // 先に banner 本文を全部 stdout へ（検査・人が待っている。open の実行時間を待たせない）。
        // 開くのは **司会 URL を localhost** で。base が LAN IP の http でも localhost
        // （コピーと画面共有は secure context 限定、LAN IP の http だとボタンが黙って死む）
        var text = """

        座談会サーバ  http://localhost:\(port)/

          base    \(base.url)     ← \(base.label)
        """
        let all = base.warnings + notices
        if !all.isEmpty { text += "\n\n" + all.map { "  \($0)" }.joined(separator: "\n") }
        text += """

          参加者  \(participant)     ← ★QR はこれ。開会直前にこの場で撮ってもらう（URL は毎回変わる）
          上映    \(base.url)/d/\(t.d)
          司会    \(base.url)/h/\(t.h)     ← ★これだけは画面にも他人にも出さない
        """
        out(text + "\n")

        // open は banner の後。結果行は司会行の直後に続く（`open` が無ければ落ちず手で開く URL を出す）
        if open {
            let opened = run(["open", hostLocal]).code == 0
            out(opened
                ? "          ✔ localhost で開いた（ウィンドウに出なければ上の URL をブラウザへ）\n"
                : "          ⚠ ブラウザを開けなかった。\(hostLocal) を手で開いて\n")
        }

        let funnelLine = funnelURL != nil
            ? "funnel: 開いています \(funnelURL!)（Ctrl-C で閉じます）"
            : funnelWanted
                ? "funnel: 開けませんでした（上の警告を見て）。今は LAN IP 版で運用できます"
                : "funnel: 閉じています（外部に公開するときだけ `--funnel`）"
        let saveLine = autosaveFile != nil
            ? "60 秒ごとに \(autosaveFile!) へ自動保存。Ctrl-C でも同じファイルを書きます"
            : "自動保存は off（AUTOSAVE=0）"
        out("""
          マイク  \(base.url)/m/\(t.m)     ← 字幕をつけるならここで開く（マイクは https か localhost でしか開けない）

          \(funnelLine)
          \(saveLine)
          蓋を閉じるとスリープします。AC 電源 + 蓋を開けたまま。開発でブラウザを別に開くなら http://localhost:\(port)

        """)
    }

    private static func out(_ s: String) {
        FileHandle.standardOutput.write(Data(s.utf8))
    }
}
