import AppKit
import IOKit.pwr_mgt
import KonpeToolsCore

/// GUI 運用のプレゼンサーバ実行時（P-E / D-18）。
///
/// `--lt-serve`（`PresentationServe`）と同じ部品（server / state / autosave / funnel）を使うが、
/// シグナルも exit も触らない。**メニューのトグル開始 / 停止**で、終了 1 経路の契約
/// （保存 → funnel reset）は `stop()` が同じ順番で守る。
/// メインスレッドからのみ触る前提（`BatteryCenter` と同じ `@unchecked Sendable` 方針）。
final class PresentationRuntime: @unchecked Sendable {
    private let settings: AppSettings
    private var server: PresentationServer?
    private var state: PresentationState?
    private var autosaveTimer: DispatchSourceTimer?

    /// 起動時のポート（起動後に設定を変えても稼働中は据え置き。設定反映は次回起動）
    private(set) var startedPort: UInt16 = UInt16(PresentationDefaults.port)
    /// funnel を**開けた**ときの URL。nil でも `funnelTried` なら閉じ確認には行く
    private(set) var funnelURL: String?
    private var funnelTried = false

    /// スリープ防止（D-18: トグル ON 期間のみ）。App Nap 防止トークン + IOPMAssertion ×2
    private var napToken: NSObjectProtocol?
    private var systemAssertion: IOPMAssertionID = 0
    private var displayAssertion: IOPMAssertionID = 0

    /// 直近の起動警告（電源・base）。UI が「⚠」付きで再表示できる
    private(set) var lastWarnings: [String] = []

    init(settings: AppSettings) {
        self.settings = settings
    }

    var isRunning: Bool { server != nil }

    /// 稼働中 base（funnel 開けば funnel URL に差し替わっている）
    var baseURL: String { state?.session.baseUrl ?? "" }
    var participantURL: String {
        guard let s = state?.session else { return "" }
        return "\(s.baseUrl)/p/\(s.tokens.p)"
    }
    /// 司会運用はこの Mac なので **localhost**（base が LAN IP の http でも。secure context 事情）
    var hostLocalURL: String {
        guard let h = state?.session.tokens.h else { return "" }
        return "http://localhost:\(startedPort)/h/\(h)"
    }

    /// 「続きを再開」の的。autosave ファイルが実在するときだけメニューに出す
    var resumeAvailable: Bool {
        FileManager.default.fileExists(atPath: PresentationServe.defaultAutosaveFile())
    }

    // MARK: - 開始 / 停止

    /// 開始。**失敗時はエラー文を返して半端に開始しない**（呼び出し側は alert へ）。
    /// - Parameter resumePath: 復旧元（nil で新規セッション）
    @discardableResult
    func start(resumePath: String?) -> String? {
        guard server == nil else { return nil } // 二重開始は無視（メニューは出さないが咄嗟の連打）
        let port = UInt16(PresentationServe.clampPort(settings.presentationPort))
        startedPort = port

        var notices: [String] = []
        if let battery = PresentationServe.batteryWarning() { notices.append(battery) }

        // GUI 起動では funnel は閉じて始める。開けるのはメニューの明示操作（外部公開は人手判断）
        let base = PresentationServe.resolveBase(funnelURL: nil, port: port, envValue: settings.presentationBaseURLOverride)

        let st = PresentationState(baseUrl: base.url)
        if let path = resumePath {
            if let err = Self.restore(st, from: path, baseURL: base.url) { return err }
        }

        let srv = PresentationServer(port: port, state: st)
        do {
            try srv.start()
        } catch {
            return "ポート \(port) を取れません（`--lt-serve` や他アプリが起動していませんか？）\n\(error.localizedDescription)"
        }
        server = srv
        state = st
        lastWarnings = base.warnings + notices

        // autosave: 設定 OFF ならタイマー無し。書くと終了は**同じファイル・同じ経路**（終了 1 経路）
        if settings.presentationAutosaveEnabled {
            let file = PresentationServe.defaultAutosaveFile()
            let timer = DispatchSource.makeTimerSource(queue: srv.queue)
            timer.schedule(deadline: .now() + .milliseconds(PresentationDefaults.autosaveEveryMs),
                           repeating: .milliseconds(PresentationDefaults.autosaveEveryMs))
            timer.setEventHandler { [weak st] in if let st { Self.save(st, to: file) } }
            timer.resume()
            autosaveTimer = timer
        }
        beginSleepAssertions()
        DiagLog.log("lt start port=\(port) base=\(base.url) resume=\(resumePath ?? "-")")
        return nil
    }

    /// 停止: タイマー停止 → **保存** → funnel 閉じる → サーバ停止 → アサーション解除。
    /// 順序は `--lt-serve` の終了 1 経路と同じ（保存が先。外部公開を閉じるのが後）
    func stop() {
        guard server != nil else { return }
        autosaveTimer?.cancel()
        autosaveTimer = nil
        // 設定 OFF でも終了前は保存する（「自動保存 off = 保存しない」ではない。
        // off が意味するのは「60 秒ごとを書かない」だけ。落ちる前の 1 個は保険）
        if let st = state { Self.save(st, to: PresentationServe.defaultAutosaveFile()) }
        if funnelTried { PresentationServe.closeFunnel() } // 開け損ないでも確認しに行く（CLI と同じ約束）
        funnelTried = false
        funnelURL = nil
        server?.stop()
        server = nil
        state = nil
        endSleepAssertions()
        DiagLog.log("lt stop")
    }

    /// メニュー「いま保存」。終了前の手動保険（自動保存 ON/OFF に関係なく書ける）
    func saveNow() -> String? {
        guard let st = state else { return nil }
        return Self.save(st, to: PresentationServe.defaultAutosaveFile())
    }

    // MARK: - funnel 開閉（稼働中）

    /// funnel を開ける / 閉じる。**base がその場で切り替わる**ので配る URL と QR が変わる —
    /// 司会はモーダルを開き直して QR を**見せ直す**運用（開会直前に撮ってもらう前提と一致）
    /// - Returns: 続行時の報告文（失敗しても落とさない。LAN IP 版が続く）
    func toggleFunnel() -> String? {
        guard isRunning, let st = state else { return nil }
        if funnelURL == nil {
            funnelTried = true
            guard let url = PresentationServe.openFunnel(port: startedPort) else {
                funnelTried = false
                return "funnel を開けませんでした。LAN IP 版のまま続けます"
            }
            funnelURL = url
            st.setBaseUrl(url)
            DiagLog.log("lt funnel open \(url)")
            return "funnel を開きました: \(url)\n配る URL と QR が変わりました。司会モーダルを開き直して QR を見せてください"
        }
        PresentationServe.closeFunnel()
        funnelTried = false
        funnelURL = nil
        let plain = PresentationServe.resolveBase(funnelURL: nil, port: startedPort, envValue: settings.presentationBaseURLOverride)
        st.setBaseUrl(plain.url)
        DiagLog.log("lt funnel close")
        return "funnel を閉じました。base は \(plain.url) に戻りました（QR を見せ直してください）"
    }

    // MARK: - 復旧・保存（CLI と同じ byte 契約）

    /// 復旧。**base はその回のものへ差し替える**（CLI `resume()` の GUI 版。失敗は exit でなく文で返す）
    private static func restore(_ state: PresentationState, from path: String, baseURL: String) -> String? {
        let full = PresentationServe.resolveRelative(path, fromHome: true)
        guard FileManager.default.fileExists(atPath: full) else { return "resume ファイルが見つからない: \(full)" }
        guard let data = try? Data(contentsOf: URL(fileURLWithPath: full)),
              let restored = state.fromSnapshot(PresentationJSON.parse(data)) else {
            return "resume できない（form が違うか壊れている）: \(full)"
        }
        var session = restored
        session.baseUrl = baseURL
        state.setSession(session)
        return nil
    }

    /// 同期で 1 個書く（CLI と同じ。非同期は終了に間に合わず嘘の成功報告になる）
    @discardableResult
    private static func save(_ state: PresentationState, to file: String) -> String? {
        let url = URL(fileURLWithPath: file)
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(state.autosaveJSON().utf8).write(to: url, options: .atomic)
            return file
        } catch {
            DiagLog.log("lt save FAILED \(file) \(error.localizedDescription)")
            return nil
        }
    }

    // MARK: - スリープ防止（トグル ON 期間のみ・D-18）

    /// 常駐アプリがプレゼン外でスリープをブロックする理由はないので、**稼働中だけ**持つ。
    /// - `beginActivity(.latencyCritical)`: App Nap 防止（メニューバー app は無操作で Nap される）
    /// - `PreventUserIdleSystemSleep`: アイドルシステムスリープ防止（`caffeinate -s` 相当）
    /// - `PreventUserIdleDisplaySleep`: 上映が暗くなる防止（この Mac が上映機でもある運用向け）
    private func beginSleepAssertions() {
        napToken = ProcessInfo.processInfo.beginActivity(
            options: .latencyCritical, reason: "座談会プレゼン配信中（SSE/App Nap 防止）")
        IOPMAssertionCreateWithName(
            kIOPMAssertionTypePreventUserIdleSystemSleep as CFString,
            IOPMAssertionLevel(kIOPMAssertionLevelOn),
            "座談会プレゼン配信中" as CFString, &systemAssertion)
        IOPMAssertionCreateWithName(
            kIOPMAssertionTypePreventUserIdleDisplaySleep as CFString,
            IOPMAssertionLevel(kIOPMAssertionLevelOn),
            "座談会プレゼン上映中" as CFString, &displayAssertion)
    }

    private func endSleepAssertions() {
        if systemAssertion != 0 { IOPMAssertionRelease(systemAssertion); systemAssertion = 0 }
        if displayAssertion != 0 { IOPMAssertionRelease(displayAssertion); displayAssertion = 0 }
        if let napToken { ProcessInfo.processInfo.endActivity(napToken); self.napToken = nil }
    }
}
