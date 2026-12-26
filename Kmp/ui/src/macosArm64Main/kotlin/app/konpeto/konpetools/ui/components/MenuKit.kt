@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import platform.AppKit.NSImage
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.AppKit.NSStatusBar
import platform.AppKit.NSStatusItem
import platform.AppKit.NSVariableStatusItemLength
import platform.darwin.NSObject

/// ## メニュー出稿の部品（P2・C の shell 結線用 public 面）
///
/// 「宣言した項目リスト → NSMenu 組立 → selector 結線」までを `MenuController` が肩代わりし、
/// 呼び出し側は `MenuNode` のツリーを渡すだけにする（Swift 版 Utility の
/// メニュー出稿思想: モジュールは項目の宣言だけでメニューに載れる）。
///
/// - `MenuEntry` … 実行項目 1 本。`onClick` がそのまま action（`installTargetAction` 経由）。
///   `id` は `representedObject` にも載る Dispatch/追跡キー。
/// - `MenuDivider` … 区切り線。
/// - `MenuGroup` … サブメニュー（children を再帰構築）。ラジオ系は `onClick(item)` の
///   `item.menu` 経由で兄弟の state を切り替える（Swift 側 radioGroup と同じ流儀）。
/// - `MenuLiveEntry` … 情報専用行（action なし = 自動 disabled）。`menuNeedsUpdate` 直前に
///   `titleProvider` でタイトルだけ更新する（打鍵数・件数などのライブ行）。

/// メニュー項目の宣言ノード。
sealed interface MenuNode

/// 実行項目 1 本。`keyEquivalent` / `keyEquivalentModifierMask` は AppKit 準拠の生値
/// （ローカルショートカット = アプリ前面時のみ有効。グローバルは shell/system/B の領域）。
class MenuEntry(
    val title: String,
    val id: String,
    val onClick: (NSMenuItem) -> Unit,
    val keyEquivalent: String = "",
    val keyEquivalentModifierMask: ULong = 0uL,
) : MenuNode

/// 区切り線。
object MenuDivider : MenuNode

/// サブメニュー。
class MenuGroup(
    val title: String,
    val children: List<MenuNode>,
) : MenuNode

/// ライブ情報行（action なし・タイトルは `menuNeedsUpdate` 直前に再評価）。
class MenuLiveEntry(
    val id: String,
    val titleProvider: () -> String,
) : MenuNode

/// 宣言（`MenuNode` ツリー）から NSMenu を組み立てるコントローラ。
/// 自分が `NSMenuDelegate` になり、ライブ行の更新を肩代わりする。
class MenuController : NSObject(), platform.AppKit.NSMenuDelegateProtocol {

    /// 組み立て済みメニュー（`NSStatusItem.menu` にそのまま渡す）。
    val menu: NSMenu = NSMenu()

    /// ライブ行の実体と再評価クロージャ（rebuild のたび作り直し）。
    private val liveEntries: MutableList<Pair<NSMenuItem, () -> String>> = mutableListOf()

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
                parent.addItem(item)
                byId[node.id] = item
            }
            is MenuDivider -> parent.addItem(NSMenuItem.separatorItem())
            is MenuGroup -> {
                val parentItem = NSMenuItem(title = node.title, action = null, keyEquivalent = "")
                val submenu = NSMenu(title = node.title)
                // submenu も同一コントローラが delegate を持つ（ライブ行を submenu に置ける）
                submenu.delegate = this
                for (child in node.children) addNode(child, submenu, byId)
                parentItem.submenu = submenu
                parent.addItem(parentItem)
            }
            is MenuLiveEntry -> {
                // action なし = AppKit が自動で disabled にする情報専用行。
                // ライブ行も id で引ける（byId に入れないと開閉後にタイトル更新できないため不要、
                // 更新は liveEntries 側で行う）。
                val item = NSMenuItem(title = node.titleProvider(), action = null, keyEquivalent = "")
                item.representedObject = node.id
                liveEntries += item to node.titleProvider
                parent.addItem(item)
            }
        }
    }

    /// メニューを開く直前: ライブ行のタイトルを再評価して書き換える。
    override fun menuNeedsUpdate(menu: NSMenu) {
        for ((item, provider) in liveEntries) item.title = provider()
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
