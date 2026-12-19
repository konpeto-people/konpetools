import AppKit
import Carbon.HIToolbox
import KonpeToolsCore

/// 履歴一覧を出す **nonactivating NSPanel**（D-3）。
///
/// アプリを activate しないのでフォーカスが元の入力欄に残る —
/// 「選べば貼付板に戻る → ユーザーが自分で ⌘V」の UX の前提（D-10）。
/// 操作: ↑↓ / ダブルクリック / Enter / 先頭 9 件は数字キー 1〜9 で選択。
/// Esc・再⌘⌥V・**パネル外クリック**（resignKey）で閉じる。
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
    /// 「他所をクリック → パネルがキーを失う（didResignKey）」で閉じるための観察者。
    /// Spotlight 系の定石。グローバルイベント監視と違い権限は不要。
    private var resignKeyObserver: NSObjectProtocol?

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
        removeKeyMonitor()
        panel?.orderOut(nil)
    }

    /// 赤ボタンで閉じられたときもキー監視を確実に外す（Esc・選択は close() 経由で外れる）。
    func windowWillClose(_ notification: Notification) {
        removeKeyMonitor()
    }

    /// ローカルキー監視を外す（close と windowWillClose 共用。冪等）。
    /// ※ windowWillClose から close() を呼ばない — orderOut まで走ると
    /// 閉じ処理の再入になるため、外しだけ切り出している。
    private func removeKeyMonitor() {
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
        // ベースレス + nonactivating: Spotlight のようなオーバーレイ感。
        // 赤閉じボタンは持たない — 閉じるのは Esc / ⌘⌥V（選択で閉じる含む）。
        let panel = OverlayPanel(
            contentRect: NSRect(x: 0, y: 0, width: 520, height: 380),
            styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered,
            defer: false
        )
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.hasShadow = true
        panel.isFloatingPanel = true
        panel.level = .floating
        panel.hidesOnDeactivate = false
        // フルスクリーンアプリの Space にも出す（plan のリスク項）。
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        panel.delegate = self
        panel.isReleasedWhenClosed = false

        // 半透明ガラスの下地（HUD 系マテリアル）。レイヤー切り抜きで角を丸める。
        let glass = NSVisualEffectView()
        glass.material = .hudWindow
        glass.blendingMode = .behindWindow
        glass.state = .active
        glass.wantsLayer = true
        glass.layer?.cornerRadius = 14
        glass.layer?.masksToBounds = true

        // ヘッダ: 左にタイトル、右に操作ヒント。リストのじゃまをしない小さな行。
        let header = NSTextField(labelWithString: "履歴")
        header.font = .systemFont(ofSize: 13, weight: .semibold)
        let hint = NSTextField(labelWithString: "数字で選択・Enter・Esc / 外クリックで閉じる")
        hint.font = .systemFont(ofSize: 11)
        hint.textColor = .secondaryLabelColor
        for view in [header, hint] as [NSView] {
            view.translatesAutoresizingMaskIntoConstraints = false
            glass.addSubview(view)
        }

        // テーブル: 単一 column。行の高さは固定 26（上下マージンは row view 側で対称にする）。
        // ガラスの上に敷くので自前の背景・交互行色は全部消して透過させる。
        column.title = ""
        tableView.addTableColumn(column)
        tableView.headerView = nil
        tableView.rowHeight = 26
        tableView.dataSource = self
        tableView.delegate = self
        tableView.doubleAction = #selector(doubleClicked)
        tableView.target = self
        tableView.backgroundColor = .clear
        tableView.usesAlternatingRowBackgroundColors = false
        tableView.gridStyleMask = []
        tableView.selectionHighlightStyle = .regular

        let scrollView = NSScrollView()
        scrollView.documentView = tableView
        scrollView.hasVerticalScroller = true
        scrollView.autohidesScrollers = true
        scrollView.drawsBackground = false
        scrollView.backgroundColor = .clear
        scrollView.translatesAutoresizingMaskIntoConstraints = false

        emptyLabel.isHidden = true
        emptyLabel.textColor = .secondaryLabelColor
        emptyLabel.translatesAutoresizingMaskIntoConstraints = false

        glass.addSubview(scrollView)
        glass.addSubview(emptyLabel)
        NSLayoutConstraint.activate([
            header.topAnchor.constraint(equalTo: glass.topAnchor, constant: 12),
            header.leadingAnchor.constraint(equalTo: glass.leadingAnchor, constant: 16),
            hint.centerYAnchor.constraint(equalTo: header.centerYAnchor),
            hint.trailingAnchor.constraint(equalTo: glass.trailingAnchor, constant: -16),
            scrollView.topAnchor.constraint(equalTo: header.bottomAnchor, constant: 8),
            scrollView.leadingAnchor.constraint(equalTo: glass.leadingAnchor),
            scrollView.trailingAnchor.constraint(equalTo: glass.trailingAnchor),
            scrollView.bottomAnchor.constraint(equalTo: glass.bottomAnchor, constant: -6),
            emptyLabel.centerXAnchor.constraint(equalTo: glass.centerXAnchor),
            emptyLabel.centerYAnchor.constraint(equalTo: glass.centerYAnchor),
        ])
        panel.contentView = glass
        self.panel = panel

        // 他アプリ・他のウィンドウをクリックするとパネルは key を失う。
        // その瞬間を捉えて閉じる（Esc だけでなく「パネル外クリックで消える」の実装）。
        // close() は冪等なので、閉じる処理中の resignKey 再入でも安全。
        resignKeyObserver = NotificationCenter.default.addObserver(
            forName: NSWindow.didResignKeyNotification, object: panel, queue: .main
        ) { [weak self] _ in
            self?.close()
        }
    }

    // MARK: - 選択

    /// 行を選ぶ = 貼付板に戻して（権限があれば ⌘V 送出）閉じる。
    /// 権限が無ければ戻すだけ — ユーザーの ⌘V に委ねる（fallback）。
    private func choose(row: Int) {
        guard items.indices.contains(row) else { return }
        engine?.selectAndSend(items[row].text)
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
    /// セルは `HistoryRowView`（高さが行いっぱいに伸びても文字は垂直中央）。
    func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        let cell = (tableView.makeView(withIdentifier: HistoryRowView.id, owner: nil) as? HistoryRowView)
            ?? HistoryRowView()
        let firstLine = items[row].text.split(separator: "\n").first.map(String.init) ?? ""
        cell.configure(index: row + 1, text: firstLine)
        return cell
    }
}

// MARK: - 補助クラス

/// ベースレスでもキーウィンドウになれる panel。
/// ベースレス NSPanel はこの override がないと makeKey でキーを取れず、
/// 数字キー選択が効かない（Esc も同じ経路）。
private final class OverlayPanel: NSPanel {
    override var canBecomeKey: Bool { true }
}

/// 履歴 1 行のセル。`NSTextField` 単体を行に直接入れると行いっぱいに伸びて
/// 文字が上ずり、上下マージンが偏って見えた（2026-12-17 ユーザー指摘）。
/// コンテナ側で ** centerY 固定・左右インセット統一** にし、どの行でも同じ間隔にする。
private final class HistoryRowView: NSTableCellView {
    static let id = NSUserInterfaceItemIdentifier("HistoryRowView")

    private let label = NSTextField(labelWithString: "")

    init() {
        super.init(frame: .zero)
        identifier = Self.id
        label.font = .systemFont(ofSize: 13)
        label.lineBreakMode = .byTruncatingTail
        label.cell?.truncatesLastVisibleLine = true
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)
        NSLayoutConstraint.activate([
            label.leadingAnchor.constraint(equalTo: leadingAnchor, constant: 16),
            label.trailingAnchor.constraint(equalTo: trailingAnchor, constant: -16),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not used")
    }

    /// 選択行では文字を強調（ガラス背景でも選んだ行が読みやすいように）。
    override var backgroundStyle: NSView.BackgroundStyle {
        didSet {
            label.textColor = backgroundStyle == .emphasized ? .alternateSelectedControlTextColor : .labelColor
        }
    }

    func configure(index: Int, text: String) {
        label.stringValue = "\(index). \(text)"
    }
}
