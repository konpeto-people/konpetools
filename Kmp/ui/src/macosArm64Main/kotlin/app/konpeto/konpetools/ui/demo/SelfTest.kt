@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.AppKit.NSApplication
import platform.AppKit.NSMenuItem
import platform.Foundation.NSStringFromSelector
import platform.darwin.NSObject
import platform.darwin.sel_registerName
import platform.objc.class_copyMethodList
import platform.objc.method_getName
import platform.objc.object_getClass
import platform.posix.free

/// `--selftest` 用のヘッドレス自己検証（P1-C 検証手順の自動化部分）。
///
/// K/N の target-action は **実行時 selector 解決**なので、ビルドが通っても
/// selector 名が違えばクリック時に `unrecognized selector` で落ちる。ここは
/// ビルドで検証できない唯一の大きな穴なので、GUI（window server）を起動せずに
/// - メニュー全項目の target が action selector に応答するか（`respondsToSelector`）
/// - AppKit 標準 `terminate:` が NSApplication に存在するか
/// - protocol 準拠メソッド（applicationDidFinishLaunching: 等）が ObjC 側に出ているか
/// - 履歴データソース（NSArrayDataSource 相当）が 5 行数えるか
/// を確認し、1 つでも落ちたら非 0 終了する。
internal fun runSelfTest(): Boolean {
    DemoLog.line("selftest: begin log=${DemoLog.path()}")
    var ok = true

    // 1) メニューの target-action 結線（GUI と同一の buildStatusMenu を通す）
    val delegate = DemoDelegate()
    val menu = delegate.buildStatusMenu()
    for (i in 0L until menu.numberOfItems) {
        val item = menu.itemAtIndex(i) ?: continue
        ok = checkItem(item) && ok
        val sub = item.submenu ?: continue
        for (j in 0L until sub.numberOfItems) {
            val subItem = sub.itemAtIndex(j) ?: continue
            ok = checkItem(subItem) && ok
        }
    }

    // 2) AppKit 標準 terminate:（メニュー「終了」が叩く selector）
    val terminateOk = NSApplication.sharedApplication.respondsToSelector(TERMINATE_SEL)
    DemoLog.line("selcheck terminate: on NSApplication = $terminateOk")
    ok = ok && terminateOk

    // 2b) trampoline 往復: 登録済み action を performSelector で実際に叩いて呼び出しを確認する
    //     （K/N はカスタムメソッドを ObjC 側へ出さないため、installTargetAction が唯一の口。
    //     ここを通る＝メニュークリックと同じ経路が実在することになる）
    val invoked = mutableListOf<String>()
    val trampolineSel = installTargetAction(delegate, "selfTestTrampolineAction:") { arg ->
        invoked += "called:$arg"
    }
    val canRespond = delegate.respondsToSelector(trampolineSel)
    delegate.performSelector(trampolineSel, withObject = "ping")
    val roundTrip = invoked.firstOrNull() == "called:ping"
    DemoLog.line("selcheck trampoline respondsToSelector=$canRespond roundTrip=$roundTrip ($invoked)")
    ok = ok && canRespond && roundTrip

    // 3) protocol 準拠が ObjC runtime に出ているか（Kotlin override の selector 露出）
    for ((name, target) in listOf(
        "applicationDidFinishLaunching:" to (delegate as NSObject),
        "applicationWillTerminate:" to (delegate as NSObject),
        "menuNeedsUpdate:" to (delegate as NSObject),
        "windowShouldClose:" to (DemoSettingsWindow(DemoSettings()) as NSObject),
    )) {
        val res = target.respondsToSelector(sel_registerName(name))
        DemoLog.line("selcheck $name = $res")
        ok = ok && res
    }

    // 4) 履歴データソース（NSArrayDataSource 相当: 行数 5）
    val rows = DemoHistoryWindow().selfTestRowCount()
    DemoLog.line("datacheck history rows = $rows (期待 5)")
    ok = ok && rows == 5L

    // 5) 件数 clamp の全経路（下限・上限）
    val s = DemoSettings()
    val clampOk = s.clampCount(0) == 1L && s.clampCount(500) == 100L && s.clampCount(50) == 50L
    DemoLog.line("datacheck clampCount = $clampOk")
    ok = ok && clampOk

    DemoLog.line("selftest: ${if (ok) "PASS" else "FAIL"}")
    return ok
}

/// 1 項目ぶんの selector 応答確認。失敗時は候補 selector を印字して直す手を残す。
private fun checkItem(item: NSMenuItem): Boolean {
    if (item.submenu != null) return true // サブメニュー親（action は AppKit 内部 submenuAction:）
    val action = item.action ?: return true // action なし = 情報行（対象外）
    val selName = NSStringFromSelector(action) ?: "?"
    val target = item.target
    if (target == null) {
        // target nil = レスポンダチェーン想定。NSApplication で応答を確認できるものだけ見る
        val res = NSApplication.sharedApplication.respondsToSelector(action)
        DemoLog.line("selcheck item='${item.title}' action=$selName target=nil(nsapp) = $res")
        return res
    }
    val obj = target as NSObject
    val res = obj.respondsToSelector(action)
    DemoLog.line("selcheck item='${item.title}' action=$selName = $res")
    if (!res) {
        // K/N の ObjC クラス登録は実行時動的（Mach-O の __objc セクションに載らない）ため、
        // static ダンプでは導出 selector が分からない。runtime API で実 method 一覧を出す。
        dumpObjCMethods(obj)
        DemoLog.line("  → '$selName' 未登録。installTargetAction で生成箇所に selector 名を書いていること")
    }
    return res
}

/// NSObject 実例の ObjC インスタンスメソッド（selector）一覧をログへ。
/// target-action 結線のデバッグ専用（`class_copyMethodList` の返却領域は free 必須）。
private fun dumpObjCMethods(obj: NSObject) {
    val cls = object_getClass(obj) ?: return
    DemoLog.line("  methods of ${obj::class.simpleName}:")
    memScoped {
        val count = alloc<kotlinx.cinterop.UIntVar>()
        // 返り値は Method*（= CPointer<objc_method> の配列ポインタ）
        val list = class_copyMethodList(cls, count.ptr) ?: return@memScoped
        try {
            for (i in 0L until count.value.toLong()) {
                val method = list.plus(i)?.pointed?.value ?: continue
                val sel = method_getName(method) ?: continue
                DemoLog.line("    sel: ${NSStringFromSelector(sel)}")
            }
        } finally {
            free(list)
        }
    }
}
