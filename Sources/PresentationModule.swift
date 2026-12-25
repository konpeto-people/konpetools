import AppKit
import KonpeToolsCore

/// プレゼンツールのメニューバーモジュール（P-E / D-18）。
///
/// メニューバーは**配管の操作盤**: 起動/停止・参加者 URL コピー・司会を開く・funnel 開閉・
/// 続きを再開・保存。**URL/QR の完全体は司会画面モーダルが唯一の面**なので、
/// ここに QR は出さない（D-18）。
///
/// **メニューは短文項目だけ**（ユーザー実機指摘 2026-12-22: 「稼働中 :8787 base…」や
/// 警告文を出すとメニューがめちゃくちゃ横長になる）。状態・URL・警告の類は
/// **起動時のダイアログ**でまとめて教える。
final class PresentationModule: NSObject, Utility, @unchecked Sendable {
    let id = "presentation"
    let displayName = "プレゼンツール"

    private let settings: AppSettings
    private let runtime: PresentationRuntime

    /// サブメニュー本体（稼働状態で項目を組み替える。`menuNeedsUpdate` で `refresh()`）
    let submenu = NSMenu()

    override init() {
        settings = AppSettings()
        runtime = PresentationRuntime(settings: settings)
        super.init()
        // サーバの異常停止（bind 失敗・listen 死 — レビュー#3）。沈黙して「動いていないのに
        // 稼働中」表示のままなのが最悪なので、アラートで人に伝える
        runtime.onAbnormalStop = { [weak self] message in self?.alert(message) }
        // 停止時の funnel 閉じ損ないなど（バックグラウンド経路の警告 — レビュー#2 #5）
        runtime.onWarning = { [weak self] message in self?.alert(message) }
    }

    // MARK: - メニュー（開く直前に実態見て再構築。情報表示行は作らない — 横長化防止）

    func refresh() {
        submenu.removeAllItems()
        if runtime.isRunning {
            submenu.addItem(mk("参加者 URL をコピー", #selector(copyParticipantURL)))
            submenu.addItem(mk("司会画面を開く", #selector(openHost)))
            submenu.addItem(mk(runtime.funnelURL == nil ? "funnel を開ける" : "funnel を閉じる", #selector(toggleFunnel)))
            submenu.addItem(mk("保存", #selector(saveNow)))
            submenu.addItem(.separator())
            submenu.addItem(mk("プレゼンツールを停止", #selector(stopToggled)))
        } else {
            submenu.addItem(mk("プレゼンツールを起動", #selector(startToggled)))
            // 続きの再開は保存ファイルが実在するときだけ（無いのに出してエラーにするより素直）
            if runtime.resumeAvailable {
                submenu.addItem(mk("前回の保存から再開", #selector(resumeToggled)))
            }
        }
    }

    /// 項目を**作るだけ**（追加しない）。`submenu.addItem(withTitle:...)` は追加済みで返すので、
    /// それを外側の `addItem(item)` で再追加すると項目が壊れる（実測: 「参加者 URL をコピー」
    /// しか出なくなった — 二重追加）。追加は呼び出し側の `submenu.addItem(mk(...))` 1 回だけ
    private func mk(_ title: String, _ action: Selector) -> NSMenuItem {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: "")
        item.target = self
        return item
    }

    // MARK: - 終了フック（アプリ終了を presentation の停止に接続）

    /// `applicationWillTerminate` から呼ぶ。**Cmd-Q / 「終了」メニューで funnel を開いたまま
    /// 終了する事故**を実機で踏んだ（保存もされない）。保存 → funnel 閉じる を同期で通す
    func shutdown() {
        // 終了フックは同期版。funnel 閉じを短いタイムアウトで待ち切る（レビュー#5）
        runtime.stopForTermination()
    }

    /// 起動直後の死人チェック: 「funnel を開けた試み」の証跡が残ったまま前回が死んでいるなら
    /// 警告して reset を提案する（kill -9 / クラッシュでは後から拾えない唯一の公共安全側）
    func checkFunnelLeak() {
        guard PresentationRuntime.funnelAttemptLeaked else { return }
        DispatchQueue.main.async {
            let a = NSAlert()
            a.messageText = "funnel が開いたまま終了した可能性があります"
            a.informativeText = "前回 KonpeTools が funnel を開いたあと正常に閉じずに終わっています。\n"
                + "外部に公開されたままのことがあります。下の「reset する」で今閉じられます\n"
                + "（`tailscale funnel --reset` を手で実行しても同じです）。"
            a.addButton(withTitle: "reset する")
            a.addButton(withTitle: "あとで")
            if a.runModal() == .alertFirstButtonReturn {
                self.runtime.clearFunnelAttempt() // 閉じ確認が取れたら証跡を消す（バックグラウンド）
            }
        }
    }

    // MARK: - 開始 / 停止

    @objc private func startToggled() { begin(resume: false) }
    @objc private func resumeToggled() { begin(resume: true) }

    private func begin(resume: Bool) {
        let resumePath = resume ? PresentationServe.defaultAutosaveFile() : nil
        if let error = runtime.start(resumePath: resumePath) {
            alert(error)
            return
        }
        // 司会運用はこの Mac。自動 open は**司会 URL を localhost で**（base が LAN IP の http でも、
        // コピーと画面共有は secure context 限定）。設定で切れる。先に開いてからダイアログ
        if settings.presentationAutoOpenHost {
            openLocalHost()
        }
        startDialog()
        refresh()
    }

    @objc private func stopToggled() {
        runtime.stop()
        refresh()
    }

    /// 起動のしおり。メニューに出せなかった状態の類をここでまとめて教える（実機指摘 2026-12-22）。
    /// **司会 URL は出さない** — 画面に他人がいる場所以外でもトークンを晒さない運用（P20 系列）。
    /// 司会はこのダイアログの前にブラウザで開けている（自動 open）
    private func startDialog() {
        var lines = [
            "base    \(runtime.baseURL)",
            "参加者  \(runtime.participantURL)",
            "上映    \(runtime.baseURL)/d/…（モーダルに全文）",
            "保存先  ~/\(PresentationDefaults.autosaveRelativePath)",
        ]
        if !runtime.lastWarnings.isEmpty { lines += [""] + runtime.lastWarnings }
        let a = NSAlert()
        a.messageText = "プレゼンツール 起動（port \(runtime.startedPort)）"
        a.informativeText = lines.joined(separator: "\n")
        a.addButton(withTitle: "参加者 URL をコピー")
        a.addButton(withTitle: "OK")
        if a.runModal() == .alertFirstButtonReturn { copyParticipantURL() }
    }

    // MARK: - 操作

    /// 参加者 URL のみクリップボードへ。司会トークンは**どこにも copy も表示もしない**（事故防止）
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

    /// funnel 開閉は**非同期**（tailscale は数秒〜ハングすることがある。メインで待つと
    /// メニューもホットキーも固まる — 実測）。結果はダイアログで返す
    @objc private func toggleFunnel() {
        runtime.toggleFunnel { report in
            self.alert(report)
            self.refresh()
        }
    }

    /// 保存（終了前・区切りの手動保険）。「保存した場所」をそのまま出す（保存先を知らない運用をなくす）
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
