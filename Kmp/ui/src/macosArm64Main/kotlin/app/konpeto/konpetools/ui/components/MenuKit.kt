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
class MenuEntry(
    val title: String,
    val id: String,
    val onClick: (NSMenuItem) -> Unit,
    val keyEquivalent: String = "",
    val keyEquivalentModifierMask: ULong = 0uL,
    /// SF Symbol アイコン（任意・R7）。指定時は template 画像として載る
    /// （メニューハイライトで自動反転）。**macOS 27 では AppKit がメニュー画像を既定で
    /// 隠し、宣言口（preferredImageVisibility）は本 K/N 環境から結線不能**のため
    /// 描画されない（[MenuIconCapabilities] 参照・P1-REPORT §16 の実測記録）。
    val symbolName: String? = null,
) : MenuNode

/// 区切り線。
object MenuDivider : MenuNode

/// サブメニュー（R7・`MenuGroup` の発展としてアイコン対応。入れ子に `MenuSubmenu` を
/// 置けば多段にもなる）。Swift の「その他…」タイル submenu 相当。
class MenuSubmenu(
    val title: String,
    val symbolName: String? = null,
    val items: List<MenuNode>,
) : MenuNode

/// ライブ情報行（action なし・タイトルは `menuNeedsUpdate` 直前に再評価）。
class MenuLiveEntry(
    val id: String,
    /// 表示文字列供給。**null または空文字列ならそのライブ行は非表示**（hidden）
    /// （Swift BatteryModule の `visible=false` で行ごと消す挙動に寄せた・R7）。
    /// 再評価は rebuild 時と `menuNeedsUpdate`（メニューを開く直前）に行われる。
    val titleProvider: () -> String?,
) : MenuNode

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
///
/// **macOS 27 の落とし穴（Swift kb-menu-icons 実測・2026-12-19）**: 27 では AppKit が
/// メニュー項目画像を既定で隠す。`preferredImageVisibility = .visible`（NSInteger 引数の
/// setter `setPreferredImageVisibility:`・`v@:q`）の宣言が必要だが、**本 K/N 2.4.21 環境では
/// 結線不能**と R7 で実測確定した（詳細 P1-REPORT §16。全経路の実測記録）:
/// - platform klib はプロパティを未導出（klib の SDK が古い）
/// - KVC `setValue:forKey:` も未導出（`NSKeyValueCoding` 系は klib に一切無い）
/// - C 関数 pointer を Kotlin から呼べない（`staticCFunction` 結果の直接 call / `.invoke`
///   不可・`objc_msgSend` は変引数マッピング皆無で NSInteger を載せられない）
/// - NSInvocation 口は発火まで組めるが、**NSInteger 引数を native memory に書けない**
///   （`LongVar` の `.value` 代入は未導出形・`writeBits` intrinsic は全定数引数でも
///   codegen assertion でリンク失敗）
/// → `image` 代入自体は残す（macOS 26 以前では表示される・klib が口を持ち次第有効になる
/// 前方互換コード）。27 では AppKit が隠すため [MenuIconCapabilities] によりcaller が
/// 「アイコンが見える OS か」を判定できる。
private fun applySymbolIcon(item: NSMenuItem, symbolName: String) {
    item.image = NSImage.imageWithSystemSymbolName(symbolName, accessibilityDescription = item.title)
    item.image?.template = true // ハイライト（青背景）で自動反転（Swift template 画像と同じ）
}

/// メニューアイコン可視性の runtime 能力（R7・正直判定）。
///
/// macOS 27 では AppKit がメニュー項目画像を既定で隠し、`preferredImageVisibility` を
/// K/N から宣言できない（上の `applySymbolIcon` の実測記録参照）。よって
/// **27 以降では `symbolName` を載せてもアイコンは描画されない**（画像代入自体は行うので、
/// OS が方針を変えたり klib が口を持ち次第、そのまま表示される）。
/// 「アイコン無しでも成立するタイトル」で UI を組むこと（Swift 側のタイル図柄は
/// 元々 `tileDiagram` 自作描画であり SF Symbol 依存ではない・AppDelegate 283-304 参照）。
object MenuIconCapabilities {
    /// 実 OS が `preferredImageVisibility` setter を持つか（= 隠し方針の新 OS か）。
    /// true のとき本環境ではアイコンは描画されない（宣言口が無い）。
    val osHidesMenuImages: Boolean get() = menuImageVisibilitySetterExists

    /// true なら `symbolName` のアイコンが実際に見える見込み（macOS 26 以前）。
    val iconsVisible: Boolean get() = !menuImageVisibilitySetterExists

    private val menuImageVisibilitySetterExists: Boolean by lazy {
        NSMenuItem().respondsToSelector(sel_registerName("setPreferredImageVisibility:"))
    }
}

/// 宣言（`MenuNode` ツリー）から NSMenu を組み立てるコントローラ。
/// 自分が `NSMenuDelegate` になり、ライブ行の更新を肩代わりする。
class MenuController : NSObject(), platform.AppKit.NSMenuDelegateProtocol {

    /// 組み立て済みメニュー（`NSStatusItem.menu` にそのまま渡す）。
    val menu: NSMenu = NSMenu()

    /// ライブ行の実体と再評価クロージャ（rebuild のたび作り直し）。
    /// provider の返りが null/空文字 → 行ごと hidden（[MenuLiveEntry] の KDoc 参照）。
    private val liveEntries: MutableList<Pair<NSMenuItem, () -> String?>> = mutableListOf()

    /// selector 連番（項目ごとに一意な trampoline selector を振る）。
    private var selectorSeq: Int = 0

    init {
        menu.delegate = this
    }

    /// 宣言からメニューを再構築する。`id` → 実 `NSMenuItem` の写像を返す
    /// （ラジオの初期 state など、構築後の後加工に使う）。
    fun rebuild(nodes: List<MenuNode>): Map<String, NSMenuItem> {
        menu.removeAllItems()
        liveEntries.clear()
        val byId = LinkedHashMap<String, NSMenuItem>()
        for (node in nodes) addNode(node, menu, byId)
        return byId
    }

    private fun addNode(node: MenuNode, parent: NSMenu, byId: LinkedHashMap<String, NSMenuItem>) {
        when (node) {
            is MenuEntry -> {
                // selector は項目ごと一意（同一 name 再登録はハンドラ表の差し替えで冪等）。
                selectorSeq += 1
                val entry = node
                val sel = installTargetAction(this, "konpeMenu$selectorSeq:") { sender ->
                    (sender as? NSMenuItem)?.let { entry.onClick(it) }
                }
                val item = NSMenuItem(title = node.title, action = sel, keyEquivalent = node.keyEquivalent)
                item.target = this // trampoline → ハンドラ表 → onClick（TargetAction.kt 参照）
                item.representedObject = node.id
                if (node.keyEquivalentModifierMask != 0uL) {
                    item.keyEquivalentModifierMask = node.keyEquivalentModifierMask
                }
                if (node.symbolName != null) applySymbolIcon(item, node.symbolName)
                parent.addItem(item)
                byId[node.id] = item
            }
            is MenuDivider -> parent.addItem(NSMenuItem.separatorItem())
            is MenuSubmenu -> {
                val parentItem = NSMenuItem(title = node.title, action = null, keyEquivalent = "")
                if (node.symbolName != null) applySymbolIcon(parentItem, node.symbolName)
                val submenu = NSMenu(title = node.title)
                // submenu も同一コントローラが delegate を持つ（ライブ行を submenu に置ける）
                submenu.delegate = this
                for (child in node.items) addNode(child, submenu, byId)
                parentItem.submenu = submenu
                parent.addItem(parentItem)
            }
            is MenuLiveEntry -> {
                // action なし = AppKit が自動で disabled にする情報専用行。
                // 初期の表示/非表示も今の provider 値で決めておく（開く前から空なら隠す）。
                val item = NSMenuItem(title = node.titleProvider() ?: "", action = null, keyEquivalent = "")
                item.representedObject = node.id
                item.setHidden(item.title.isNullOrEmpty()) // isHidden は getter 名。K/N は setHidden(x)
                liveEntries += item to node.titleProvider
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
