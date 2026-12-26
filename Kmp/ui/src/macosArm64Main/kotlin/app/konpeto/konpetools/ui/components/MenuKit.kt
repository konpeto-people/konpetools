@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import platform.AppKit.NSImage
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.AppKit.NSStatusBar
import platform.AppKit.NSStatusItem
import platform.AppKit.NSVariableStatusItemLength
import platform.darwin.NSObject
import platform.darwin.sel_registerName

/// ## メニュー出稿の部品（P2・C の shell 結線用 public 面）
///
/// 「宣言した項目リスト → NSMenu 組立 → selector 結線」までを `MenuController` が肩代わりし、
/// 呼び出し側は `MenuNode` のツリーを渡すだけにする（Swift 版 Utility の
/// メニュー出稿思想: モジュールは項目の宣言だけでメニューに載れる）。
///
/// - `MenuEntry` … 実行項目 1 本。`onClick` がそのまま action（`installTargetAction` 経由）。
///   `id` は `representedObject` にも載る Dispatch/追跡キー（Swift `makeTileItem` の
///   representedObject=id → キー表を引いて発火、と同じ口）。
/// - `MenuDivider` … 区切り線。
/// - `MenuSubmenu` … サブメニュー（items を再帰構築）。Swift AppDelegate の
///   「その他…」タイル submenu（120-140 行）相当の入れ子を表現できる。
/// - `MenuLiveEntry` … 情報専用行（action なし = 自動 disabled）。`menuNeedsUpdate` 直前に
///   `titleProvider` でタイトルと表示/非表示を再評価する（空 → 行ごと隠す・R7）。
///
/// 矢印などのファンクションキー文字を `keyEquivalent` に載せられる（[ArrowKeys]）。

/// メニュー項目の宣言ノード。
sealed interface MenuNode

/// 実行項目 1 本。`keyEquivalent` / `keyEquivalentModifierMask` は AppKit 準拠の生値
/// （ローカルショートカット = アプリ前面時のみ有効。グローバルは shell/system/B の領域）。
/// ファンクションキー文字（矢印など）の表記は [ArrowKeys] を使う（R7 対応・検証済み）。
///
/// 呼び出し形は 2 種とも通る（実結線で両方が書かれているため・両対応）:
/// - 第 3 位置引数形（R1 契約）: `MenuEntry(title, id, { item -> ... }, keyEquivalent = ...)`
/// - 末尾ラムダ形（Kotlin 慣用）: `MenuEntry(title, id, keyEquivalent = ...) { item -> ... }`
///   （Kotlin の末尾ラムダは「最後の仮引数が関数型」でのみ書けるため、末尾に
///   [onClickTrailing] を置いている。実効ハンドラは [effectiveOnClick]）
class MenuEntry(
    val title: String,
    val id: String,
    val onClick: (NSMenuItem) -> Unit = {},
    val keyEquivalent: String = "",
    val keyEquivalentModifierMask: ULong = 0uL,
    /// SF Symbol アイコン（任意・R7）。指定時は template 画像として載る
    /// （メニューハイライトで自動反転）。macOS 27 の既定画像抑制には
    /// [MenuImageVisibility]（runtime setter 焼込み）で対抗する（P2-V・§17）。
    val symbolName: String? = null,
    /// 自作 template 画像（P2-V・Swift `makeTileItem` の `item.image = tileIcon(...)` 相当）。
    /// [TileIcons] の間取りミニ図や [BatteryIcon] を想定。載せる際に
    /// `preferredImageVisibility = .visible` を runtime で焼込む
    /// （成否は [MenuImageVisibility] の read-back 検証で正直に判定）。
    val image: NSImage? = null,
    /// 末尾ラムダ形の受け口（上の KDoc 参照）。指定時は [onClick] より優先。
    val onClickTrailing: ((NSMenuItem) -> Unit)? = null,
) : MenuNode {
    /// 実効ハンドラ（末尾形が渡っていればそれを、無ければ第 3 位置引数形を使う）。
    internal val effectiveOnClick: (NSMenuItem) -> Unit get() = onClickTrailing ?: onClick
}

/// 区切り線。
object MenuDivider : MenuNode

/// サブメニュー（R7・`MenuGroup` の発展としてアイコン対応。入れ子に `MenuSubmenu` を
/// 置けば多段にもなる）。Swift の「その他…」タイル submenu 相当。
class MenuSubmenu(
    val title: String,
    val symbolName: String? = null,
    /// 自作 template 画像（P2-V・[MenuEntry.image] と同じ口。親項目に載る）。
    val image: NSImage? = null,
    val items: List<MenuNode>,
) : MenuNode

/// ライブ情報行（タイトルは `menuNeedsUpdate` 直前に再評価）。
/// 呼び出し形は [MenuEntry] と同じ理由で 2 種対応:
/// - `MenuLiveEntry(id = ..., titleProvider = { ... })`（R7 契約）
/// - 末尾ラムダ形 `MenuLiveEntry("id") { title }`（司会 style・末尾=タイトル供給）
class MenuLiveEntry(
    val id: String,
    val titleProvider: () -> String? = { null },
    /// クリック口（P2-V・司会結線要件）。既定 null = 従来どおり action なしで
    /// AppKit が自動 disabled にする情報専用行。非 null のときは action が付き、
    /// **タイトル再評価（menuNeedsUpdate）と action 発火が両立**する（再評価は
    /// title/hidden しか触らず action/target を保持するため・Swift の
    /// 「貼付権限: …（クリックで設定）」行的な使い方）。
    val onClick: ((NSMenuItem) -> Unit)? = null,
    /// タイトル供給の末尾ラムダ形受け口。指定時は [titleProvider] より優先。
    val titleProviderTrailing: (() -> String?)? = null,
) : MenuNode {
    /// 実効タイトル供給（末尾形優先）。
    internal val effectiveProvider: () -> String? get() = titleProviderTrailing ?: titleProvider
}

/// メニューの `keyEquivalent` に載せるファンクションキー文字（R7・マッピング訂正 R8）。
/// AppKit はメニューのキー表記を私的領域（U+F700 台）の文字で受け取り、描画時に
/// グリフ（←↑→↓）へ変換する。**表示は AppKit 描画の仕事**なので、文字列としては
/// 生コードが不変であること selftest（`menucheck`）で検証する（K/N は `\u` エスケープ
/// 構築で mojibake チェーン非依存・P1 §8 と同じ作法）。
///
/// **R8 実機訂正**: 当初「F702〜F705」並べ（LEFT=F702 は偶然正解）で、RIGHT が F1 表示に
/// なった。Apple の正（`NSEvent.h` の NSUpArrowFunctionKey 群・当リポジトリでは
/// [KeySymbols] の変換表 F700=↑/F701=↓/F702=←/F703=→ と一致）を下記に採用。
object ArrowKeys {
    /// ↑ （NSUpArrowFunctionKey = U+F700）。
    const val UP = "\uF700"

    /// ↓ （NSDownArrowFunctionKey = U+F701）。
    const val DOWN = "\uF701"

    /// ← （NSLeftArrowFunctionKey = U+F702）。
    const val LEFT = "\uF702"

    /// → （NSRightArrowFunctionKey = U+F703）。
    const val RIGHT = "\uF703"
}

/// SF Symbol を menu 項目の template アイコンとして載せる（R7・MenuEntry/MenuSubmenu 共用）。
/// 載せたら必ず [MenuImageVisibility] で可視宣言も行う（下の [applyImageIcon] 経由）。
private fun applySymbolIcon(item: NSMenuItem, symbolName: String) {
    item.image = NSImage.imageWithSystemSymbolName(symbolName, accessibilityDescription = item.title)
    item.image?.template = true // ハイライト（青背景）で自動反転（Swift template 画像と同じ）
    MenuImageVisibility.applyVisible(item)
}

/// 自作 template 画像を menu 項目に載せる（P2-V・Swift `makeTileItem` の
/// `item.image = tileIcon(...)` + `preferredImageVisibility = .visible` 相当）。
///
/// **macOS 27 の落とし穴と对策の歴史（正直記録・P1-REPORT §16 → §17）**:
/// 27 では AppKit がメニュー項目画像を既定で隠す。宣言には NSInteger 引数の setter
/// `setPreferredImageVisibility:`（`v@:q`）が必要で、platform klib はこれを未導出
/// （R7 実測・不変）。R7 で「結線不能」とした NSInvocation のプリミティブ引数書き込みは、
/// **`kotlinx.cinterop.value` import 漏れが原因の誤診**だった（P2-V で訂正・実測）。
/// [MenuImageVisibility] が NSInvocation で直接発火し、KVC `valueForKey:` で読み戻す。
/// 成否・実描画は `menuV` 検査と実機目視で判定する（自己宣言は「値が届いた」まで）。
private fun applyImageIcon(item: NSMenuItem, image: NSImage) {
    image.template = true // メニューハイライトで自動反転（Swift tileDiagram/battery と同じ）
    item.image = image
    MenuImageVisibility.applyVisible(item)
}

/// メニューアイコン可視性の runtime 能力（R7 導入・P2-V で更新）。
///
/// macOS 27 では AppKit がメニュー項目画像を既定で隠す。klib は宣言口を未導出だが、
/// [MenuImageVisibility]（NSInvocation + KVC）が runtime 経由で `visible` を焼込める
/// （P2-V・成否は read-back 検査で正直判定）。26 以前は隠されないので焼込み不要。
object MenuIconCapabilities {
    /// 実 OS が `preferredImageVisibility` setter を持つか（= 隠し方針の新 OS か）。
    val osHidesMenuImages: Boolean get() = MenuImageVisibility.supported

    /// true なら画像項目が「隠されない OS」で見える（macOS 26 以前）。27 以降は
    /// [MenuImageVisibility] の runtime 焼込みに依存する（read-back で検証可能）。
    val iconsVisible: Boolean get() = !MenuImageVisibility.supported
}

/// 宣言（`MenuNode` ツリー）から NSMenu を組み立てるコントローラ。
/// MenuController インスタンスへの tag 採番（S1・main スレッドのみで構築される前提）。
/// selector 名 `konpeMenu<tag>_<seq>:` の名前空間をインスタンス単位に分けるため。
/// （他コントローラと seq が衝突するとハンドラ表が互いを踏み抜くため tag は必須）
private var menuControllerTagSeq: Int = 0
private fun nextMenuControllerTag(): Int {
    menuControllerTagSeq += 1
    return menuControllerTagSeq
}

/// 自分が `NSMenuDelegate` になり、ライブ行の更新を肩代わりする。
class MenuController : NSObject(), platform.AppKit.NSMenuDelegateProtocol {

    /// 組み立て済みメニュー（`NSStatusItem.menu` にそのまま渡す）。
    val menu: NSMenu = NSMenu()

    /// ライブ行の実体と再評価クロージャ（rebuild のたび作り直し）。
    /// provider の返りが null/空文字 → 行ごと hidden（[MenuLiveEntry] の KDoc 参照）。
    private val liveEntries: MutableList<Pair<NSMenuItem, () -> String?>> = mutableListOf()

    /// selector 連番（項目ごとに一意な trampoline selector を振る）。
    /// **rebuild ごとに 0 へ戻す**（回帰レビュー S1・2026-12-26: 戻さないとメニューを
    /// 1 回開くたび ~17 個の selector/handler が恒久蓄積する—sel_registerName は解除
    /// 不能・actionHandlers は名前キーで残り続ける。tag 付き名前にして seq を戻せば、
    /// 名前は最大項目数分に収束し installTargetAction の冪等差し替えが効く）
    private var selectorSeq: Int = 0

    /** インスタンス tag（ファイルスコープ採番）。他 MenuController との selector 名前衝突防止。 */
    private val selectorTag: Int = nextMenuControllerTag()

    /// `menuNeedsUpdate` 直後の追加フック（ライブ行再評価「後」に走る）。
    /// メニューを開く直前の rebuild（プレゼンツールの項目組み替え等）に使う（P2-V・司会結線）。
    /// **main メニューの menuNeedsUpdate でだけ発火**（submenu 開放時は呼ばない・F3 実機陷阱）。
    var onMenuNeedsUpdate: (() -> Unit)? = null

    init {
        menu.delegate = this
    }

    /// 宣言からメニューを再構築する。`id` → 実 `NSMenuItem` の写像を返す
    /// （ラジオの初期 state など、構築後の後加工に使う）。
    fun rebuild(nodes: List<MenuNode>): Map<String, NSMenuItem> {
        menu.removeAllItems()
        liveEntries.clear()
        selectorSeq = 0 // S1: rebuild ごとに連番を戻す（tag 付きで名前は最大項目数分に収束）
        val byId = LinkedHashMap<String, NSMenuItem>()
        for (node in nodes) addNode(node, menu, byId)
        return byId
    }

    private fun addNode(node: MenuNode, parent: NSMenu, byId: LinkedHashMap<String, NSMenuItem>) {
        when (node) {
            is MenuEntry -> {
                // selector は項目ごと一意（同一 name 再登録はハンドラ表の差し替えで冪等）。
                selectorSeq += 1
                val handler = node.effectiveOnClick // 末尾ラムダ形が優先（MenuEntry KDoc 参照）
                val sel = installTargetAction(this, "konpeMenu${selectorTag}_$selectorSeq:") { sender ->
                    (sender as? NSMenuItem)?.let { handler(it) }
                }
                val item = NSMenuItem(title = node.title, action = sel, keyEquivalent = node.keyEquivalent)
                item.target = this // trampoline → ハンドラ表 → onClick（TargetAction.kt 参照）
                item.representedObject = node.id
                if (node.keyEquivalentModifierMask != 0uL) {
                    item.keyEquivalentModifierMask = node.keyEquivalentModifierMask
                }
                if (node.symbolName != null) applySymbolIcon(item, node.symbolName)
                if (node.image != null) applyImageIcon(item, node.image)
                parent.addItem(item)
                byId[node.id] = item
            }
            is MenuDivider -> parent.addItem(NSMenuItem.separatorItem())
            is MenuSubmenu -> {
                val parentItem = NSMenuItem(title = node.title, action = null, keyEquivalent = "")
                if (node.symbolName != null) applySymbolIcon(parentItem, node.symbolName)
                if (node.image != null) applyImageIcon(parentItem, node.image)
                val submenu = NSMenu(title = node.title)
                // submenu も同一コントローラが delegate を持つ（ライブ行を submenu に置ける）
                submenu.delegate = this
                for (child in node.items) addNode(child, submenu, byId)
                parentItem.submenu = submenu
                parent.addItem(parentItem)
            }
            is MenuLiveEntry -> {
                // action なし = AppKit が自動で disabled にする情報専用行。onClick が
                // 付いた行は trampoline action を持つ（P2-V・再評価と発火の両立）。
                // K/N では NSMenuItem.action が val（生成時引数で渡す・実測）。
                // 初期の表示/非表示も今の provider 値で決めておく（開く前から空なら隠す）。
                val onClick = node.onClick
                var liveSel: SelRef = null
                if (onClick != null) {
                    selectorSeq += 1
                    val entry = onClick
                    liveSel = installTargetAction(this, "konpeMenuLive${selectorTag}_$selectorSeq:") { sender ->
                        (sender as? NSMenuItem)?.let { entry(it) }
                    }
                }
                val item = NSMenuItem(title = node.effectiveProvider() ?: "", action = liveSel, keyEquivalent = "")
                item.representedObject = node.id
                if (liveSel != null) item.target = this
                item.setHidden(item.title.isNullOrEmpty()) // isHidden は getter 名。K/N は setHidden(x)
                liveEntries += item to node.effectiveProvider
                parent.addItem(item)
            }
        }
    }

    /// メニューを開く直前: ライブ行のタイトルを再評価し、null/空文字なら行ごと隠す。
    /// （Swift BatteryModule の `visible=false` でメニュー行を出さない挙動と同じ・R7。
    /// 空のときタイトルは空文字を代入する — 次回に非表示→表示へ戻る際の見切れ防止）
    override fun menuNeedsUpdate(menu: NSMenu) {
        for ((item, provider) in liveEntries) {
            val text = provider()
            item.title = text ?: ""
            item.setHidden(text.isNullOrEmpty())
        }
        // サブメニューの「開く直前の組み替え」用フック（正 AppDelegate.menuNeedsUpdate の
        // presentation.refresh() 相当・P2-V 司会結線）。
        // **main メニューのときだけ**発火させる（実機陷阱 F3: submenu にも同じ delegate が
        // 飛ぶため、submenu 開放時に rebuild すると開いた submenu が removeAllItems で
        // 一瞬で壊れて選択不能になった。2026-12-26 ユーザー実機）。
        // K/N 陷阱（F5・2026-12-26 実機）: NSMenu のような **external class の ObjC
        // インスタンスは Kotlin 同一性（`===`）が保証されない** — AppKit が渡してくる
        // 同じメニューでもブリッジラッパは別物で、`menu === this.menu` は常に false。
        // ガードにするとフックが黙って一度も発火しなくなり、プレゼンの稼働状態反映が
        // 死んだ。`==`（K/N は ObjC の `isEqual:` に写像→NSObject ではポインタ一致）で
        // 比較すること。shell gui-selftest `submenuNoRebuild` に決定的検査あり
        if (menu == this.menu) onMenuNeedsUpdate?.invoke()
    }
}

/// NSStatusItem（メニューバー常駐アイコン）のホスト。
/// タイトル + SF Symbol + メニューを渡すだけでステータスアイテムを確保する。
class StatusItemHost {

    private var item: NSStatusItem? = null

    /// 確保済みボタン（`performClick` でメニューをプログラムから開ける）。
    val button get() = item?.button

    /// ステータスアイテムを作ってメニューを張る（起動時に 1 回）。
    fun install(
        title: String,
        symbolName: String? = null,
        accessibilityDescription: String? = null,
        menu: NSMenu,
    ): NSStatusItem {
        val created = NSStatusBar.systemStatusBar()
            .statusItemWithLength(NSVariableStatusItemLength)
        created.button?.title = title
        if (symbolName != null) {
            created.button?.image = NSImage.imageWithSystemSymbolName(
                symbolName, accessibilityDescription = accessibilityDescription ?: title,
            )
        }
        created.menu = menu
        item = created
        return created
    }
}
