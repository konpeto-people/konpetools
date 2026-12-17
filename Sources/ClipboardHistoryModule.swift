import Foundation
import KonpeToolsCore

/// クリップボード履歴記録モジュール（M1）。`Utility` 実装としてシェル本体に登録される。
///
/// 役割は「裏でテキスト履歴を記録する」だけ。履歴を出す・ペーストするのは M2。
/// ポーリングはメインスレッドの Timer（NSPasteboard 読取は軽く、ブロックしない前提）。
/// メインスレッドからのみ触るため `@unchecked Sendable`（入口を 1 本に絞る設計）。
final class ClipboardHistoryModule: Utility, @unchecked Sendable {
    let id = "clipboard-history"
    let displayName = "クリップボード履歴"

    /// 記録の保存庫。メニューの件数表示もここから読む。
    let store: HistoryStore

    private let bridge: any PasteboardBridge
    private let interval: TimeInterval

    /// 前回ポーリング時に見た changeCount。変化判定の基準。
    private var lastChangeCount = 0
    private var timer: Timer?

    init(
        bridge: any PasteboardBridge = MacPasteboard(),
        store: HistoryStore = HistoryStore(),
        interval: TimeInterval = AppSettings.defaultPollInterval
    ) {
        self.bridge = bridge
        self.store = store
        self.interval = interval
    }

    /// 保存ずみの履歴を読み込み、ポーリングを開始する。
    ///
    /// 開始時に changeCount を現在で初期化するので、起動前にコピーしていたものは
    /// 巻き込まれない（plan のリスク欄どおりの意図した挙動）。
    func start() {
        store.load()
        lastChangeCount = bridge.changeCount
        let timer = Timer(timeInterval: interval, repeats: true) { [weak self] _ in
            self?.poll()
        }
        // メニューを開いている間も計時が止まらないよう common モードに登録。
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
    }

    /// ポーリングを止める（ terminate 時など。M3 でメニューから切替にする予定）。
    func stop() {
        timer?.invalidate()
        timer = nil
    }

    /// changeCount が変わっていればテキストを読み、記録すべきものであれば追加する。
    private func poll() {
        let current = bridge.changeCount
        guard current != lastChangeCount else { return }
        lastChangeCount = current
        // nil（シークレット・使い捨て・非テキスト）も「見た」ことで消費する。
        // 同じ changeCount を再評価せず、次回変化を待つ。
        guard let text = bridge.stringForRecord() else { return }
        store.add(text)
    }
}
