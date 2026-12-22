import AppKit
import IOKit.pwr_mgt
import KonpeToolsCore

/// GUI 運用のプレゼンサーバ実行時（P-E / D-18）。
///
/// `--lt-serve`（`PresentationServe`）と同じ部品（server / state / autosave / funnel）を使うが、
/// シグナルも exit も触らない。**メニューのトグル開始 / 停止**で、終了 1 経路の契約
/// （保存 → funnel reset）は `stop()` が同じ順番で守る。
/// メインスレッドから触るのが基本。funnel 状態（URL/証跡）は opQueue と交差するためロックで
/// 保護し、PresentationState の読み書きは server.queue 経由に集約した（レビュー#4）
final class PresentationRuntime: @unchecked Sendable {
    private let settings: AppSettings
    private var server: PresentationServer?
    private var state: PresentationState?

    /// funnel 操作専用の直列キュー。**tailscale 呼び出しは数秒〜ハングすることがある**ため
    /// メインスレッドで待たせない（実測: メインで待ってメニュー/ホットキーごと固まった）
    private let opQueue = DispatchQueue(label: "app.konpeto.konpetools.lt.funnel")
    /// funnel 操作中の連打防止（opQueue 上でしか触らない）
    private var funnelBusy = false

    /// 起動時のポート（起動後に設定を変えても稼働中は据え置き。設定反映は次回起動）
    private(set) var startedPort: UInt16 = UInt16(PresentationDefaults.port)
    // funnel 状態（URL・試行証跡）は opQueue（トグル書き）× メイン（メニュー・stop 読み）で
    // 交差する。`@unchecked Sendable` の「メインからしか触らない」が実質破れていたため
    // ロックで守る（レビュー#4）。funnelBusy だけが opQueue 専有
    private let funnelLock = NSLock()
    private var _funnelURL: String?
    private var _funnelTried = false
    /// funnel を**開けた**ときの URL。nil でも `funnelTried` なら閉じ確認には行く
    var funnelURL: String? { funnelLocked { _funnelURL } }
    /// 「開ける試みをした」印（stop 時の閉じ確認の的）
    var funnelTried: Bool { funnelLocked { _funnelTried } }
    private func funnelLocked<T>(_ block: () -> T) -> T {
        funnelLock.lock(); defer { funnelLock.unlock() }; return block()
    }
    private func setFunnelState(url: String?, tried: Bool) {
        funnelLocked { _funnelURL = url; _funnelTried = tried }
    }

    /// スリープ防止（D-18: トグル ON 期間のみ）。App Nap 防止トークン + IOPMAssertion ×2
    private var napToken: NSObjectProtocol?
    private var systemAssertion: IOPMAssertionID = 0
    private var displayAssertion: IOPMAssertionID = 0

    /// 直近の起動警告（電源・base）。**起動ダイアログ**で表示する（メニューには出さない — 横長化防止）
    private(set) var lastWarnings: [String] = []

    /// listen 失敗など**異常停止**を Module へ合図する（メインで呼ばれる）。
    /// Module 側はアラートで「動いていないのに稼働中」を人に伝える（レビュー#3）
    var onAbnormalStop: ((String) -> Void)?

    /// 後続処理の警告（停止時の funnel 閉じ損ないなど）。メインで呼ばれる。
    /// 次回起動警告までの「無監視の空白」をその場で埋める（レビュー#2 #5）
    var onWarning: ((String) -> Void)?

    /// `NWListener` の `.failed` をメインで受けて停止を確定させる。
    /// 保存・funnel 確認まで通常の `stop()` と同じ契約を通す（稼働中に listen が死んだ場合の
    /// 保険）。stop() は server を nil にするので、以後メニューは「起動」表示に戻る
    private func handleListenFailure(_ message: String) {
        guard server != nil else { return } // すでに停止済み
        DiagLog.log("lt listen failed: \(message)")
        stop()
        onAbnormalStop?("プレゼンサーバが停止しました\n\(message)\n\nポート競合やネットワークエラーの可能性があります。\nメニューから起動し直してください")
    }

    init(settings: AppSettings) {
        self.settings = settings
    }

    var isRunning: Bool { server != nil }

    /// 稼働中 base（funnel 開けば funnel URL に差し替わっている）。
    /// state は server.queue の所有なので**読み取りも queue 経由**（レビュー#4。
    /// セッション文字列をメインで読んでいては CoW String の競合で crash がありうる）
    var baseURL: String {
        guard let srv = server, let st = state else { return "" }
        return srv.snapshotSync { st.session.baseUrl }
    }
    var participantURL: String {
        guard let srv = server, let st = state else { return "" }
        return srv.snapshotSync { "\(st.session.baseUrl)/p/\(st.session.tokens.p)" }
    }
    /// 司会運用はこの Mac なので **localhost**（base が LAN IP の http でも。secure context 事情）
    var hostLocalURL: String {
        guard let srv = server, let st = state else { return "" }
        return srv.snapshotSync { "http://localhost:\(startedPort)/h/\(st.session.tokens.h)" }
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
        let base = PresentationServe.resolveBase(funnelURL: nil, port: port, envValue: settings.presentationBaseURLOverride,
                                                 origin: "設定タブの base URL")

        let st = PresentationState(baseUrl: base.url)
        if let path = resumePath {
            if let err = Self.restore(st, from: path, baseURL: base.url) { return err }
        }

        let srv = PresentationServer(port: port, state: st)
        // callback は **start() の前**に代入する（R8）。bind 失敗は PresentationServer.start() が
        // 初回状態を待って同期 throw するが、`.waiting` 経由で後に `.failed` が来る経路では
        // まだ誰も callback を見ていない、という隙をなくす。受取側の `server === srv` ガードで
        // 開始途中の遅延イベントは安全に捨てられる（レビュー#3 の保険はそのまま維持）
        srv.onListenFailure = { [weak self, weak srv] message in
            DispatchQueue.main.async {
                guard let self, self.server === srv else { return } // 旧サーバの遅延イベントは無視
                self.handleListenFailure(message)
            }
        }
        do {
            try srv.start()
        } catch {
            return "ポート \(port) を取れません（`--lt-serve` や他アプリが起動していませんか？）\n\(error.localizedDescription)"
        }
        server = srv
        state = st
        lastWarnings = base.warnings + notices
        // 定期 autosave は無い（ユーザー決定 2026-12-22「autosave 機能はいらない」）。
        // 保存はメニュー「保存」と停止時（stop）の 2 経路のみ。同じファイルを書く
        beginSleepAssertions()
        DiagLog.log("lt start port=\(port) base=\(base.url) resume=\(resumePath ?? "-")")
        return nil
    }

    /// 停止（メニュー・通常経路）: **保存** → サーバ停止 → アサーション解除 → funnel 閉じ確認は
    /// **opQueue に投げて待たない**。`closeFunnel()` は tailscale ポーリングで既定 20s+grace 2s、
    /// メインで待つと最悪 ~22 秒メニューが固まった（レビュー#5）。
    /// 「保存 → 外部公開を閉じる」の順序契約は保たれる（保存が先。サーバ停止済みなので
    /// funnel が数秒開いていても外から届くものはない。閉じ損ないは証跡で回収 — レビュー#2）
    func stop() { stopInner(waitForFunnel: false) }

    /// `applicationWillTerminate` 専用。プロセスが終わるので funnel 閉じを**同期**で通す代わりに、
    /// 短タイムアウト（5s+grace）で有界化して OS に kill される前に抜ける（レビュー#5）
    func stopForTermination() { stopInner(waitForFunnel: true) }

    private func stopInner(waitForFunnel: Bool) {
        guard server != nil else { return }
        // 定期保存は無いが、終了前の 1 個は書く（手動保存していなくても上書きされるだけの保険）。
        // state の文字列化は queue 上で。ディスク書き込みはメインで可（レビュー#4）
        if let srv = server, let st = state {
            Self.saveJSON(srv.snapshotSync { st.autosaveJSON() }, to: PresentationServe.defaultAutosaveFile())
        }
        let tried = funnelTried
        setFunnelState(url: nil, tried: false)
        server?.stop()
        server = nil
        state = nil
        endSleepAssertions()
        DiagLog.log("lt stop")
        guard tried else { return }
        // 開け損ないでも確認しに行く（CLI と同じ約束）。証跡は**閉じた確認が取れたときだけ**
        // 消す。閉じ損ないで消すと開いたままの funnel が次回起動警告から消える（レビュー#2）。
        // 閉じ損ないはその場でも onWarning で人に教える（次回警告までの空白を埋める）
        let close: () -> Void = { [weak self] in
            let closed = PresentationServe.closeFunnel(timeout: waitForFunnel ? 5 : 20)
            DiagLog.log("lt stop closeFunnel: " + closed.report)
            if closed.closed { Self.markFunnelAttempt(false) }
            else { DispatchQueue.main.async { self?.onWarning?(closed.report) } }
        }
        if waitForFunnel { close() } else { opQueue.async(execute: close) }
    }

    /// メニュー「いま保存」。終了前の手動保険（自動保存 ON/OFF に関係なく書ける）
    func saveNow() -> String? {
        guard let srv = server, let st = state else { return nil }
        return Self.saveJSON(srv.snapshotSync { st.autosaveJSON() }, to: PresentationServe.defaultAutosaveFile())
    }

    // MARK: - funnel 開閉（稼働中・バックグラウンド）

    /// 「funnel を開ける試み」の証跡。stop() を通らない死亡（kill -9・クラッシュ）で
    /// フラグが残る → **次回起動時に警告 + reset 提案**（plan リスク「クラッシュ時 funnel 取り残し」）。
    /// kill -9 は後から何が何でも拾えないので、この「開いた試行」フラグが唯一の公共安全側
    private static let funnelAttemptKey = "presentationFunnelAttempted"
    static var funnelAttemptLeaked: Bool { UserDefaults.standard.bool(forKey: funnelAttemptKey) }
    static func markFunnelAttempt(_ tried: Bool) { UserDefaults.standard.set(tried, forKey: funnelAttemptKey) }

    /// funnel を開ける / 閉じる。**tailscale 呼び出しは opQueue で待つ**（メインで待つと
    /// 全 UI とホットキーが固まる — 実測）。**base がその場で切り替わる**ので配る URL と QR が変わる —
    /// 司会はモーダルを開き直して QR を**見せ直す**運用。完了報告はメインスレッドで返す
    func toggleFunnel(_ done: @escaping (String) -> Void) {
        // server/state はメインで捕まえてから opQueue へ（opQueue で読むこと自体が競合だった — レビュー#4）
        guard isRunning, let srv = server, let st = state else { return }
        opQueue.async { [weak self] in
            guard let self, !self.funnelBusy else { return } // 連打防止（操作中は無視）
            self.funnelBusy = true
            defer { self.funnelBusy = false }
            var report: String
            if self.funnelURL == nil {
                Self.markFunnelAttempt(true) // 証跡を先に取る（開いている途中で死んでも拾えるように）
                let opened = PresentationServe.openFunnel(port: self.startedPort)
                if let url = opened.url {
                    self.setFunnelState(url: url, tried: true)
                    // state 変更は server.queue 経由のみ（単一所有者原則 — レビュー#4）
                    srv.queue.async { st.setBaseUrl(url) }
                    DiagLog.log("lt funnel open \(url)")
                    report = "funnel を開きました: \(url)\n\n配る URL と QR が変わりました。\n司会モーダルを開き直して QR を見せてください"
                } else {
                    // 開けていないので証跡は消す（「開いたかもしれない」が残ると無駄な警告になる）
                    Self.markFunnelAttempt(false)
                    // 失敗理由（tailscale の 1 行目）を必ず添える。理由なしの「開けませんでした」は
                    // 調査不能になる（実測: 443 衝突もハングも、すべて同じ無表情の失敗に見えた）
                    report = "funnel を開けませんでした。LAN IP 版のまま続けます\n\n\(opened.reason)"
                }
            } else {
                let closed = PresentationServe.closeFunnel()
                self.setFunnelState(url: nil, tried: false)
                // 閉じた確認が取れたときだけ証跡を消す（閉じ損ないなら次回起動警告で回収 — レビュー#2）
                if closed.closed { Self.markFunnelAttempt(false) }
                let plain = PresentationServe.resolveBase(funnelURL: nil, port: self.startedPort, envValue: self.settings.presentationBaseURLOverride,
                                                          origin: "設定タブの base URL")
                srv.queue.async { st.setBaseUrl(plain.url) }
                DiagLog.log("lt funnel close")
                report = closed.closed
                    ? "funnel を閉じました。base は \(plain.url) に戻りました\n（QR を見せ直してください）"
                    : closed.report + "\nbase は \(plain.url) に戻しました（funnel はまだ開いている可能性があります）"
            }
            DispatchQueue.main.async { done(report) }
        }
    }

    /// 死亡証跡のリセット（次回起動警告の「reset する」ボタンから）。**閉じた確認が取れたときだけ**
    /// 証跡を消す。閉じ損ないで消すと警告から取り残しが消えて無監視になる（レビュー#2）
    func clearFunnelAttempt() {
        opQueue.async {
            let closed = PresentationServe.closeFunnel()
            DiagLog.log("lt clearFunnelAttempt: " + closed.report)
            if closed.closed { Self.markFunnelAttempt(false) }
        }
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

    /// 同期で 1 個書く（CLI と同じ。非同期は終了に間に合わず嘘の成功報告になる）。
    /// `autosaveJSON()`（= state の読み）は呼び出し側で **server.queue 上**で済ませてから渡す
    /// （単一所有者原則 — レビュー#4）。ディスク書き込み自体はメインで問題ない
    @discardableResult
    private static func saveJSON(_ json: String, to file: String) -> String? {
        let url = URL(fileURLWithPath: file)
        do {
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(json.utf8).write(to: url, options: .atomic)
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
