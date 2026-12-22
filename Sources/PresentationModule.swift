import AppKit
import KonpeToolsCore

/// プレゼンツールのメニューバーモジュール（P-E / D-18）。
///
/// メニューバーは**配管の操作盤**: 起動/停止・参加者 URL コピー・司会を開く・funnel 開閉・
/// 続きを再開・いま保存。**URL/QR の完全体は司会画面モーダルが唯一の面**なので、
/// ここに QR は出さない（D-18。メニューに重複実装すると「押したのに効いていない画面」病が戻る）。
/// 稼働状態で項目を組み替えるため、メニューを開く直前（`menuNeedsUpdate`）に `refresh()` をもらう。
final class PresentationModule: NSObject, Utility, @unchecked Sendable {
    let id = "presentation"
    let displayName = "プレゼンツール"

    private let settings: AppSettings
    private let runtime: PresentationRuntime

    /// サブメニュー本体（組み替えは contents を作り直す。項目数が稼働状態で変わる）
    let submenu = NSMenu()

    override init() {
        settings = AppSettings()
        runtime = PresentationRuntime(settings: settings)
        super.init()
    }

    // MARK: - メニュー組み立て（開く直前に実態を見て作り直す）

    /// メニューを開く直前の再構築。稼働有無で項目が変わる（静的な項目は作らない）
    func refresh() {
        submenu.removeAllItems()
        if runtime.isRunning {
            // 実態表示（無効行）。base が funnel ならそれ、閉じていれば LAN IP 版
            let status = submenu.addItem(withTitle: "稼働中 :\(runtime.startedPort)  base \(runtime.baseURL)",
                                         action: nil, keyEquivalent: "")
            status.isEnabled = false
            submenu.addItem(withTitle: "参加者 URL をコピー", action: #selector(copyParticipantURL), keyEquivalent: "").target = self
            submenu.addItem(withTitle: "司会画面を開く（localhost）", action: #selector(openHost), keyEquivalent: "").target = self
            submenu.addItem(withTitle: runtime.funnelURL == nil ? "funnel を開ける（外部に公開）" : "funnel を閉じる",
                            action: #selector(toggleFunnel), keyEquivalent: "").target = self
            submenu.addItem(withTitle: "いま保存する", action: #selector(saveNow), keyEquivalent: "").target = self
            submenu.addItem(.separator())
            submenu.addItem(withTitle: "プレゼンツールを停止", action: #selector(stopToggled), keyEquivalent: "").target = self
        } else {
            submenu.addItem(withTitle: "プレゼンツールを起動", action: #selector(startToggled), keyEquivalent: "").target = self
            // 続きを再開は autosave が実在するときだけ（無いのに出してエラーにするより素直）
            if runtime.resumeAvailable {
                submenu.addItem(withTitle: "前回の autosave から再開", action: #selector(resumeToggled), keyEquivalent: "").target = self
            }
        }
        // 警告があれば再表示（電源・base）。押しても動かない無効行だが、次の操作判断に効く
        for warning in runtime.lastWarnings where runtime.isRunning {
            let item = submenu.addItem(withTitle: warning.replacingOccurrences(of: "\n", with: " "), action: nil, keyEquivalent: "")
            item.isEnabled = false
        }
    }

    // MARK: - アクション

    @objc private func startToggled() { begin(resume: false) }
    @objc private func resumeToggled() { begin(resume: true) }

    private func begin(resume: Bool) {
        let resumePath = resume ? PresentationServe.defaultAutosaveFile() : nil
        if let error = runtime.start(resumePath: resumePath) {
            alert(error)
            return
        }
        // 司会運用はこの Mac。自動 open は**司会 URL を localhost で**（base が LAN IP の http でも。
        // コピーと画面共有は secure context 限定）。設定で切れる（D-18 の「設定タブに全部」）
        if settings.presentationAutoOpenHost, runtime.isRunning {
            openLocalHost()
        }
        refresh()
    }

    @objc private func stopToggled() {
        runtime.stop()
        refresh()
    }

    /// 参加者 URL のみクリップボードへ。司会トークンは**どこにも copy しない**（事故防止。
    /// P20 の「URL が画面に出る」系列と同じ思想で、メニューは司会 URL を表示すらしない）
    @objc private func copyParticipantURL() {
        guard runtime.isRunning else { return }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(runtime.participantURL, forType: .string)
    }

    @objc private func openHost() {
        guard runtime.isRunning else { return }
        openLocalHost()
    }

    private func openLocalHost() {
        guard let url = URL(string: runtime.hostLocalURL) else { return }
        if !NSWorkspace.shared.open(url) {
            alert("ブラウザを開けませんでした。\(runtime.hostLocalURL) を手で開いてください")
        }
    }

    @objc private func toggleFunnel() {
        if let report = runtime.toggleFunnel() { alert(report) }
        refresh()
    }

    /// 終了前の手動保険。「保存した: <path>」をそのまま出す（保存先を知らない運用をなくす）
    @objc private func saveNow() {
        guard let file = runtime.saveNow() else { return }
        alert("保存しました\n\(file)")
    }

    private func alert(_ text: String) {
        let a = NSAlert()
        a.messageText = "プレゼンツール"
        a.informativeText = text
        a.runModal()
    }
}
