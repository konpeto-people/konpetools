@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSIndexSet
import platform.darwin.NSObject
import platform.darwin.sel_registerName
import platform.objc.class_addMethod
import platform.objc.object_getClass

/// 履歴行の供給元（protocol 注入）。クリップボード実データ（結線は shell/uimods）も
/// デモのダミー行も、部品から見たら同じ口。メインスレッドから呼ばれる前提。
interface HistoryRowSource {
    /// 現在の行数（0 なら空状態表示へ切り替わる）。
    fun rowCount(): Int

    /// index 行目の表示文字列（1 列のみ・先頭が最新）。
    fun textAt(index: Int): String
}

/// クロージャ供給の [HistoryRowSource]（結線側向けアダプタ）。
///
/// K/N は **NSObject サブクラスに純 Kotlin interface を mix できない**
/// （`Mixing Kotlin and Objective-C supertypes is not supported`）。供给側が
/// NSTimer selector 用に NSObject を継ぐ場合（shell の ClipboardModule 等）、
/// interface を直接 implement せずこれへクロージャを渡す:
/// ```kotlin
/// HistoryRowSourceFn(rows = { store.items.size }, text = { store.items[it].text })
/// ```
class HistoryRowSourceFn(
    private val rows: () -> Int,
    private val text: (Int) -> String,
) : HistoryRowSource {
    override fun rowCount(): Int = rows()
    override fun textAt(index: Int): String = text(index)
}

/// `canBecomeKey`（selector `canBecomeKey`）を ObjC runtime に生やす IMP。
/// 返り値 UByte = ObjC BOOL（true=1）。型エンコーディング `B@:` = `BOOL (id self, SEL _cmd)`。
private val CAN_BECOME_KEY_IMP =
    staticCFunction<COpaquePointer?, COpaquePointer?, UByte> { _ /* self */, _ /* _cmd */ -> 1u }

/// ベースレスでもキーウィンドウになれる panel（Swift 版 `OverlayPanel` の写し）。
/// borderless な NSPanel はこの override がないと `makeKeyAndOrderFront` でも key に
/// なれず、Esc や矢印キーが窓に届かない（Swift 側コメント 320 行と同じ理由）。
///
/// **K/N 2.4.21 実測（P2 R2・詳細 P1-REPORT §11）**: Swift の `override var canBecomeKey`
/// 相当の selector `canBecomeKey` は platform klib に生えていない（Kotlin からは override
/// 不可）。runtime の method list を実測すると AppKit の実体は NSWindow の
/// `canBecomeKeyWindow`（swizzle 済み）だった。そこで二重に構える:
/// 1. Kotlin override: `canBecomeKeyWindow() = true`（klib に実在 → 正しく导出される）
/// 2. ObjC runtime 口: `class_addMethod` で実クラスに `-canBecomeKey → YES` を直接追加
///    （target-action と同じ trampoline 系機構・P1 §5-1。2 实例目は add=false になるだけ
///    でメソッドは既に在る＝無害）
private class OverlayPanel(width: Double, height: Double) : NSPanel(
    contentRect = CGRectMake(0.0, 0.0, width, height),
    styleMask = NSWindowStyleMaskBorderless.toULong() or NSWindowStyleMaskNonactivatingPanel.toULong(),
    backing = NSBackingStoreBuffered,
    defer = false,
) {
    /**
     * **K/N 2.4.21 実測の陷阱（P2 R2）**: Swift の `override var canBecomeKey` に対応する
     * selector `canBecomeKey` がこの platform klib に**存在しない**（klib には legacy な
     * `canBecomeKeyWindow` だけが生えており、Kotlin から override しても编译は通るが
     * AppKit の実呼び出しには届かない — gui-selftest の `isKey=false` で実証）。
     * そのため target-action と同じ **ObjC runtime 口（class_addMethod）** で
     * 実クラスに `-canBecomeKey → YES` を直接生やす。class_addMethod は冪等ではないが
     * （2 实例目は add が false を返すだけ・メソッドは既に在る）無視して安全。
     */
    init {
        object_getClass(this)?.let { cls ->
            class_addMethod(
                cls,
                sel_registerName("canBecomeKey"),
                CAN_BECOME_KEY_IMP.reinterpret<kotlinx.cinterop.CFunction<() -> Unit>>(),
                "B@:", // BOOL (id, SEL)
            )
        }
    }

    /// AppKit が実際に持つキー適格メソッド（実測: NSWindow の `canBecomeKeyWindow`・
    /// swizzle 済み）。Swift の `canBecomeKey` override と同じ意図で true。
    override fun canBecomeKeyWindow(): Boolean = true
}

/// 履歴パネル部品（Swift 側 HistoryPanel の K/N 版）。
///
/// **Spotlight 風オーバーレイ**（Swift D-3 と同じ窓構成・P2 R2 で実機反馈修正）:
/// - `OverlayPanel`（borderless + nonactivatingPanel）— タイトルバーなし・アプリを
///   全面に持ってこない。閉じるのは Esc / 再ホットキー（赤ボタンを持たない）
/// - `isOpaque=false` + `backgroundColor=.clear` + `level=.floating` +
///   `canJoinAllSpaces/fullScreenAuxiliary`（フルスクリーンの Space にも出す）
/// - 下地は `NSVisualEffectView(material=.hudWindow, blendingMode=.behindWindow,
///   state=.active)` のガラス。レイヤー切り抜きで角丸 14。
///   table/scroll は背景を全部 clear にしてガラスを透過させる
/// - 履歴 0 件は案内ラベル「履歴はまだありません」（空欄だと壊れたように見えるため）
/// - 初回 open まで窓を作らない（nil のあいだ参照しない）
///
/// 結線側が守ること: 開くときは [toggle]（= makeKeyAndOrderFront・**アプリ activate 無し**）
/// だけ呼ぶこと。activate するとオーバーレイの意味（裏のアプリに打ち込んだまま出せる）が消える。
class HistoryPanel(
    private val source: HistoryRowSource,
    private val windowTitle: String = "履歴",
    /// ヘッダ左のタイトルに足す注記（例 "（上限 200）"）。borderless なのでタイトルバーは無い
    /// — 見出し行がその役目を担う。
    private val titleSuffix: String = "",
    private val emptyText: String = "履歴はまだありません",
    /// ヘッダ右の操作ヒント（部品として実際に効くキーだけ書く。検索・数字選択は別レイヤ）。
    private val hintText: String = "↑↓移動 / Esc閉じる",
) : NSObject(), NSTableViewDataSourceProtocol, NSTableViewDelegateProtocol {

    private var window: NSWindow? = null
    private var table: NSTableView? = null
    private var emptyLabel: NSTextField? = null

    /// Enter 局所監視のハンドル（構築後に張る・外さない。installEnterMonitor 参照）。
    private var enterMonitor: Any? = null

    /// 選択確定の受け口（shell 結線用）。Enter / ダブルクリックで確定すると、
    /// 選択行のテキストを渡して**その直後に panel を閉じる**（Swift `choose(row:)` と同じ順序:
    /// selectAndSend → close。⌘V 送出の小遅延は結線側の責務 — 部品は送出しない）。
    /// null のときは呼ばないが**閉じる動作は同じ**（結線前でもダブルクリックで閉じる）。
    var onSelect: ((text: String) -> Unit)? = null

    /// 選択行確定の共通経路（Enter キー監視・doubleAction・検証の direct call が同一関数）。
    /// Swift `choose(row:)` と同じ門番: 行が範囲外（未選択 -1・件数超）は no-op で閉じない。
    fun choose(row: Long) {
        val w = window ?: return // 未構築は no-op（初回 open まで窓を作らない方針と同じ）
        if (row < 0L || row >= source.rowCount().toLong()) return
        val text = source.textAt(row.toInt())
        onSelect?.invoke(text) // 結線側（shell）が貼り出し/送出/保存をする。部品は待たない
        w.orderOut(null) // Swift close() と同じ orderOut（「閉じきってから ⌘V」の土台）
    }

    /// 表示/非表示のトグル（メニュー項目・ショートカット共用）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) {
            w.orderOut(null) // 閉じは orderOut（Swift close() と同じ。performClose は borderless に無い）
        } else {
            refresh()
            w.center()
            // Swift open() と同じ: center → makeKeyAndOrderFront、**アプリは activate しない**。
            w.makeKeyAndOrderFront(null)
            w.makeFirstResponder(table) // ↑↓ の行移動が打鍵すぐ効く（Swift は検索欄。部品は table）
        }
    }

    /// 開いたまま前面化 + key 化（再ホットキーで既に開いている窓にフォーカスを寄せる結線用）。
    /// toggle と違い開閉しない・center はしない（前回位置を維持）。
    fun showFront() {
        val w = window ?: return
        refresh()
        w.makeKeyAndOrderFront(null)
        w.makeFirstResponder(table)
    }

    /// キーウィンドウなら閉じる（Esc ハンドラ用）。borderless に閉じるボタンは無いので
    /// performClose でなく orderOut（Swift close() と同じ）。
    fun closeIfKey() {
        val w = window ?: return
        if (NSApplication.sharedApplication.keyWindow == w) w.orderOut(null)
    }

    /// 窓が今表示中か（検証・結線側から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// データが変わったことの通知: テーブル再読込 + 空状態の切り替え。
    /// 窓未構築なら何もしない（次回 toggle 時に構築へ反映される）。
    fun refresh() {
        table?.reloadData()
        emptyLabel?.setHidden(source.rowCount() > 0)
    }

    /// 検証用（`--gui-selftest`・P2 R2 のオーバーレイ仕様検査）。
    /// 窓の実物から styleMask / 不透明度 / level / glass material の生値を読み出して返す。
    /// Swift 版仕様との対応: isNSPanel=true / titled=false / nonactivating=true /
    /// opaque=false / bgAlpha=0.0 / level=floating(3) / glassInContentView=true /
    /// material=hudWindow(13)。isKey は実機（ユーザー起動）で true になる想定 —
    /// 開発シェルからの `open` はアプリ起動が許可されず key window が誰も取れない
    /// （P2 R2 実測: keyWindow は通常窓でも null。activate 拒否はコンテキスト側の制約）。
    fun selfTestReport(): String {
        val w = window ?: return "history: panel 未構築"
        val mask = w.styleMask
        val nonact = (mask and NSWindowStyleMaskNonactivatingPanel.toULong()) != 0uL
        val titled = (mask and NSWindowStyleMaskTitled.toULong()) != 0uL
        val alpha = w.backgroundColor?.alphaComponent ?: -1.0
        val glass = w.contentView as? NSVisualEffectView
        val material = glass?.material
        val corner = glass?.layer?.cornerRadius ?: -1.0
        return "isNSPanel=${w is NSPanel} styleMask=$mask titled=$titled nonactivating=$nonact " +
            "opaque=${w.isOpaque()} bgAlpha=$alpha " +
            "level=${w.level}（floating=${NSFloatingWindowLevel} 一致=${w.level == NSFloatingWindowLevel}） " +
            "glassInContentView=${glass != null} material=$material" +
            "（hud=$NSVisualEffectMaterialHUDWindow 一致=${material == NSVisualEffectMaterialHUDWindow}） " +
            "cornerRadius=${corner.toInt()} isKey=${w.isKeyWindow()}"
    }

    private fun build(): NSWindow {
        // --- 窓本体: borderless + nonactivating の OverlayPanel（Swift buildPanel と同順） ---
        val panel = OverlayPanel(PANEL_W, PANEL_H)
        // isOpaque/hasShadow/isFloatingPanel は getter `isX` + setter `setX:` の組で、
        // K/N はプロパティ合成せず関数で出す（`isOpaque()` / `setOpaque(..)`）。
        panel.setOpaque(false)
        panel.backgroundColor = NSColor.clearColor
        panel.hasShadow = true
        panel.setFloatingPanel(true)
        panel.level = NSFloatingWindowLevel
        panel.hidesOnDeactivate = false
        // フルスクリーンアプリの Space にも出す（Swift 側 plan のリスク項と同じ）。
        panel.collectionBehavior =
            NSWindowCollectionBehaviorCanJoinAllSpaces or NSWindowCollectionBehaviorFullScreenAuxiliary
        panel.setReleasedWhenClosed(false)

        // --- ガラス下地（HUD マテリアル）。contentView そのものにして角を丸く切る ---
        val glass = NSVisualEffectView()
        glass.material = NSVisualEffectMaterialHUDWindow
        glass.blendingMode = NSVisualEffectBlendingMode.NSVisualEffectBlendingModeBehindWindow
        glass.state = NSVisualEffectState.NSVisualEffectStateActive
        glass.wantsLayer = true
        glass.layer?.cornerRadius = 14.0
        glass.layer?.masksToBounds = true

        // ヘッダ: 左に見出し（+件数注記）、右に操作ヒント。タイトルバーの代わりの小さな行。
        val header = NSTextField.labelWithString(
            if (titleSuffix.isEmpty()) windowTitle else "$windowTitle$titleSuffix",
        )
        header.font = NSFont.systemFontOfSize(13.0, NSFontWeightSemibold)
        val hint = NSTextField.labelWithString(hintText)
        hint.font = NSFont.systemFontOfSize(11.0)
        hint.textColor = NSColor.secondaryLabelColor

        // テーブル: 単一列・ガラスの上なので自前背景は全部消して透過させる（Swift と同じ）。
        val tbl = NSTableView()
        val column = NSTableColumn(identifier = "text")
        column.width = PANEL_W - 20.0
        tbl.addTableColumn(column)
        tbl.headerView = null
        tbl.rowHeight = 26.0
        tbl.backgroundColor = NSColor.clearColor
        tbl.usesAlternatingRowBackgroundColors = false
        tbl.gridStyleMask = 0uL
        tbl.selectionHighlightStyle = NSTableViewSelectionHighlightStyleRegular
        tbl.dataSource = this // NSArrayDataSource 側（下記 override 1 つ）
        tbl.delegate = this   // view-based 描画（セルは NSTextField を直呼び・軽量）
        // ダブルクリック確定: Swift `tableView.doubleAction = #selector(doubleClicked)` 相当。
        // 自前 selector は components の installTargetAction（runtime に class_addMethod）。
        tbl.target = this
        tbl.doubleAction = installTargetAction(this, "konpeHistoryDoubleClicked:") {
            choose(table?.clickedRow ?: -1L) // Swift choose(row: tableView.clickedRow)
        }
        tbl.reloadData()
        if (source.rowCount() > 0) {
            tbl.selectRowIndexes(NSIndexSet.indexSetWithIndex(0uL), byExtendingSelection = false)
        }

        val scroll = NSScrollView()
        scroll.hasVerticalScroller = true
        scroll.autohidesScrollers = true
        scroll.drawsBackground = false
        scroll.backgroundColor = NSColor.clearColor
        scroll.documentView = tbl

        // 空状態ラベル（0 件のときだけ見せる・ガラス中央）
        val empty = NSTextField.labelWithString(emptyText)
        empty.textColor = NSColor.secondaryLabelColor
        empty.setHidden(source.rowCount() > 0)

        // --- Auto Layout（Swift 側 constraints と同じ定数）。glass は contentView なので窓が広げる ---
        for (v in listOf<NSView>(header, hint, scroll, empty)) {
            v.translatesAutoresizingMaskIntoConstraints = false
        }
        glass.addSubview(header)
        glass.addSubview(hint)
        glass.addSubview(scroll)
        glass.addSubview(empty)
        NSLayoutConstraint.activateConstraints(
            listOf(
                header.topAnchor.constraintEqualToAnchor(glass.topAnchor, constant = 12.0),
                header.leadingAnchor.constraintEqualToAnchor(glass.leadingAnchor, constant = 16.0),
                hint.centerYAnchor.constraintEqualToAnchor(header.centerYAnchor),
                hint.trailingAnchor.constraintEqualToAnchor(glass.trailingAnchor, constant = -16.0),
                scroll.topAnchor.constraintEqualToAnchor(header.bottomAnchor, constant = 8.0),
                scroll.leadingAnchor.constraintEqualToAnchor(glass.leadingAnchor),
                scroll.trailingAnchor.constraintEqualToAnchor(glass.trailingAnchor),
                scroll.bottomAnchor.constraintEqualToAnchor(glass.bottomAnchor, constant = -6.0),
                empty.centerXAnchor.constraintEqualToAnchor(glass.centerXAnchor),
                empty.centerYAnchor.constraintEqualToAnchor(glass.centerYAnchor),
            ),
        )
        panel.contentView = glass

        table = tbl
        emptyLabel = empty
        installEnterMonitor()
        return panel
    }

    /// Enter 確定の局所イベント監視（Swift installKeyMonitor のうち Return 相当の部分。
    /// ↑↓ は table の native キーバインドに素通しする）。**この panel が key のときだけ**
    /// Enter を飲んで choose する。それ以外のキー／他窓が key のときは素通し。
    /// 監視は構築時に 1 回だけ張り、窓の閉まいでも外さない（visible/key で毎回ガードするため
    /// 放置で無害。Swift の open/close 張替と挙動等価・取り逃しバグが無い）。
    private fun installEnterMonitor() {
        if (enterMonitor != null) return // 構築は 1 回のみだが、将来の再構築に備え冪等に
        enterMonitor = NSEvent.addLocalMonitorForEventsMatchingMask(NSEventMaskKeyDown) { event ->
            val w = window
            val keyCode = event?.keyCode?.toLong() ?: -1L
            if (w != null && w.isKeyWindow() && keyCode == RETURN_KEYCODE) {
                choose(table?.selectedRow ?: -1L) // Swift: kVK_Return → choose(selectedRow)
                null // Enter を飲み込む（裏の default button 等を発火させない）
            } else {
                event // ↑↓・検索入力などはそのまま通す
            }
        }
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

/// 窓寸法は Swift 版 buildPanel と同じ 520x380（実機反馈ラウンド 2）。
/// NSObject サブクラスの companion に field は持てないので topLevel 定数（P1 の既知陷阱）。
private const val PANEL_W = 520.0
private const val PANEL_H = 380.0

/// kVK_Return（Swift の Return 確定と同じキー。テンキー Enter は対象外＝Swift 準拠）。
private const val RETURN_KEYCODE = 36L
