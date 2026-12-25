@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSIndexSet
import platform.darwin.NSObject

/// 履歴リストのデモ（P1-C）。NSTableView + **NSArrayDataSourceProtocol**（view-based）で
/// 5 行のダミー履歴を出す。Swift 側 HistoryPanel の「単一列・軽量」構成を踏襲。
///
/// K/N のデータソース実装は「NSObject サブクラスが ObjC protocol を実装」の形。
/// delegate 側 `tableView:viewForTableColumn:row:` は ObjC selector から呼ばれるため、
/// **メソッド名 = protocol 由来の固定 selector**（Kotlin 名を変えても protocol 実装に
/// 紐付く限り selector は协议側に吸収される。ここは target-action と違いリネーム安全）。
internal class DemoHistoryWindow :
    NSObject(), NSTableViewDataSourceProtocol, NSTableViewDelegateProtocol, NSWindowDelegateProtocol {

    private var window: NSWindow? = null
    private val rows: List<String> = (1L..5L).map { "ダミー履歴 $it — Kotlin/Native × AppKit interop" }

    /// 表示/非表示のトグル（メニュー項目・局所ショートカット共用）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) w.orderOut(null) else {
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

    /// 検証用: 窓が今表示中か（`--gui-selftest` から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    private fun build(): NSWindow {
        val w = NSWindow(
            contentRect = CGRectMake(0.0, 0.0, 520.0, 240.0),
            styleMask = (NSWindowStyleMaskTitled.toULong() or NSWindowStyleMaskClosable.toULong()
                or NSWindowStyleMaskMiniaturizable.toULong()),
            backing = NSBackingStoreBuffered,
            defer = false,
        )
        w.title = "履歴リスト（デモ 5 件）"
        w.setReleasedWhenClosed(false)

        // スクロール + 1 列テーブル（列 identifier は "text"。Swift 側 HistoryPanel と同じ最小構成）
        val scroll = NSScrollView(frame = CGRectMake(0.0, 0.0, 520.0, 240.0))
        scroll.hasVerticalScroller = true
        scroll.autoresizingMask = (NSViewWidthSizable.toULong() or NSViewHeightSizable.toULong())

        val table = NSTableView(frame = CGRectMake(0.0, 0.0, 520.0, 240.0))
        val column = NSTableColumn(identifier = "text")
        column.width = 490.0
        table.addTableColumn(column)
        table.headerView = null
        table.rowHeight = 24.0
        table.dataSource = this // NSArrayDataSource 側（下記 override 2 つ）
        table.delegate = this   // view-based 描画（セルは NSTextField を直呼び・軽量）
        table.reloadData()
        table.selectRowIndexes(NSIndexSet.indexSetWithIndex(0uL), byExtendingSelection = false)

        scroll.documentView = table
        w.contentView = scroll
        return w
    }

    // MARK: - NSArrayDataSourceProtocol（行この数の供給元）

    /// 行数。selector: `numberOfRowsInTableView:`
    override fun numberOfRowsInTableView(tableView: NSTableView): Long = rows.size.toLong()

    // MARK: - NSTableViewDelegateProtocol（view-based 描画）

    /// セル view。selector: `tableView:viewForTableColumn:row:`。
    /// reuse（makeViewWithIdentifier）は 5 行デモでは不要なので毎回新造（軽量方針）。
    override fun tableView(
        tableView: NSTableView,
        viewForTableColumn: NSTableColumn?,
        row: Long,
    ): NSView? {
        val text = rows.getOrNull(row.toInt()) ?: return null
        // labelWithString は非編集・透明背景の静的テキスト（bezel/editable を触らなくて済む）
        return NSTextField.labelWithString(text)
    }

    /// 行数の自己検証用（SelfTest から・window server 無しで 5 を返すことだけ確認する）。
    internal fun selfTestRowCount(): Long = numberOfRowsInTableView(NSTableView())
}
