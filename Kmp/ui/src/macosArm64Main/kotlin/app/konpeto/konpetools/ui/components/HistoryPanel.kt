@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import kotlinx.cinterop.useContents
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSIndexSet
import platform.darwin.NSObject

/// 履歴行の供給元（protocol 注入）。クリップボード実データ（結線は次ラウンド）も
/// デモのダミー行も、部品から見たら同じ口。メインスレッドから呼ばれる前提。
interface HistoryRowSource {
    /// 現在の行数（0 なら空状態表示へ切り替わる）。
    fun rowCount(): Int

    /// index 行目の表示文字列（1 列のみ・先頭が最新）。
    fun textAt(index: Int): String
}

/// 履歴パネル部品（Swift 側 HistoryPanel の K/N 版・P2 で components 化）。
///
/// NSTableView + **データソース protocol 注入**（view-based・単一列・軽量）。
/// Swift 版 HistoryPanel からの仕様踏襲:
/// - 列 1 本だけのシンプル構成（画像・ソート・複数列を持たない）
/// - **履歴 0 件は案内ラベル「履歴はまだありません」**（空欄だと壊れたように見えるため）
/// - 初回 open まで窓を作らない（nil のあいだ参照しない）
///
/// 実データ結線時は [refresh] を呼ぶと行数を再評価して空状態とテーブルを切り替える。
class HistoryPanel(
    private val source: HistoryRowSource,
    private val windowTitle: String = "履歴",
    /// 件数上限などの注記を窓タイトルに足したい場合の末尾文言（例 "（上限 200）"）。
    private val titleSuffix: String = "",
    private val emptyText: String = "履歴はまだありません",
) : NSObject(), NSTableViewDataSourceProtocol, NSTableViewDelegateProtocol {

    private var window: NSWindow? = null
    private var table: NSTableView? = null
    private var emptyLabel: NSTextField? = null

    /// 表示/非表示のトグル（メニュー項目・ショートカット共用）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) w.orderOut(null) else {
            refresh()
            w.center()
            NSApplication.sharedApplication.activateIgnoringOtherApps(true)
            w.makeKeyAndOrderFront(null)
        }
    }

    /// キーウィンドウなら閉じる（Esc ハンドラ用）。
    fun closeIfKey() {
        val w = window ?: return
        if (NSApplication.sharedApplication.keyWindow == w) w.performClose(null)
    }

    /// 窓が今表示中か（検証・結線側から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// データが変わったことの通知: テーブル再読込 + 空状態の切り替え。
    /// 窓未構築なら何もしない（次回 toggle 時に構築へ反映される）。
    fun refresh() {
        table?.reloadData()
        emptyLabel?.setHidden(source.rowCount() > 0)
    }

    private fun build(): NSWindow {
        val w = NSWindow(
            contentRect = CGRectMake(0.0, 0.0, 520.0, 240.0),
            styleMask = (NSWindowStyleMaskTitled.toULong() or NSWindowStyleMaskClosable.toULong()
                or NSWindowStyleMaskMiniaturizable.toULong()),
            backing = NSBackingStoreBuffered,
            defer = false,
        )
        w.title = if (titleSuffix.isEmpty()) windowTitle else "$windowTitle$titleSuffix"
        w.setReleasedWhenClosed(false)

        // コンテナ（scroll + 空状態ラベルを重ねる。Swift 側の「空欄だと壊れて見える」対策）
        val container = NSView(frame = CGRectMake(0.0, 0.0, 520.0, 240.0))

        // スクロール + 1 列テーブル（列 identifier は "text"。Swift 側 HistoryPanel と同じ最小構成）
        val scroll = NSScrollView(frame = CGRectMake(0.0, 0.0, 520.0, 240.0))
        scroll.hasVerticalScroller = true
        scroll.autoresizingMask = (NSViewWidthSizable.toULong() or NSViewHeightSizable.toULong())

        val tbl = NSTableView(frame = CGRectMake(0.0, 0.0, 520.0, 240.0))
        val column = NSTableColumn(identifier = "text")
        column.width = 490.0
        tbl.addTableColumn(column)
        tbl.headerView = null
        tbl.rowHeight = 24.0
        tbl.dataSource = this // NSArrayDataSource 側（下記 override 1 つ）
        tbl.delegate = this   // view-based 描画（セルは NSTextField を直呼び・軽量）
        tbl.reloadData()
        if (source.rowCount() > 0) {
            tbl.selectRowIndexes(NSIndexSet.indexSetWithIndex(0uL), byExtendingSelection = false)
        }

        // 空状態ラベル（0 件のときだけ見せる・中央よりやや上）
        val empty = NSTextField.labelWithString(emptyText)
        empty.textColor = NSColor.secondaryLabelColor
        empty.sizeToFit()
        val ew = empty.frame.useContents { size.width }
        val eh = empty.frame.useContents { size.height }
        empty.setFrameOrigin(
            platform.CoreGraphics.CGPointMake(
                (520.0 - ew) / 2.0,
                (240.0 - eh) / 2.0 + 20.0,
            ),
        )
        empty.autoresizingMask = (NSViewMinXMargin.toULong() or NSViewMaxXMargin.toULong()
            or NSViewMinYMargin.toULong() or NSViewMaxYMargin.toULong())
        empty.setHidden(source.rowCount() > 0)

        scroll.documentView = tbl
        container.addSubview(scroll)
        container.addSubview(empty)
        w.contentView = container

        table = tbl
        emptyLabel = empty
        return w
    }

    // MARK: - NSArrayDataSourceProtocol（行この数の供給元）

    /// 行数。selector: `numberOfRowsInTableView:`
    override fun numberOfRowsInTableView(tableView: NSTableView): Long =
        source.rowCount().toLong()

    // MARK: - NSTableViewDelegateProtocol（view-based 描画）

    /// セル view。selector: `tableView:viewForTableColumn:row:`。
    /// reuse（makeViewWithIdentifier）は軽量路線で当面不要（毎回新造）。
    override fun tableView(
        tableView: NSTableView,
        viewForTableColumn: NSTableColumn?,
        row: Long,
    ): NSView? {
        val index = row.toInt()
        if (index < 0 || index >= source.rowCount()) return null
        // labelWithString は非編集・透明背景の静的テキスト（bezel/editable を触らなくて済む）
        return NSTextField.labelWithString(source.textAt(index))
    }

    /// 行数の自己検証用（window server 無しでデータソース口が正しく応答することを確認する）。
    fun selfTestRowCount(): Long = numberOfRowsInTableView(NSTableView())
}
