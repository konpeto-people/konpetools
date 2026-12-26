@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSIndexSet
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNotification
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSStringFromSelector
import platform.darwin.NSObject
import platform.darwin.sel_registerName
import platform.objc.class_addMethod
import platform.objc.class_copyMethodList
import platform.objc.method_getName
import platform.objc.object_getClass
import platform.posix.free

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
/// NSTimer selector 用に NSObject を継ぐ場合、このアダプタで口だけ別オブジェクトにする。
class HistoryRowSourceFn(
    private val rows: () -> Int,
    private val text: (index: Int) -> String,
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
/// - **検索欄（M16）**: ヘッダ直下にフル幅 1 本。開くと検索欄にフォーカスされ
///   （`makeFirstResponder`）、そのまま打鍵でライブ絞り込み。前回検索は開き直きに消す。
///   **表示・選択・貼り出しはすべて表示配列（絞り込み後）基準**（Swift と同じ）
/// - 履歴 0 件「履歴はまだありません」/ 検索で 0 件「該当なし」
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
    /// 検索で 0 件のときのラベル（Swift `applyFilter` と同じ出し分け: 全体 0 件=emptyText、
    /// 検索 0 件=noMatchText）。
    private val noMatchText: String = "該当なし",
    /// ヘッダ右の操作ヒント（Swift 版と同一文言。部品側で実際に効くキーのみ）。
    private val hintText: String = "数字選択・Enter / ^J^K・↑↓移動 / Esc閉じる",
) : NSObject(), NSTableViewDataSourceProtocol, NSTableViewDelegateProtocol,
    NSSearchFieldDelegateProtocol {

    private var window: NSWindow? = null
    private var table: NSTableView? = null
    private var emptyLabel: NSTextField? = null
    private var searchField: NSSearchField? = null

    /// 検索クエリ（Swift `query` と同じ立ち位置。空なら全件表示）。
    private var query: String = ""

    /// 開いた時点の行番号スナップショット（Swift `allItems`: 開いている間に裏で増えても
    /// 一覧は据える。値は `source` の元行番号）。
    private var allRows: List<Int>? = null

    /// 表示行番号 → `source` の元行番号の写像（Swift の `items`（表示配列）相当）。
    /// **表示・選択・貼り出しはすべてこの表示配列基準**（Swift と同じ）。
    private var displayed: List<Int> = emptyList()

    /// ローカルキー監視のハンドル（構築時に 1 回張る・外さない。installKeyMonitor 参照）。
    private var keyMonitor: Any? = null

    /// 「他所をクリック → パネルがキーを失う（didResignKey）」で閉じるための観察者
    /// （Swift `resignKeyObserver` 1:1・R6）。Spotlight 系の定石。グローバルイベント
    /// 監視と違い権限は不要。
    /// **K/N GC 教訓**: block 版観察者は戻り値の token を **strong で保持しないと
    /// Kotlin 側ラムダが GC で消えて黙って死ぬ**（教訓済みの定番陷阱）。フィールド保持。
    private var resignKeyObserver: Any? = null

    /// 選択確定の受け口（shell 結線用）。Enter / ダブルクリックで確定すると、
    /// 選択行のテキストを渡して**その直後に panel を閉じる**（Swift `choose(row:)` と同じ順序:
    /// selectAndSend → close。⌘V 送出の小遅延は結線側の責務 — 部品は送出しない）。
    /// null のときは呼ばないが**閉じる動作は同じ**（結線前でもダブルクリックで閉じる）。
    var onSelect: ((text: String) -> Unit)? = null

    /// 選択行確定の共通経路（Enter キー監視・doubleAction・検証の direct call が同一関数）。
    /// Swift `choose(row:)` と同じ門番: **row は表示配列基準**で、範囲外（未選択 -1・
    /// 絞り込み後件数超）は no-op で閉じない。
    fun choose(row: Long) {
        val w = window ?: return // 未構築は no-op（初回 open まで窓を作らない方針と同じ）
        if (row < 0L || row >= displayed.size.toLong()) return
        val text = source.textAt(displayed[row.toInt()]) // 表示行 → 元行 → 実テキスト
        onSelect?.invoke(text) // 結線側（shell）が貼り出し/送出/保存をする。部品は待たない
        w.orderOut(null) // Swift close() と同じ orderOut（「閉じきってから ⌘V」の土台）
    }

    /// 表示/非表示のトグル（メニュー項目・ショートカット共用）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) {
            w.orderOut(null) // 閉じは orderOut（Swift close() と同じ。performClose は borderless に無い）
        } else {
            openPanel(w, center = true)
        }
    }

    /// 開いたまま前面化 + key 化（再ホットキーで既に開いている窓にフォーカスを寄せる結線用）。
    /// toggle と違い開閉しない・center はしない（前回位置を維持）。検索の作り直しは同じ。
    fun showFront() {
        val w = window ?: return
        openPanel(w, center = false)
    }

    /// キーウィンドウなら閉じる（Esc ハンドラ用）。borderless に閉じるボタンは無いので
    /// performClose でなく orderOut（Swift close() と同じ）。
    fun closeIfKey() {
        val w = window ?: return
        if (NSApplication.sharedApplication.keyWindow == w) w.orderOut(null)
    }

    /// 窓が今表示中か（検証・結線側から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// データが変わったことの通知（shell のクリップボード更新時に呼ぶ）。
    /// **開いている間はスナップショットを据える**（Swift 意味論: open 時の一覧は動かさない。
    /// 選択→store 追加→この refresh が閉じる前に走っても一覧は変わらない）。
    /// 閉じているときだけスナップショットと表示を作り直す。
    fun refresh() {
        if (isVisible()) return
        snapshotRows()
        applyFilter()
    }

    // MARK: - 検索（Swift M16 と同じ口）

    /// 検索クエリの設定＋再絞り込み（`controlTextDidChange` が通るのと同じ経路）。
    /// 窓未構築（searchField 無し）でも query だけ保持して絞り込みロジックを検証できる
    /// （headless `--selftest` の検索検査がここを通る）。
    fun setQuery(text: String) {
        val sf = searchField
        if (sf != null) sf.stringValue = text else query = text
        applyFilter()
    }

    /// 現在の表示行数（絞り込み後。検証・結線側から）。
    fun displayedRowCount(): Int = displayed.size

    /// 検証用: 検索欄フォーカスと絞り込み状態の実値（`--gui-selftest`）。
    /// focusedOnSearch — 開いた直後の firstResponder が検索欄か（Swift open と同じか）。
    /// **AppKit の制御系フォーカスは窓の firstResponder に field editor（NSTextView）を
    /// 載せる**（コントロール自身は載らない・実測 P2 R4）。よって「検索欄が編集状態」の
    /// 判定は `firstResponder == searchField` か `== currentEditor()` のいずれか。
    /// editor — field editor が実在するか（IME ガード hasMarkedText の前提）。
    fun selfTestSearchReport(): String {
        val w = window ?: return "history: panel 未構築"
        val sf = searchField ?: return "searchField=nil"
        val fr = w.firstResponder
        val editor = sf.currentEditor()
        val focused = fr == sf || (editor != null && fr == editor)
        return "focusedOnSearch=$focused editor=${editor != null} " +
            "firstResponder=${fr?.let { it::class.simpleName } ?: "null"} " +
            "query='$query' displayed=${displayed.size}"
    }

    /// 検証用: 空状態ラベルの現在文言（「該当なし」/「履歴はまだありません」の出し分け確認）。
    fun selfTestEmptyText(): String = emptyLabel?.stringValue ?: ""

    /// 検証用: 選択行の文字色反転（backgroundStyle・R5 構造検査・`--gui-selftest`）。
    /// a) **結線**: cell の実 ObjC クラス method list に `setBackgroundStyle:` が在るか
    ///    （Kotlin override は klib final で不可 → runtime 差し替えの実在証明。
    ///    AppKit の行描画時の実設定 selector がこの IMP に到達する構成）
    /// b) **動作**: 実 cell の `backgroundStyle` property へ direct call（AppKit と同じ
    ///    `setBackgroundStyle:` msgSend 経路）→ label.textColor が
    ///    alternateSelectedControlTextColor へ反転し、Normal で labelColor へ復帰すること
    ///    （色比較は ObjC `isEqual:`）。
    /// 正直注記: 実行で emphasized が載るのは**選択が active（key window あり）のときだけ**
    /// — 開発シェルは activate 拒否で key を取れないため、実選択行の見た目確認は実機目視。
    fun selfTestCellEmphasis(): String {
        val cell = HistoryRowCell()
        // a) override の ObjC 導出（method list ダンプ・返却領域は free 必須）
        var exported = false
        memScoped {
            val count = alloc<kotlinx.cinterop.UIntVar>()
            val list = class_copyMethodList(object_getClass(cell), count.ptr) ?: return@memScoped
            try {
                for (i in 0L until count.value.toLong()) {
                    val m = list.plus(i)?.pointed?.value ?: continue
                    val n = method_getName(m)?.let { NSStringFromSelector(it) } ?: continue
                    if (n == "setBackgroundStyle:") exported = true
                }
            } finally {
                free(list)
            }
        }
        // b) 同一 setter の動作（Swift の didSet と同じ分岐を実データで通す）
        cell.backgroundStyle = NSBackgroundStyleEmphasized
        val emphOk = cell.label.textColor == NSColor.alternateSelectedControlTextColor
        cell.backgroundStyle = NSBackgroundStyleNormal
        val normalOk = cell.label.textColor == NSColor.labelColor
        return "setBackgroundStyle:導出=$exported emphasized反転=$emphOk labelColor復帰=$normalOk"
    }

    /// 検証用: resignKey で閉じる挙動（R6 構造検査・`--gui-selftest`）。
    /// **同一の NotificationCenter  dispatch 経路**への programmatic post で発火させる
    /// （ハンドラ direct call より一段正直: 観察者登録・object 一致・main queue 同期実行
    /// まで実経路を通る。`queue=mainQueue` + 主スレッド post は同期的に block が走る
    /// ＝ Foundation の仕様）。
    /// 正直注記: 実「他所クリック → OS が didResignKey を発火」は開発シェルでは作れない
    /// （パネルが key を取れないため OS 発火自体が起きない）→ 実機目視でのみ確定。
    fun selfTestFireResignKey(): String {
        val w = window ?: return "history: panel 未構築"
        val registered = resignKeyObserver != null
        w.makeKeyAndOrderFront(null) // 表示状態を作ってから発火（閉じる前提の可視状態）
        val before = w.isVisible()
        // （`object:` 引数は Kotlin 予約語と衝突するため位置指定で渡す）
        NSNotificationCenter.defaultCenter.postNotificationName(
            NSWindowDidResignKeyNotification,
            w,
            null,
        )
        val after = w.isVisible()
        return "観察者登録=$registered before=$before post後は表示=$after " +
            "発火→閉じた=${before && !after && registered}"
    }

    /// 開き処理本体（Swift `open` と同じ順）: スナップショット → 検索クリア → 絞り込み →
    /// （任意 center）→ makeKeyAndOrderFront → **検索欄にフォーカス**。
    /// ↑↓・^J^K・数字・Enter・Esc はローカル監視が握るので、検索欄が first responder の
    /// ままでも選択操作は効く（Swift と同一設計 — 監視が先に握り、残った文字が検索欄へ届く）。
    private fun openPanel(w: NSWindow, center: Boolean) {
        snapshotRows()
        searchField?.stringValue = "" // 前回開いたときの検索は残さない（Swift open）
        query = ""
        applyFilter()
        if (center) w.center()
        w.makeKeyAndOrderFront(null)
        w.makeFirstResponder(searchField) // 開いてすぐ打鍵で絞り込み（Spotlight と同じ入口）
    }

    /// 開いた時点の行番号スナップショット（Swift `allItems = store.items` 相当）。
    private fun snapshotRows(): List<Int> =
        (0 until source.rowCount()).toList().also { allRows = it }

    /// クエリで絞り込んで表示配列を作り直し、再読込 + 先頭行選択 + 空/該当なしラベルを
    /// 切り替える（Swift `applyFilter` と同じ内容）。
    private fun applyFilter() {
        val all = allRows ?: snapshotRows() // 初回（headless 検証）はライブ値
        query = searchField?.stringValue ?: query
        displayed = if (query.isEmpty()) {
            all
        } else {
            all.filter { localizedContains(source.textAt(it), query) }
        }
        table?.reloadData()
        if (displayed.isNotEmpty()) {
            selectRow(0L)
        }
        val empty = emptyLabel ?: return
        empty.setHidden(displayed.isNotEmpty())
        empty.stringValue = if (all.isEmpty()) emptyText else noMatchText
    }

    /// 単一選択で行を見せる（Swift `selectRow(_:)` と同じ）。
    private fun selectRow(row: Long) {
        val tbl = table ?: return
        tbl.selectRowIndexes(NSIndexSet.indexSetWithIndex(row.toULong()), byExtendingSelection = false)
        tbl.scrollRowToVisible(row)
    }

    /// 選択行を ±1 動かす（矢印・^J^K 共用・Swift `moveSelection` と同じクランプ）。
    private fun moveSelection(delta: Long) {
        if (displayed.isEmpty()) return
        val current = table?.selectedRow ?: -1L
        selectRow(minOf(maxOf(current + delta, 0L), displayed.size.toLong() - 1L))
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

        // 検索欄（M16）: ヘッダ直下に左右インセット 16pt でフル幅 1 本（Swift と同一定数）。
        // タイピングは controlTextDidChange、✕ クリアは action でライブ絞り込み。
        // （Enter はキー監視が先に握って選択に使う — Swift と同じ優先順位）
        val search = NSSearchField()
        search.placeholderString = "検索"
        search.font = NSFont.systemFontOfSize(13.0)
        search.delegate = this
        search.target = this
        search.action = installTargetAction(this, "konpeHistorySearchAction:") { applyFilter() }
        search.translatesAutoresizingMaskIntoConstraints = false
        glass.addSubview(search)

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
        tbl.delegate = this   // view-based 描画（HistoryRowCell・Swift 構成）
        // ダブルクリック確定: Swift `tableView.doubleAction = #selector(doubleClicked)` 相当。
        // 自前 selector は components の installTargetAction（runtime に class_addMethod）。
        tbl.target = this
        tbl.doubleAction = installTargetAction(this, "konpeHistoryDoubleClicked:") {
            choose(table?.clickedRow ?: -1L) // Swift choose(row: tableView.clickedRow)
        }

        val scroll = NSScrollView()
        scroll.hasVerticalScroller = true
        scroll.autohidesScrollers = true
        scroll.drawsBackground = false
        scroll.backgroundColor = NSColor.clearColor
        scroll.documentView = tbl

        // 空状態ラベル（0 件 / 該当なしのときだけ見せる・ガラス中央）
        val empty = NSTextField.labelWithString(emptyText)
        empty.textColor = NSColor.secondaryLabelColor
        empty.setHidden(true)

        // --- Auto Layout（Swift 側 constraints と同じ定数: 検索欄 top=header.bottom+8、
        //     scroll top=search.bottom+6、検索欄左右 ±16）。glass は contentView ---
        for (v in listOf<NSView>(header, hint, search, scroll, empty)) {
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
                search.topAnchor.constraintEqualToAnchor(header.bottomAnchor, constant = 8.0),
                search.leadingAnchor.constraintEqualToAnchor(glass.leadingAnchor, constant = 16.0),
                search.trailingAnchor.constraintEqualToAnchor(glass.trailingAnchor, constant = -16.0),
                scroll.topAnchor.constraintEqualToAnchor(search.bottomAnchor, constant = 6.0),
                scroll.leadingAnchor.constraintEqualToAnchor(glass.leadingAnchor),
                scroll.trailingAnchor.constraintEqualToAnchor(glass.trailingAnchor),
                scroll.bottomAnchor.constraintEqualToAnchor(glass.bottomAnchor, constant = -6.0),
                empty.centerXAnchor.constraintEqualToAnchor(glass.centerXAnchor),
                empty.centerYAnchor.constraintEqualToAnchor(glass.centerYAnchor),
            ),
        )
        panel.contentView = glass

        // 「他所をクリック → パネルがキーを失う（didResignKey）」で閉じる（Swift
        // resignKeyObserver 1:1・R6）。buildPanel 末尾登録も Swift と同じ位置。
        // - 再入安全: 選択/Esc での close も orderOut を通るが、その最中に本通知が
        //   再発火しても orderOut は冪等（Swift「close() は冪等なので閉じる処理中の
        //   resignKey 再入でも安全」と同じ基準）。
        // - Swift 注記「windowWillClose から close() を呼ばない（orderOut まで走ると
        //   閉じ処理の再入になる）」の対応: 本部品は閉じ経路が orderOut のみで
        //   windowWillClose（performClose のイベント）を配線しない設計。windowWillClose で
        //   外していた key monitor も、当部品は keyWindow ガードの常設監視のため外し作業
        //   自体が存在せず、再入源そのものが無い（設計差として正直記録）。
        //   赤閉じボタンは borderless のため元々無し。
        // （`object:` 引数は Kotlin 予約語と衝突するため位置指定で渡す）
        resignKeyObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            NSWindowDidResignKeyNotification,
            panel,
            NSOperationQueue.mainQueue,
        ) { _ ->
            panel.orderOut(null) // Swift close() 相当（監視の張替え・取り外しは上記の理由で不要）
        }

        table = tbl
        emptyLabel = empty
        searchField = search
        installKeyMonitor()
        applyFilter() // 構築時点の表示配列/ラベルを確定（選択系が窓なしでも安全に動くため）
        return panel
    }

    // MARK: - ローカルキー監視（Swift installKeyMonitor の 1:1 ポート）

    /// パネルが key のあいだだけキー入力を横取りする（ローカル監視なので権限不要）。
    /// 検索欄が first responder でもローカル監視は先に通る — ここで選択系
    /// （Esc / Enter / ↑↓ / ^J^K / 数字 1-9）を握り、握らなかった文字キーだけが
    /// 検索欄に届いて絞り込みになる（Swift と同一設計）。
    /// 監視は構築時に 1 回だけ張り、窓の閉まいでも外さない（keyWindow で毎回ガードするため
    /// 放置で無害。Swift の open/close 張替と挙動等価・取り逃しバグが無い）。
    private fun installKeyMonitor() {
        if (keyMonitor != null) return // 構築は 1 回のみだが、将来の再構築に備え冪等に
        keyMonitor = NSEvent.addLocalMonitorForEventsMatchingMask(NSEventMaskKeyDown) { event ->
            val w = window
            // パネルが key でないあいだは全素通し（Swift は監視自体を張らない区間に相当）。
            if (w == null || !w.isKeyWindow()) return@addLocalMonitorForEventsMatchingMask event
            // 日本語 IME の変換中（marked text あり）は全キーを素通し（Swift と同じ）。
            // ここで Enter を握ると「変換確定」を横取りして項目選択してしまう。
            if (isComposing()) return@addLocalMonitorForEventsMatchingMask event
            val keyCode = event?.keyCode?.toLong() ?: -1L
            val mods = event?.modifierFlags ?: 0uL
            // ^ のみ併用（⌘/⌥ 付きは他所のキーとして通す）なら Vim 系移動（Swift 準拠）。
            val ctrlOnly = mods and NSEventModifierFlagControl != 0uL &&
                mods and (NSEventModifierFlagCommand or NSEventModifierFlagOption) == 0uL
            when {
                keyCode == ESC_KEYCODE -> { w.orderOut(null); null } // Esc（Swift close()）
                keyCode == RETURN_KEYCODE -> {
                    choose(table?.selectedRow ?: -1L) // Swift: kVK_Return → choose(selectedRow)
                    null // Enter を飲み込む（裏の default button 等を発火させない）
                }
                keyCode == UP_KEYCODE || (keyCode == K_KEYCODE && ctrlOnly) -> {
                    moveSelection(-1L); null
                }
                keyCode == DOWN_KEYCODE || (keyCode == J_KEYCODE && ctrlOnly) -> {
                    moveSelection(1L); null
                }
                else -> {
                    // 数字キー 1〜9 で表示中 9 件を即選択。クエリ空のときだけ（検索優先）。
                    // 選択に使えない数字（該当行なし・⌘⌥^ 付き）は握らず検索欄へ通す。
                    val noMods = mods and
                        (NSEventModifierFlagCommand or NSEventModifierFlagOption or
                            NSEventModifierFlagControl) == 0uL
                    val ch = if (noMods && query.isEmpty()) {
                        event?.charactersIgnoringModifiers?.firstOrNull()
                    } else {
                        null
                    }
                    val digit = if (ch != null && ch in '1'..'9') ch.code - '0'.code else -1
                    if (digit in 1..9 && digit <= displayed.size) {
                        choose(digit.toLong() - 1L)
                        null
                    } else {
                        event
                    }
                }
            }
        }
    }

    /// 検索欄の field editor が IME 変換中か（Swift の
    /// `(searchField.currentEditor() as? NSTextInputClient)?.hasMarkedText()` 相当）。
    /// editor 未生成（編集中でない）は false。`as? NSTextInputClientProtocol` は
    /// ObjC protocol への cast として K/N でも解決できる（klib に protocol 実在）。
    private fun isComposing(): Boolean =
        (searchField?.currentEditor() as? NSTextInputClientProtocol)?.hasMarkedText() == true

    // MARK: - NSSearchFieldDelegate（検索入力のライブ絞り込み）

    /// 検索欄へのタイピングでライブ絞り込み（first responder が検索欄のあいだ呼ばれる。
    /// Swift controlTextDidChange と同じ中身。klib の protocol override で効くか検証 →
    /// 効かなかった場合は NSControlTextDidChangeNotification 購察へ差し替え・P1-REPORT 記載）。
    override fun controlTextDidChange(obj: NSNotification) {
        applyFilter()
    }

    // MARK: - NSArrayDataSourceProtocol（行この数の供給元）

    /// 行数。**表示配列（絞り込み後）基準**（Swift `numberOfRows = items.count` と同じ）。
    /// selector: `numberOfRowsInTableView:`
    override fun numberOfRowsInTableView(tableView: NSTableView): Long = displayed.size.toLong()

    // MARK: - NSTableViewDelegateProtocol（view-based 描画）

    /// セル view。selector: `tableView:viewForTableColumn:row:`。
    /// Swift と同じ内容: 「N. 最初の行だけ」＋全文は toolTip（システムツールチップ）。
    /// row は表示配列基準 → `displayed[row]` で元行に写す。
    override fun tableView(
        tableView: NSTableView,
        viewForTableColumn: NSTableColumn?,
        row: Long,
    ): NSView? {
        val i = row.toInt()
        if (i < 0 || i >= displayed.size) return null
        val cell = tableView.makeViewWithIdentifier(CELL_ID, owner = null) as? HistoryRowCell
            ?: HistoryRowCell()
        val text = source.textAt(displayed[i])
        cell.label.stringValue = "${i + 1}. ${text.lineSequence().firstOrNull() ?: ""}"
        cell.toolTip = text // 自作プレビュー窓なし（Swift 実機比較の結論・2026-12-23）
        return cell
    }

    /// 行数の自己検証用（window server 無しでデータソース口が正しく応答することを確認する）。
    fun selfTestRowCount(): Long = numberOfRowsInTableView(NSTableView())

    init {
        // 構築直後の表示配列を確定させておく（窓無し状態の検証・データソース口が
        // 絞り込み前全件で正しく応答するため）。UI 要素は全て null セーフ経路。
        snapshotRows()
        applyFilter()
    }
}

/// 大文字小文字無視の contains（Swift 本番 `localizedCaseInsensitiveContains` の近似）。
/// **正直注記（P2 R4 実測）**: platform klib に `NSLocalizedCaseInsensitiveSearch` は無く、
/// NSString の `rangeOfString:options:` も Kotlin 名で導出されていない（selector は
/// klib に存在するが呼べない）。そこで Kotlin stdlib の `contains(ignoreCase=true)`。
/// 日本語＋ASCII の履歴文字列では localization 起因の差は出ない
/// （差が出るのはトルコ語 i 等の局所依存大小変換のみ）。
private fun localizedContains(haystack: String, needle: String): Boolean =
    haystack.contains(needle, ignoreCase = true)

/// 履歴 1 行のセル（Swift `HistoryRowView` の写し・再利用率あり）。
/// 行いっぱいにラベルを伸ばすと文字が上ずるので、**centerY 固定・左右インセット 16pt**
/// （Swift の実機反馈 2026-12-17 と同じ構造）。
private class HistoryRowCell : NSTableCellView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    val label: NSTextField = NSTextField.labelWithString("")

    init {
        identifier = CELL_ID
        label.font = NSFont.systemFontOfSize(13.0)
        label.lineBreakMode = NSLineBreakByTruncatingTail
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)
        NSLayoutConstraint.activateConstraints(
            listOf(
                label.leadingAnchor.constraintEqualToAnchor(leadingAnchor, constant = 16.0),
                label.trailingAnchor.constraintEqualToAnchor(trailingAnchor, constant = -16.0),
                label.centerYAnchor.constraintEqualToAnchor(centerYAnchor),
            ),
        )
        // 選択行の文字色反転の結線（Swift `backgroundStyle didSet` の 1:1・R5）。
        // **K/N 2.4.21 実測**: `backgroundStyle` は klib 側で **final**（`override var
        // backgroundStyle` は "is final and cannot be overridden"）→ Kotlin override 不能。
        // canBecomeKey と同じ **ObjC runtime 口**（class_addMethod + staticCFunction IMP・
        // P1 §5-1）で `setBackgroundStyle:` を実クラスに差し、super の IMP へ転送する。
        linkBackgroundStyleOverride(this)
    }
}

// MARK: - backgroundStyle 反転の runtime 結線（R5・P1-REPORT §14）

/// IMP 本体: 実例（self）の label 色を差し替える（Swift `didSet` と同じ働き）。
/// 型エンコーディング `v@:q` = `void (id self, SEL _cmd, NSInteger style)`
/// （**実測**: NSBackgroundStyle は klib で Long=NSInteger typealias。ULong/Q ではない）。
/// - `self` を **`Any?` 型にすると K/N が ObjC id→Kotlin 実体へ自動 bridging する**
///   （TargetAction の actionTrampoline と同じ機構・P1 §5-1）。per-cell レジストリ不要。
/// - void 返りで問題ない — これは **AppKit が直接 msgSend する実 signature** であり、
///   `performSelector:` 経由（ARC が返り値を id 化する）ではない（P1 §5-3 と混同しないこと）。
/// - **super 非転送（意図的）**: NSTableCellView 側の setter は内部保存だけで可視挙動が無く
///   （見た目の変化は Swift 版も subclass didSet が加えていたもの）、`backgroundStyle` の
///   getter を部品から読み戻す場所も無い。C 関数 pointer の `.invoke` は `Any?` 引数形を
///   取れない（実測）ため転送口を作らず省略 — 実機で異常が出れば objc_msgSendSuper 版を足す。
private val BG_STYLE_IMP = staticCFunction<Any?, COpaquePointer?, Long, Unit> { self, _, style ->
    val cell = self as? HistoryRowCell ?: return@staticCFunction
    // Swift の didSet と同じ分岐: 選択（emphasized）は白系へ反転 / それ以外は labelColor。
    cell.label.textColor = if (style == NSBackgroundStyleEmphasized) {
        NSColor.alternateSelectedControlTextColor
    } else {
        NSColor.labelColor
    }
}

/// 実クラスへ `setBackgroundStyle:` を差す。Kotlin override は klib final で不可のため、
/// canBecomeKey と同じ ObjC runtime 口を使う（P2 R2 の実績経路）。class_addMethod は
/// **冪等ではないが、既に実クラスへ載っていれば false を返すだけ**（2 实例目以降は無害）で、
/// class_getInstanceMethod は super のメソッドを拾ってしまうため「未結線判定」には使えない
/// （R5 実測）。戻り値は意図的に見ない。
private fun linkBackgroundStyleOverride(cell: HistoryRowCell) {
    val cls = object_getClass(cell) ?: return
    class_addMethod(
        cls,
        sel_registerName("setBackgroundStyle:"),
        BG_STYLE_IMP.reinterpret<kotlinx.cinterop.CFunction<() -> Unit>>(),
        "v@:q", // void (id, SEL, NSInteger)
    )
}

/// 窓寸法は Swift 版 buildPanel と同じ 520x380（実機反馈ラウンド 2）。
/// NSObject サブクラスの companion に field は持てないので topLevel 定数（P1 の既知陷阱）。
private const val PANEL_W = 520.0
private const val PANEL_H = 380.0

/// セル reuse identifier（Swift `HistoryRowView.id` と同じ文字列）。
private const val CELL_ID = "HistoryRowCell"

// ローカル監視の keycode（Carbon kVK_* と同じ数値。テンキー Enter は対象外＝Swift 準拠）。
private const val ESC_KEYCODE = 53L
private const val RETURN_KEYCODE = 36L
private const val UP_KEYCODE = 126L
private const val DOWN_KEYCODE = 125L
private const val K_KEYCODE = 40L  // kVK_ANSI_K（^K）
private const val J_KEYCODE = 38L  // kVK_ANSI_J（^J）
