@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import kotlinx.cinterop.LongVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AppKit.NSMenuItem
import platform.Foundation.NSInvocation
import platform.Foundation.NSMethodSignature
import platform.Foundation.NSNumber
import platform.darwin.NSObject
import platform.darwin.sel_registerName

/**
 * メニュー項目画像の **常時表示**（`preferredImageVisibility = .visible`）を
 * K/N から runtime で焼込む口（P2-V・Swift `makeTileItem` の
 * `if #available(macOS 27.0, *) { item.preferredImageVisibility = .visible }` 相当）。
 *
 * ## なぜ runtime ごしなのか（実測の歴史・P1-REPORT §16 → 本ラウンド訂正）
 * - macOS 27 では AppKit がメニュー項目画像を既定で隠す（Apple 公式変更・Swift kb-menu-icons）。
 *   宣言には NSInteger 引数の setter `setPreferredImageVisibility:`（`v@:q`）が必要
 * - 本 K/N 2.4.21 の platform klib はこのプロパティを**未導出**（R7 実測・不変）
 * - R7 で「NSInvocation の NSInteger 引数を native memory に書けない」としたが、
 *   **あれは `kotlinx.cinterop.value`（Var の `.value` 演算子）の import 漏れが原因**だった。
 *   import 込みなら `LongVar.value = 1L` は compile/link 可 → NSInvocation で
 *   プリミティブ引数の setter を直接発火できる（本ファイルがその口。read-back 検証は
 *   gui-selftest/headless の `menuV` 検査。成否は正直にログへ出す）
 * - 読み戻しは KVC `valueForKey:`（**object 返り**なので `performSelector` で安全。
 *   void 返りの performSelector は ARC が id として誤読し SIGSEGV — §5-3 の実測教訓。
 *   よって**書き込み側は performSelector を使わず NSInvocation** を使う）
 */
internal object MenuImageVisibility {

    /// KVC キー（AppKit の property 名）。
    const val KEY = "preferredImageVisibility"

    /// NSMenuItem.ImageVisibility.visible の生値（NSInteger 1）。
    const val VISIBLE: Long = 1L

    private val setterSel = sel_registerName("setPreferredImageVisibility:")
    private val kvcSetSel = sel_registerName("setValue:forKey:")
    private val kvcGetSel = sel_registerName("valueForKey:")

    /// 実 OS が宣言 setter を持つか（= 画像隠し方針の新 OS か。macOS 26 以前は false）。
    val supported: Boolean = NSMenuItem().respondsToSelector(setterSel)

    /**
     * 項目に visible を焼込む。返り値は「発火まで成功したか」（true でも**描画は実機目視**、
     * 自己宣言できるのは値が届いたところまで）。setter が無い OS（26 以前）は
     * `false` を返すが、そもそも隠されない OS なので呼び出し側は失敗扱い不要。
     */
    fun applyVisible(item: NSMenuItem): Boolean {
        if (!item.respondsToSelector(setterSel)) return false
        val sig = item.methodSignatureForSelector(setterSel) as? NSMethodSignature ?: return false
        val inv = NSInvocation.invocationWithMethodSignature(sig) as? NSInvocation ?: return false
        inv.target = item
        inv.selector = setterSel
        memScoped {
            // v@:q の引数 2 = NSInteger 1。LongVar の native スロットを直接渡す
            // （R7 の「書けない」は value 演算子の import 漏れ。P1-REPORT §17 に訂正記録）。
            val arg = alloc<LongVar>()
            arg.value = VISIBLE
            inv.setArgument(arg.ptr, 2L)
            inv.invoke()
        }
        return true
    }

    /**
     * KVC で読み戻す（検証用）。`valueForKey:` は object 返り（NSNumber）なので
     * `performSelector` で安全。NSNumber 経由の比較は `longValue` を優先し、
     * 導出が無い環境では description 文字列照合へ退避する。
     */
    fun readBack(item: NSMenuItem): Long? {
        if (!item.respondsToSelector(kvcGetSel)) return null
        val out = (item as NSObject).performSelector(kvcGetSel, withObject = KEY) as? NSNumber
            ?: return null
        return numberAsLong(out)
    }

    /** NSNumber → Long（longValue 導出の有無で分岐し、無ければ "1" 等の文字列照合で救う）。 */
    private fun numberAsLong(number: NSNumber): Long? =
        runCatching { number.longValue }.getOrElse { number.toString().trim().toLongOrNull() }
}
