import AppKit
import Carbon.HIToolbox
import KonpeToolsCore

/// 履歴一覧を出す **nonactivating NSPanel**（D-3）。
///
/// アプリを activate しないのでフォーカスが元の入力欄に残る —
/// 「選べば貼付板に戻る → ユーザーが自分で ⌘V」の UX の前提（D-10）。
/// 操作: 検索欄に打鍵で絞り込み / ↑↓・^J^K で移動 / ダブルクリック / Enter /
/// クエリ空のとき数字キー 1〜9 で先頭 9 件を即選択。行ホバーで全文ツールチップ。
/// Esc・再⌘⌥V・**パネル外クリック**（resignKey）で閉じる。
/// メインスレッドからのみ触る（`@unchecked Sendable` 不要のため触らない設計のまま）。
final class HistoryPanel: NSObject, NSTableViewDataSource, NSTableViewDelegate, NSWindowDelegate, NSSearchFieldDelegate {
    /// 初回は nil。表示直前に `buildPanel()` で作る（nil のあいだに参照しないよう Optionals のまま扱う）。
    private var panel: NSPanel?
    private let tableView = NSTableView()
    /// パネルを開いた時点の履歴スナップショット（開いている間に裏で増えても一覧は据える）。
    private var allItems: [HistoryItem] = []
    /// `allItems` を検索クエリで絞り込んだ結果。表示・選択・ペーストはすべてここ基準。
    private var items: [HistoryItem] = []
    private var query: String = ""
    /// 検索欄（M16）。開くとここにフォーカスされ、打鍵がそのまま絞り込みになる。
    private let searchField = NSSearchField()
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
        allItems = store.items
        searchField.stringValue = ""   // 前回開いたときの検索は残さない
        query = ""
        applyFilter()
        panel.center()
        panel.makeKeyAndOrderFront(nil)
        // 検索欄にフォーカス — 開いてすぐ打鍵で絞り込みできる（Spotlight と同じ入口）。
        panel.makeFirstResponder(searchField)
        installKeyMonitor()
    }

    /// クエリで `allItems` を絞り込み、一覧を作り直して先頭行を選択する。
    /// 大文字小文字と日本語の境界が正しい `localizedCaseInsensitiveContains` を使う。
    private func applyFilter() {
        query = searchField.stringValue
        if query.isEmpty {
            items = allItems
        } else {
            items = allItems.filter { $0.text.localizedCaseInsensitiveContains(query) }
        }
        tableView.reloadData()
        if !items.isEmpty {
            selectRow(0)
        }
        emptyLabel.isHidden = !items.isEmpty
        emptyLabel.stringValue = allItems.isEmpty ? "履歴はまだありません" : "該当なし"
    }

    /// 単一選択で行を見せる（`applyFilter` と `moveSelection` 共用）。
    private func selectRow(_ row: Int) {
        tableView.selectRowIndexes(IndexSet(integer: row), byExtendingSelection: false)
        tableView.scrollRowToVisible(row)
    }

    /// 選択行を ±1 動かして見せる（矢印・^J/^K 共用）。先頭/末尾ではクランプして動かさない。
    private func moveSelection(_ delta: Int) {
        guard !items.isEmpty else { return }
        selectRow(min(max(tableView.selectedRow + delta, 0), items.count - 1))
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
        let hint = NSTextField(labelWithString: "数字選択・Enter / ^J^K・↑↓移動 / Esc閉じる")
        hint.font = .systemFont(ofSize: 11)
        hint.textColor = .secondaryLabelColor
        for view in [header, hint] as [NSView] {
            view.translatesAutoresizingMaskIntoConstraints = false
            glass.addSubview(view)
        }

        // 検索欄（M16）: ヘッダ直下に左右インセット 16pt でフル幅 1 本。タイピングは controlTextDidChange、
        // ✕ クリアは action（Enter はキー監視が先に握って選択に使う）でライブ絞り込み。
        searchField.placeholderString = "検索"
        searchField.font = .systemFont(ofSize: 13)
        searchField.delegate = self
        searchField.target = self
        searchField.action = #selector(searchFieldAction(_:))
        searchField.translatesAutoresizingMaskIntoConstraints = false
        glass.addSubview(searchField)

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
            searchField.topAnchor.constraint(equalTo: header.bottomAnchor, constant: 8),
            searchField.leadingAnchor.constraint(equalTo: glass.leadingAnchor, constant: 16),
            searchField.trailingAnchor.constraint(equalTo: glass.trailingAnchor, constant: -16),
            scrollView.topAnchor.constraint(equalTo: searchField.bottomAnchor, constant: 6),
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
    /// 検索欄が first responder でもローカル監視は先に通る — ここで選択系を握り、
    /// 握らなかった文字キーだけが検索欄に届いて絞り込みになる。
    private func installKeyMonitor() {
        keyMonitor = NSEvent.addLocalMonitorForEvents(matching: .keyDown) { [weak self] event in
            guard let self else { return event }
            // 日本語 IME の変換中（marked text あり）は全キーを素通しする。
            // ここで Enter を握ると「変換確定」を横取りして項目選択してしまう。
            // 変換中の Esc（変換キャンセル）・矢印（候補選択）・数字（候補文字）も同じ理屈。
            if (self.searchField.currentEditor() as? NSTextInputClient)?.hasMarkedText() == true {
                return event
            }
            let mods = event.modifierFlags
            // ^ のみ併用（⌘/⌥ 付きは他所のキーとして通す）なら Vim 系移動。
            let ctrlOnly = mods.contains(.control) && mods.isDisjoint(with: [.command, .option])
            switch event.keyCode {
            case UInt16(kVK_Escape):
                self.close()
                return nil
            case UInt16(kVK_Return):
                self.choose(row: self.tableView.selectedRow)
                return nil
            // ↑=^K / ↓=^J を 1 case に畳む。`where` は末尾 pattern にのみ掛かる
            // （Swift 6.4 で警告と挙動を実測確認）。改行はその掛かりの明示なので
            // 1 行にまとめないこと（まとめた側は警告が出る）。
            case UInt16(kVK_UpArrow),
                 UInt16(kVK_ANSI_K) where ctrlOnly:
                self.moveSelection(-1)
                return nil
            case UInt16(kVK_DownArrow),
                 UInt16(kVK_ANSI_J) where ctrlOnly:
                self.moveSelection(1)
                return nil
            default:
                break
            }
            // 数字キー 1〜9 で表示中 9 件を即選択。クエリ空のときだけ（検索優先）。
            // 選択に使えない数字（該当行なし等）は握らず検索欄へ通す。
            if mods.isDisjoint(with: [.command, .option, .control]),
               self.query.isEmpty,
               let digit = event.charactersIgnoringModifiers?.first?.wholeNumberValue,
               (1...9).contains(digit), digit <= self.items.count {
                self.choose(row: digit - 1)
                return nil
            }
            return event
        }
    }

    // MARK: - 検索

    /// 検索欄へのタイピングでライブ絞り込み（first responder が検索欄のあいだ呼ばれる）。
    func controlTextDidChange(_ notification: Notification) {
        applyFilter()
    }

    /// ✕（クリア）クリックと Enter 以外での確定時の再絞り込み。
    /// Enter はキー監視が先に選択として握るので、実質 ✕ 用。
    @objc private func searchFieldAction(_ sender: NSSearchField) {
        applyFilter()
    }

    // MARK: - NSTableViewDataSource / Delegate

    func numberOfRows(in tableView: NSTableView) -> Int { items.count }

    /// 1 行 = 「番号. 最初の行だけ」。全文は載せない（一覧は目星用）。
    /// 全文はホバーで見る: セルに `toolTip` を載せるとシステムツールチップが
    /// 多行そのまま出してくれる（自作プレビュー panel は作ってみたが、
    /// 実機比較の結果この方が素直ということで戻した — 2026-12-23）。
    /// セルは `HistoryRowView`（高さが行いっぱいに伸びても文字は垂直中央）。
    func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        let cell = (tableView.makeView(withIdentifier: HistoryRowView.id, owner: nil) as? HistoryRowView)
            ?? HistoryRowView()
        let item = items[row]
        let firstLine = item.text.split(separator: "\n").first.map(String.init) ?? ""
        cell.configure(index: row + 1, text: firstLine)
        cell.toolTip = item.text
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
