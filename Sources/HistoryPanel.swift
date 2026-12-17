import AppKit
import Carbon.HIToolbox
import KonpeToolsCore

/// 履歴一覧を出す **nonactivating NSPanel**（D-3）。
///
/// アプリを activate しないのでフォーカスが元の入力欄に残る —
/// 「選べば貼付板に戻る → ユーザーが自分で ⌘V」の UX の前提（D-10）。
/// 操作: ↑↓ / ダブルクリック / Enter / 先頭 9 件は数字キー 1〜9 で選択、Esc で閉じる。
/// メインスレッドからのみ触る（`@unchecked Sendable` 不要のため触らない設計のまま）。
final class HistoryPanel: NSObject, NSTableViewDataSource, NSTableViewDelegate, NSWindowDelegate {
    /// 初回は nil。表示直前に `buildPanel()` で作る（nil のあいだに参照しないよう Optionals のまま扱う）。
    private var panel: NSPanel?
    private let tableView = NSTableView()
    /// パネルを開いた時点の履歴スナップショット（開いている間に裏で増えても一覧は据える）。
    private var items: [HistoryItem] = []
    private weak var engine: PasteEngine?
    /// パネル表示中のローカルキー監視（数字キー選択・Esc・Enter）。閉じたら必ず外す。
    private var keyMonitor: Any?

    /// 列 1 本だけのシンプルな構成。画像・ソート・複数列を持たない（軽量）。
    private let column = NSTableColumn(identifier: NSUserInterfaceItemIdentifier("text"))

    /// 履歴 0 件のときに出す案内ラベル（空欄だと壊れたように見えるため）。
    private let emptyLabel = NSTextField(labelWithString: "履歴はまだありません")

    /// 初回に panel を組み立てる。表示のたびに中身だけ作り替える。
    func toggle(store: HistoryStore, engine: PasteEngine) {
        // panel は初回 open まで nil — isVisible は false として扱う（nil 強制参照しない）。
        if panel?.isVisible == true {
            close()
        } else {
            open(store: store, engine: engine)
        }
    }

    /// パネルを閉じる（選択後・Esc・ホットキー再押下共用）。
    func close() {
        NSEvent.removeMonitor(keyMonitor as Any)
        keyMonitor = nil
        panel?.orderOut(nil)
    }

    /// 赤ボタンで閉じられたときもキー監視を確実に外す（Esc・選択は close() 経由で外れる）。
    func windowWillClose(_ notification: Notification) {
        NSEvent.removeMonitor(keyMonitor as Any)
        keyMonitor = nil
    }

    // MARK: - 組み立て

    private func open(store: HistoryStore, engine: PasteEngine) {
        if panel == nil { buildPanel() }
        guard let panel else { return }
        self.engine = engine
        items = store.items
        tableView.reloadData()
        emptyLabel.isHidden = !items.isEmpty
        if !items.isEmpty {
            tableView.selectRowIndexes(IndexSet(integer: 0), byExtendingSelection: false)
        }
        panel.center()
        panel.makeKeyAndOrderFront(nil)
        installKeyMonitor()
    }

    /// panel / scroll / table / 空欄ラベルを組む（1 回だけ）。完成品を最後に `self.panel` へ。
    private func buildPanel() {
        // .titled + .nonactivatingPanel: タイトルバーはあるがアプリを全面に持ってこない。
        let panel = NSPanel(
            contentRect: NSRect(x: 0, y: 0, width: 560, height: 360),
            styleMask: [.titled, .closable, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.title = "KonpeTools 履歴"
        panel.isFloatingPanel = true
        panel.level = .floating
        panel.hidesOnDeactivate = false
        // フルスクリーンアプリの Space にも出す（plan のリスク項）。
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.delegate = self
        panel.isReleasedWhenClosed = false

        // テーブル: 単一 column。行の高さは固定（200 件でも軽い前提・plan 参照）。
        column.title = ""
        tableView.addTableColumn(column)
        tableView.headerView = nil
        tableView.rowHeight = 28
        tableView.dataSource = self
        tableView.delegate = self
        tableView.doubleAction = #selector(doubleClicked)
        tableView.target = self
        tableView.usesAlternatingRowBackgroundColors = true

        let scrollView = NSScrollView()
        scrollView.documentView = tableView
        scrollView.hasVerticalScroller = true
        scrollView.autohidesScrollers = true
        scrollView.translatesAutoresizingMaskIntoConstraints = false

        emptyLabel.isHidden = true
        emptyLabel.textColor = .secondaryLabelColor
        emptyLabel.translatesAutoresizingMaskIntoConstraints = false

        let content = NSView()
        content.addSubview(scrollView)
        content.addSubview(emptyLabel)
        NSLayoutConstraint.activate([
            scrollView.topAnchor.constraint(equalTo: content.topAnchor),
            scrollView.leadingAnchor.constraint(equalTo: content.leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: content.trailingAnchor),
            scrollView.bottomAnchor.constraint(equalTo: content.bottomAnchor),
            emptyLabel.centerXAnchor.constraint(equalTo: content.centerXAnchor),
            emptyLabel.centerYAnchor.constraint(equalTo: content.centerYAnchor),
        ])
        panel.contentView = content
        self.panel = panel
    }

    // MARK: - 選択

    /// 行を選ぶ = 貼付板に戻して閉じる。以降はユーザーの ⌘V に委ねる（D-10）。
    private func choose(row: Int) {
        guard items.indices.contains(row) else { return }
        engine?.returnToPasteboard(items[row].text)
        close()
    }

    @objc private func doubleClicked() {
        choose(row: tableView.clickedRow)
    }

    /// パネルがキーのあいだだけキー入力を横取りする（ローカル監視なので権限不要）。
    private func installKeyMonitor() {
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self else { return event }
            switch event.keyCode {
            case UInt16(kVK_Escape):
                self.close()
                return nil
            case UInt16(kVK_Return):
                self.choose(row: self.tableView.selectedRow)
                return nil
            default:
                break
            }
            // 数字キー 1〜9 で上 9 件を即選択（modifier 付きは通さない）。
            if event.modifierFlags.isDisjoint(with: [.command, .option, .control]),
               let digit = event.charactersIgnoringModifiers?.first?.wholeNumberValue,
               (1...9).contains(digit), digit <= self.items.count {
                self.choose(row: digit - 1)
                return nil
            }
            return event
        }
    }

    // MARK: - NSTableViewDataSource / Delegate

    func numberOfRows(in tableView: NSTableView) -> Int { items.count }

    /// 1 行 = 「番号. 最初の行だけ」。全文は載せない（一覧は目星用、全文は貼付板で）。
    func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        let id = NSUserInterfaceItemIdentifier("HistoryCell")
        let field: NSTextField
        if let reused = tableView.makeView(withIdentifier: id, owner: nil) as? NSTextField {
            field = reused
        } else {
            field = NSTextField(labelWithString: "")
            field.identifier = id
            field.lineBreakMode = .byTruncatingTail
            field.cell?.truncatesLastVisibleLine = true
        }
        let firstLine = items[row].text.split(separator: "\n").first.map(String.init) ?? ""
        field.stringValue = "\(row + 1). \(firstLine)"
        return field
    }
}
