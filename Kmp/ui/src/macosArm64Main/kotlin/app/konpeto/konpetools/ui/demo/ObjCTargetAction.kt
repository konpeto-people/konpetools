@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.staticCFunction
import platform.Foundation.NSStringFromSelector
import platform.darwin.NSObject
import platform.darwin.sel_registerName
import platform.objc.class_addMethod
import platform.objc.object_getClass

/// selector 参照（K/N の `SEL` は `CPointer<out CPointed>?` として出てくる。型名を直接
/// import できないため、正体に一度だけ名前を付けて他ファイルから使えるようにする）。
internal typealias SelRef = kotlinx.cinterop.CPointer<out kotlinx.cinterop.CPointed>?

/** AppKit 標準 `-[NSApplication terminate:]`（Kotlin 由来ではないので安定）。 */
internal val TERMINATE_SEL: SelRef get() = sel_registerName("terminate:")

/// Kotlin 側ハンドラを **任意の selector 名**で AppKit target-action に接続する部品（P1-C）。
///
/// ## なぜ必要か（K/N 2.4.21 実測の陷阱 — P1-REPORT / kb 行き）
/// Kotlin の NSObject サブクラスにカスタムメソッド（例 `fun demoMenuAction(sender: Any?)`）を
/// 書いても **ObjC runtime へ一切露出しない**。`class_copyMethodList` で確認できるのは
/// init / override した protocol メソッド（`applicationDidFinishLaunching:` 等）/
/// K/N のメモリ管理用 shim のみで、`respondsToSelector("demoMenuAction:")` は false。
/// （`@ObjCName` も試したが露出せず — framework エクスポート用らしい。
/// `class_addMethod` は platform.darwin ではなく **platform.objc** にある。）
/// つまりカスタム selector の target-action は **ビルドが通っても実行時に絶対に届かない**
/// （AppKit 側は黙って無視 or unrecognized selector）。
///
/// ## 実装方針
/// `class_addMethod` で実クラスにメソッドを生やし、実体は **1 個の静的 trampoline** に集約:
/// trampoline は呼ばれた `_cmd`（selector 名）でハンドラ表を引き、Kotlin クロージャ
/// （対象インスタンス参照はクロージャが捕捉）を呼ぶ。型エンコーディングは
/// `@@:@` = `id (id self, SEL _cmd, id sender)`（void の `v@:@` は実測でクラッシュ、下記参照）。
///
/// ハンドラ表は main thread からのみ読み書きする（AppKit の action も monitor も
/// main thread 前提。登録は起動/窓構築時に集中）。別スレッドから登録するならロックを足す。
private val actionHandlers = HashMap<String, (Any?) -> Unit>()

/**
 * 全 action 共用の trampoline。self は使わない — sender だけハンドラへ渡す。
 *
 * 返り値は **`id`（nil）にすること**。型エンコーディングを `v@:@`（void）にすると、
 * `performSelector:withObject:` 側は返り値を id として参照カウント操作するため、
 * ゴミレジストリを掴んで **SIGSEGV** する（実測・P1-REPORT 陷阱欄）。
 * AppKit の menu/control dispatch は返り値を読まないが、`@@:@` にしておけば両対応。
 */
private val actionTrampoline =
    staticCFunction<Any?, COpaquePointer?, Any?, Any?> { _ /* self */, cmd, arg ->
        val name = NSStringFromSelector(cmd) ?: return@staticCFunction null
        actionHandlers[name]?.invoke(arg)
        null // id = nil を返す（上のコメント）
    }

/** trampoline の型エンコーディング: `id (id self, SEL _cmd, id sender)`。void 版は実測で SIGSEGV。 */
private const val ACTION_TYPE_ENCODING = "@@:@"

/**
 * `target` の実クラスに `selectorName` を生やし、`handler` を結び付ける。
 * 戻り値は menu/control の `action` にそのまま渡せる selector 参照。
 * 同一 selector の再登録（窓の再構築など）は class_addMethod を飛ばして
 * ハンドラ表の差し替えだけ行う（冪等）。
 */
internal fun installTargetAction(
    target: NSObject,
    selectorName: String,
    handler: (Any?) -> Unit,
): SelRef {
    val sel = sel_registerName(selectorName)
    if (!target.respondsToSelector(sel)) {
        val cls = object_getClass(target)
        val imp = actionTrampoline.reinterpret<kotlinx.cinterop.CFunction<() -> Unit>>()
        val added = class_addMethod(cls, sel, imp, ACTION_TYPE_ENCODING)
        check(added) { "class_addMethod failed: $selectorName" }
    }
    actionHandlers[selectorName] = handler
    return sel
}
