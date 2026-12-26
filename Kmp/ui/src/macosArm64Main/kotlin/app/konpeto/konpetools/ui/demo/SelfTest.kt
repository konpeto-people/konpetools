@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import app.konpeto.konpetools.core.api.Tile
import app.konpeto.konpetools.ui.components.ArrowKeys
import app.konpeto.konpetools.ui.components.BatteryIcon
import app.konpeto.konpetools.ui.components.HistoryPanel
import app.konpeto.konpetools.ui.components.KeyRecorder
import app.konpeto.konpetools.ui.components.KeySymbols
import app.konpeto.konpetools.ui.components.MenuController
import app.konpeto.konpetools.ui.components.MenuImageVisibility
import app.konpeto.konpetools.ui.components.SettingsFormWindow
import app.konpeto.konpetools.ui.components.TERMINATE_SEL
import app.konpeto.konpetools.ui.components.TileIcons
import app.konpeto.konpetools.ui.components.installTargetAction
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.useContents
import kotlinx.cinterop.value
import platform.AppKit.*
import platform.Foundation.NSStringFromSelector
import platform.darwin.NSObject
import platform.darwin.sel_registerName
import platform.objc.class_copyMethodList
import platform.objc.method_getName
import platform.objc.object_getClass
import platform.posix.free

/// `--selftest` 用のヘッドレス自己検証（P1-C 検証手順の自動化部分）。
///
/// 対象は demo 本体ではなく **components**（shell 結線と同じ部品）。P1 で実機反馈を
/// 通した検査（strcheck・tabClip 系・部品往復）は `--gui-selftest` 側含め維持する。
///
/// K/N の target-action は **実行時 selector 解決**なので、ビルドが通っても
/// selector 名が違えばクリック時に `unrecognized selector` で落ちる。ここは
/// ビルドで検証できない唯一の大きな穴なので、GUI（window server）を起動せずに
/// - メニュー全項目の target が action selector に応答するか（`respondsToSelector`）
/// - AppKit 標準 `terminate:` が NSApplication に存在するか
/// - protocol 準拠メソッド（applicationDidFinishLaunching: 等）が ObjC 側に出ているか
/// - 履歴データソース（NSArrayDataSource 相当）が 5 行数えるか
/// - 表示文字列（⌥⌘U・記号表）が定数埋め込み→NSString→実部品往復で不変か（strcheck）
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

    // 2) AppKit 標準 terminate:（メニュー「終了」・情報タブボタンが叩く selector）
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

    // 3) protocol 準拠が ObjC runtime に出ているか（Kotlin override の selector 露出・
    //    対象は components の窓部品）
    for ((name, target) in listOf(
        "applicationDidFinishLaunching:" to (delegate as NSObject),
        "applicationWillTerminate:" to (delegate as NSObject),
        "windowShouldClose:" to (
            SettingsFormWindow(DemoSettingsTarget(DemoSettings())) as NSObject
            ),
    )) {
        val res = target.respondsToSelector(sel_registerName(name))
        DemoLog.line("selcheck $name = $res")
        ok = ok && res
    }

    // 4) 履歴データソース（NSArrayDataSource 相当: ダミー 5 行）
    val rows = HistoryPanel(DummyHistorySource()).selfTestRowCount()
    DemoLog.line("datacheck history rows = $rows (期待 5)")
    ok = ok && rows == 5L

    // 4b) 空データソースは 0 行（空状態表示に切り替わる前提）
    val emptyRows = HistoryPanel(
        object : app.konpeto.konpetools.ui.components.HistoryRowSource {
            override fun rowCount(): Int = 0
            override fun textAt(index: Int): String = ""
        },
    ).selfTestRowCount()
    DemoLog.line("datacheck history rows(empty) = $emptyRows (期待 0)")
    ok = ok && emptyRows == 0L

    // 5) 件数 clamp の全経路（下限・上限）
    val s = DemoSettings()
    val clampOk = s.clampCount(0) == 1L && s.clampCount(500) == 100L && s.clampCount(50) == 50L
    DemoLog.line("datacheck clampCount = $clampOk")
    ok = ok && clampOk

    // 4d) 選択受け口: 窓未構築の choose は no-op（クラッシュせず・onSelect 呼ばれず）
    var chosenText: String? = null
    val hp = HistoryPanel(DummyHistorySource())
    hp.onSelect = { chosenText = it }
    hp.choose(0L)
    val chooseNoopOk = chosenText == null
    DemoLog.line("datacheck choose(window未構築)=no-op = $chooseNoopOk")
    ok = ok && chooseNoopOk

    // 4e) 検索フィルタ（表示配列基準・Swift applyFilter と同じ期待値）:
    //     ダミー5件 → "2" で 1 件 → "zzz" で 0 件 → 大文字小文字無視で全件 → クリアで 5 件。
    //     窓なし（headless）でも setQuery→applyFilter 経路が壊れないことの検査を兼ねる。
    val hs = HistoryPanel(DummyHistorySource())
    hs.setQuery("2")
    val fHit = hs.displayedRowCount() == 1
    hs.setQuery("zzz")
    val fMiss = hs.displayedRowCount() == 0
    hs.setQuery("KOTLIN") // 小文字混在データの大文字検索 = 大小無視の実証
    val fCase = hs.displayedRowCount() == 5
    hs.setQuery("")
    val fClear = hs.displayedRowCount() == 5
    DemoLog.line(
        "datacheck search filter '2'→1=$fHit 'zzz'→0=$fMiss 'KOTLIN'→5=$fCase クリア→5=$fClear",
    )
    ok = ok && fHit && fMiss && fCase && fClear

    // 6) 表示文字列の符号化往復（実機反馈ラウンド 2・「⌥⌘U」→「で発U」の mojibake 再発検査）
    ok = checkStringEncoding() && ok

    // 7) MenuKit R7 検査: submenu 構造 / 矢印ファンクションキー keyEquivalent / ライブ行 hidden
    val menuOk = checkMenuR7(delegate)
    ok = ok && menuOk

    // 8) P2-V 検査: 自作アイコン（tileIcon/battery）/ KVC visible 焼込み read-back /
    //    クリック口付きライブ行。headless で生成できる形に留める（drawingHandler 版は
    //    生成時に描画しない）。*実際の見え* は gui-selftest + 実機目視（自己宣言範囲は正直記録）
    val menuVOk = checkMenuV(delegate)
    ok = ok && menuVOk

    // 9) R3 差分表是正検査（D-3 退避の対 / D-11 空白不採 / D-12 ⌦・␣）
    val r3Ok = checkR3Recording()
    ok = ok && r3Ok

    DemoLog.line("selftest: ${if (ok) "PASS" else "FAIL"}")
    return ok
}

/// R3 差分表是正の構造検査（headless・`--selftest`）。3 部:
///
/// **D-3（録音中のホットキー退避）**: 偽 [app.konpeto.konpetools.ui.components.HotKeyBackoff]
/// を注入し、`start()/stop()` の各経路で suspendAll/resumeAll が**必ず対**で走ることを
/// 呼び出し列そのもので示す。覆盖経路: ①通常開始/確定中止 ②二重 start 冪等
/// ③差し替え（旧録音が stop→resume、新録音が suspend）④二重 stop で resume 二重走査なし
/// ⑤`cancelActiveRecording()`（窓 closure と同じ経路）⑥Esc（processKey）—
/// exception 経路は「stop が onChange/onCancel より前」の構造で保証（正と同順・コメント参照）。
/// **D-11**: 空白系（Tab/改行/スペース）は修飾キーがあっても不採・かつ確定で recording が
/// 終わらない（正 guard → return nil 1:1）。**D-12**: keySymbol の ⌦(U+2326)/␣(U+2423)。
private fun checkR3Recording(): Boolean {
    var ok = true
    val calls = mutableListOf<String>()
    val backoff = object : app.konpeto.konpetools.ui.components.HotKeyBackoff {
        override fun suspendAll() { calls += "S" }
        override fun resumeAll() { calls += "R" }
    }
    val saved = KeyRecorder.backoff
    KeyRecorder.backoff = backoff
    try {
        val mk: () -> KeyRecorder = {
            KeyRecorder(NSButton(), onChange = { _, _, _ -> }, onCancel = {})
        }
        // ① 通常対 + ② 二重 start 冪等
        val r1 = mk()
        r1.start()
        r1.start() // 冪等（二重 suspend しない）
        val a1 = calls.size == 1 && r1.isRecording
        r1.stop()
        val a2 = calls == listOf("S", "R") && !r1.isRecording
        // ④ 二重 stop（resume 二重走査なし）
        r1.stop()
        val a3 = calls == listOf("S", "R")
        // ③ 差し替え: r2.start が r1 を stop（R）→ suspend（S）
        r1.start() // S R S
        val r2 = mk()
        r2.start() // r1 stop→R、r2 suspend→S
        val a4 = calls == listOf("S", "R", "S", "R", "S") && r2.isRecording && !r1.isRecording
        // ⑤ 窓 closure 相当（cancelActiveRecording）+ 空スロットで無音
        KeyRecorder.cancelActiveRecording() // R
        KeyRecorder.cancelActiveRecording() // 対なし（active なし）
        val a5 = calls == listOf("S", "R", "S", "R", "S", "R")
        // ⑥ Esc 経路（processKey 直叩き・onCancel は発火するが recording は終わる）
        var cancels = 0
        val r3 = KeyRecorder(NSButton(), onChange = { _, _, _ -> }, onCancel = { cancels++ })
        r3.start()
        r3.processKey(53L, 0uL, null) // Esc
        val a6 = cancels == 1 && !r3.isRecording &&
            calls.count { it == "S" } == calls.count { it == "R" }

        // D-11: 空白系は不採（確定しない・録音は継続）+ 修飾なし単発も不採。
        var changes = 0
        val r4 = KeyRecorder(NSButton(), onChange = { _, _, _ -> changes++ }, onCancel = {})
        val cmd = platform.AppKit.NSEventModifierFlagCommand
        r4.start()
        val wTab = r4.processKey(48L, cmd, "\u0009") && r4.isRecording // Tab 消費・不採
        val wCR = r4.processKey(36L, cmd, "\u000D") && r4.isRecording // Return 消費・不採
        val wSP = r4.processKey(49L, cmd, "\u0020") && r4.isRecording // Space 消費・不採
        val wNoMod = r4.processKey(20L, 0uL, "u") && r4.isRecording // 修飾なし消費・不採
        val wAccept = r4.processKey(34L, cmd, "u") && !r4.isRecording // ⌘U 採る・録音終了
        val a7 = wTab && wCR && wSP && wNoMod && wAccept && changes == 1

        // D-12: ⌦/␣ 追加（正 ShortcutRecorder.keySymbol と一字一致・\u エスケープ往復）
        val d12 = KeySymbols.keySymbol('\uF728') == "\u2326" && // ⌦
            KeySymbols.keySymbol(' ') == "\u2423" && // ␣
            (KeySymbols.displayString(cmd, '\uF728') as Any as platform.Foundation.NSString)
                .length.toLong() == 2L // ⌘⌦ が NSString 往復で 2 unit（mojibake でない）
        val d12Utf8 = ("\u2326\u2423").encodeToByteArray()
            .joinToString(" ") { (it.toInt() and 0xff).toString(16) }

        ok = a1 && a2 && a3 && a4 && a5 && a6 && a7 && d12
        DemoLog.line(
            "r3 d3 退避の対 通常対=$a2 二重start冪等=$a1 二重stop無走査=$a3 " +
                "差し替え対=$a4 closure対=$a5 Esc対=$a6 calls=$calls = ${a1 && a2 && a3 && a4 && a5 && a6}",
        )
        DemoLog.line(
            "r3 d11 空白不採 Tab=$wTab CR=$wCR SP=$wSP 修飾なし=$wNoMod 採る=$wAccept " +
                "onChange=${changes}(期待1) = $a7",
        )
        DemoLog.line(
            "r3 d12 keySymbol ⌦=${codePoints(KeySymbols.keySymbol('\uF728'))} " +
                "␣=${codePoints(KeySymbols.keySymbol(' '))} utf8=[$d12Utf8](期待 e2 8c a6 e2 90 a3) = $d12",
        )
    } finally {
        KeyRecorder.backoff = saved // 検査の注入を残さない（製品結線は SettingsModule が登録）
    }
    return ok
}

/// R7 メニュー検査（headless と `--gui-selftest` で共用・R8 で矢印マッピング訂正）。
/// 生 GUI 不要の構造検査 3 項:
/// a) `MenuSubmenu`（「タイルデモ…」）が実 NSMenu として items=3 + 親項目に SF Symbol アイコン、
/// b) 矢印 keyEquivalent: **Apple 正式マッピング ↑=U+F700 / ↓=U+F701 / ←=U+F702 / →=U+F703**
///    （R8 訂正。当初 F702〜F705 並べで → が F1 表示になった実機反馈うけ）が NSMenuItem の
///    生文字列として不変（codepoint 検証・mojibake チェーン非依存）。mask=⌘。
///    **表示（⌘← グリフ）は AppKit の描画仕事**なので実機目視（自己宣言できるのは
///    「生値が不変に渡っている」まで・正直記録）
/// c) `MenuLiveEntry` の空→hidden 切替（Swift battery visible=false 相当）。
internal fun checkMenuR7(delegate: DemoDelegate): Boolean {
    val menu = delegate.buildStatusMenu()
    var ok = true

    // a) submenu 構造（id で child を引いて親 item を特定・「その他…」相当の入れ子）
    var tileParent: NSMenuItem? = null
    var tileSub: NSMenu? = null
    for (i in 0L until menu.numberOfItems) {
        val it = menu.itemAtIndex(i) ?: continue
        val sub = it.submenu ?: continue
        val hasChild = (0L until sub.numberOfItems).any { j ->
            (sub.itemAtIndex(j)?.representedObject as? String) == "tile-demo-left"
        }
        if (hasChild) {
            tileParent = it
            tileSub = sub
            break
        }
    }
    val n = tileSub?.numberOfItems?.toLong() ?: -1L
    val structOk = tileParent != null && n == 3L && tileParent!!.image != null
    DemoLog.line(
        "menucheck submenu title='${tileParent?.title}' items=$n(期待3) 親アイコン=${tileParent?.image != null} = $structOk",
    )
    ok = ok && structOk

    // b) 矢印 keyEquivalent（R8 訂正: Apple 正式マッピング ↑=F700/↓=F701/←=F702/→=F703 の
    // 実コードポイント照合。item 実値 ←→ + 定数 ↑。生値不変 + mask + アイコン）
    fun subItem(id: String) = tileSub?.let { s ->
        (0L until s.numberOfItems).mapNotNull { s.itemAtIndex(it) }
            .firstOrNull { (it.representedObject as? String) == id }
    }
    val cmdMask = platform.AppKit.NSEventModifierFlagCommand
    val left = subItem("tile-demo-left")
    val right = subItem("tile-demo-right")
    val up = subItem("tile-demo-max")
    val ke = left?.keyEquivalent ?: ""
    val cps = codePoints(ke)
    val cpsRight = codePoints(right?.keyEquivalent ?: "")
    val cpsUp = codePoints(up?.keyEquivalent ?: "")
    val upConst = codePoints(ArrowKeys.UP)
    val maskOk = (left?.keyEquivalentModifierMask ?: 0uL) == cmdMask &&
        (right?.keyEquivalentModifierMask ?: 0uL) == cmdMask &&
        (up?.keyEquivalentModifierMask ?: 0uL) == cmdMask
    val arrowOk = cps == "f702" && cpsRight == "f703" && cpsUp == "f700" && upConst == "f700" &&
        ke.length == 1 && maskOk && left?.image != null
    DemoLog.line(
        "menucheck arrow keyEquivalent ←=[$cps](期待 f702) →=[$cpsRight](期待 f703) ↑=[$cpsUp] 定数↑=[$upConst](期待 f700) len=${ke.length} mask⌘=$maskOk 子アイコン=${left?.image != null} = $arrowOk",
    )
    ok = ok && arrowOk

    // c) ライブ行: 空→hidden、非空→表示（menuNeedsUpdate = メニュー開直前と同一経路）
    val batt = (0L until menu.numberOfItems).mapNotNull { menu.itemAtIndex(it) }
        .firstOrNull { (it.representedObject as? String) == "battery-demo" }
    val ctrl = menu.delegate as? MenuController
    delegate.demoBatteryVisible = false
    ctrl?.menuNeedsUpdate(menu)
    val hiddenEmpty = batt?.isHidden() == true
    delegate.demoBatteryVisible = true
    ctrl?.menuNeedsUpdate(menu)
    val shownAgain = batt?.isHidden() == false && batt.title?.contains("バッテリー") == true
    val liveOk = ctrl != null && batt != null && hiddenEmpty && shownAgain
    DemoLog.line("menucheck liveRow 空→hidden=$hiddenEmpty 非空→表示=$shownAgain = $liveOk")
    ok = ok && liveOk
    return ok
}

/// P2-V メニュー/アイコン検査（headless と `--gui-selftest` で共用）。3 項:
/// a) **自作アイコン生成**: [TileIcons]/[BatteryIcon] は lazy drawingHandler 版なので
///    描画コンテキスト無しで生成できる。非 null・template・キャンバスサイズ（22×15 /
///    34(+10)×20）と格子割り対応（半分2列・4隅2×2・最大化1×1・2/3 系3列）を検証。
///    **実ピクセルの見えは実機目視**（headless では rasterize しない）。
/// b) **KVC visible 焼込み read-back**: image 口経由で `preferredImageVisibility=1` が
///    NSMenuItem に届いているか（NSInvocation 発火 → KVC `valueForKey:` 読み戻し）。
///    setter を持たない旧 OS では焼込み不要なので n/a=true（正直ログに分岐を出す）。
/// c) **クリック口付きライブ行**: `action 発火 → Kotlin コールバック到達 → 状態反転 →
///    menuNeedsUpdate 再評価でタイトル追従`（司会結線要件・貼付権限行相当）。
internal fun checkMenuV(delegate: DemoDelegate): Boolean {
    val menu = delegate.buildStatusMenu()
    var ok = true

    // a) 自作アイコン構造（生成だけ・描画は lazy）
    val tile = TileIcons.tileIcon(Tile.LEFT_TWO_THIRDS)
    val tSize = tile.size.useContents { Pair(width, height) }
    val gridOk = TileIcons.tileGrid(Tile.LEFT_HALF) == (2 to 1) &&
        TileIcons.tileGrid(Tile.TOP_LEFT) == (2 to 2) &&
        TileIcons.tileGrid(Tile.MAXIMIZED) == (1 to 1) &&
        TileIcons.tileGrid(Tile.LEFT_TWO_THIRDS) == (3 to 1)
    val tileOk = tile.template && tSize.first == TileIcons.WIDTH && tSize.second == TileIcons.HEIGHT && gridOk
    DemoLog.line(
        "menuV tileIcon 22x15=${tSize.first}x${tSize.second} template=${tile.template} " +
            "格子(半分2/隅2x2/max1x1/2of3=3col)=$gridOk = $tileOk",
    )
    ok = ok && tileOk

    val battCharging = BatteryIcon.icon(87, isCharging = true)
    val cSize = battCharging.size.useContents { Pair(width, height) }
    val battIdle = BatteryIcon.icon(null, isCharging = false)
    val iSize = battIdle.size.useContents { Pair(width, height) }
    val battOk = battCharging.template && battIdle.template &&
        cSize == Pair(BatteryIcon.BASE_WIDTH + BatteryIcon.BOLT_ZONE, BatteryIcon.HEIGHT) &&
        iSize == Pair(BatteryIcon.BASE_WIDTH, BatteryIcon.HEIGHT)
    DemoLog.line(
        "menuV batteryIcon 充電=${cSize.first}x${cSize.second}(期待44x20) 非充電=${iSize.first}x${iSize.second}(期待34x20) " +
            "template=${battCharging.template}/${battIdle.template} = $battOk",
    )
    ok = ok && battOk

    // b) KVC visible 焼込み read-back（image 口で組み立てた項目・「タイルデモ…」子）
    var tileChild: NSMenuItem? = null
    for (i in 0L until menu.numberOfItems) {
        val sub = menu.itemAtIndex(i)?.submenu ?: continue
        for (j in 0L until sub.numberOfItems) {
            val it = sub.itemAtIndex(j) ?: continue
            if ((it.representedObject as? String) == "tile-demo-left") tileChild = it
        }
    }
    val supported = MenuImageVisibility.supported
    val readBack = tileChild?.let { MenuImageVisibility.readBack(it) }
    val kvcOk = (supported && tileChild != null && readBack == 1L) || (!supported && tileChild != null)
    DemoLog.line(
        "menuV kvc supported=$supported readBack=$readBack(期待1・setter無しOSはn/a) " +
            "item画像=${tileChild?.image != null} = $kvcOk",
    )
    ok = ok && kvcOk

    // c) クリック口付きライブ行: 発火 → 反転 → 再評価タイトル追従 → 原状復帰
    val perm = (0L until menu.numberOfItems).mapNotNull { menu.itemAtIndex(it) }
        .firstOrNull { (it.representedObject as? String) == "permission-demo" }
    val hasAction = perm?.action != null
    val before = delegate.demoPermissionGranted
    var invoked = false
    if (perm != null && perm.action != null) {
        // trampoline は id 返り（@@:@）。performSelector は object 返り前提なので安全
        //（void 返り performSelector の SIGSEGV 教訓 §5-3 とは別枠・TargetAction 参照）
        (perm.target as? NSObject)?.performSelector(perm.action!!, withObject = perm)
        invoked = delegate.demoPermissionGranted != before
    }
    (menu.delegate as? MenuController)?.menuNeedsUpdate(menu)
    val wantText = if (delegate.demoPermissionGranted) "許可済" else "未許可"
    val titleOk = perm?.title?.contains(wantText) == true
    // 検査で反転した状態は戻す（デモ初期値への汚染を残さない）
    if (invoked && perm?.action != null) {
        (perm.target as? NSObject)?.performSelector(perm.action!!, withObject = perm)
    }
    val liveClickOk = perm != null && hasAction && invoked && titleOk &&
        delegate.demoPermissionGranted == before
    DemoLog.line(
        "menuV liveClick action付与=$hasAction 発火→反転=$invoked 再評価タイトル'$wantText'=$titleOk " +
            "原状復帰=${delegate.demoPermissionGranted == before} = $liveClickOk",
    )
    ok = ok && liveClickOk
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

/// codepoint 一覧（16 進・空白区切り）。ログ上で mojibake を文字でなく数値で確定する。
private fun codePoints(s: String): String = s.map { it.code.toString(16) }.joinToString(" ")

/// 表示文字列（⌥⌘U・記号表）の **定数埋め込み → NSString → AppKit 実部品** の
/// 全往復が不変であることを codepoint 付きで機械検証する（ラウンド 2 の再発検査）。
/// 期待 codepoint: ⌥=2325 / ⌘=2318 / U=55。壊れる層がどこかをログで確定できる。
private fun checkStringEncoding(): Boolean {
    var ok = true

    // a) ソースリテラル vs `\u` エスケープ。ここで不一致ならソース読み込み
    //    （コンパイル時の定数埋め込み）段階で壊れている → 表示はエスケープ構築に統一済み。
    val literal = "⌥⌘U" // ソース生リテラル（コンパイル時に UTF-8 バイトとして埋め込まれる経路）
    val escaped = "\u2325\u2318U" // エスケープ表記（ソース符号化と無関係な基準値）
    val expected = "2325 2318 55"
    val literalOk = codePoints(literal) == expected && literal == escaped
    DemoLog.line("strcheck 定数埋め込み literal=[${codePoints(literal)}] escaped=[${codePoints(escaped)}] 期待[$expected] = $literalOk")
    ok = ok && literalOk

    // 実表示に使う定数（デモ既定・components の記号表）の実体も同じ基準で見る
    val display = DemoSettings().recordedShortcut
    val symbols = KeySymbols.modifierSymbols.joinToString("") { it.first }
    val displayOk = codePoints(display) == expected
    val symbolsOk = codePoints(symbols) == "2303 2325 21e7 2318"
    DemoLog.line("strcheck 実定数 recordedShortcut=[${codePoints(display)}]=$displayOk symbols=[${codePoints(symbols)}]=$symbolsOk")
    ok = ok && displayOk && symbolsOk

    // b) NSString 往復: K/N は String を `Any`（= ObjC の id）へ入れる瞬間に NSString 化する。
    //    この明示 cast は title setter 等と同一のブリッジ経路。UTF-16 長（3 unit）を検証し、
    //    バイト列は Kotlin stdlib の UTF-8 エンコードで確認する。
    //    （NSString.dataUsingEncoding はこの platform klib でレシーバに付いていないため、
    //    NSString 側のバイト検証は c) の部品往復＝NSString 読み戻しで担保する）
    val ns = (display as Any) as platform.Foundation.NSString
    val nsLenOk = ns.length.toLong() == 3L
    val kotlinUtf8 = display.encodeToByteArray().joinToString(" ") { (it.toInt() and 0xff).toString(16) }
    val utf8Ok = kotlinUtf8 == "e2 8c a5 e2 8c 98 55"
    DemoLog.line("strcheck NSString length=${ns.length} kotlinUtf8=[$kotlinUtf8] 期待[e2 8c a5 e2 8c 98 55] = ${nsLenOk && utf8Ok}")
    ok = ok && nsLenOk && utf8Ok

    // c) 実部品往復（実機で壊れて見えたのは録音ボタンの title。同じ部品・同じ setter を通す）
    val label = NSTextField.labelWithString(display)
    val btn = NSButton.buttonWithTitle(title = display, target = null, action = null)
    val mi = NSMenuItem(title = display, action = null, keyEquivalent = "")
    val recButton = NSButton()
    val rec = KeyRecorder(recButton, onChange = { _, _, _ -> }, onCancel = {})
    rec.display = display // 実際の表示経路（button.title への setter）を通す
    val labelOk = label.stringValue == display
    val btnOk = btn.title == display
    val miOk = mi.title == display
    val recOk = recButton.title == display
    DemoLog.line(
        "strcheck 部品往復 label=${codePoints(label.stringValue ?: "")}=$labelOk " +
            "button=${codePoints(btn.title ?: "")}=$btnOk menuItem=${codePoints(mi.title ?: "")}=$miOk " +
            "recorder=${codePoints(recButton.title ?: "")}=$recOk",
    )
    ok = ok && labelOk && btnOk && miOk && recOk
    return ok
}
