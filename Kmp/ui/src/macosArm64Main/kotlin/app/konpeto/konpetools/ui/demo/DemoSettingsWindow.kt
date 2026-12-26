@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import kotlinx.cinterop.cValue
import kotlinx.cinterop.useContents
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.darwin.NSObject
import platform.Foundation.NSRange

/// 設定ウィンドウのデモ（Swift 側 SettingsWindow の K/N 版・P1-C）。
///
/// 構成は手本に従い **NSTabView 2 タブ + NSGridView の行ぞろえフォーム**:
/// - タブ「一般」: 件数上限（NSTextField + NSStepper）/ ショートカット録音（LocalKeyRecorder）
///   / ログイン時起動（NSButton checkbox）/ 状態行ラベル
/// - タブ「情報」: デモ識別の版数表示 + 「デモを終了」ボタン（terminate: へ直結）
///
/// 値は変更即反映・OK ボタンなし（Swift 側と同じ設計）。P1 は :core 非依存なので
/// 保存先は [DemoSettings]（ダミーモデル）。
///
/// ## レイアウト再建（実機反馈ラウンド 2）
/// 初版は「tab 見出しだけ上部に浮き、フォームが窓下部へ散らばる」崩れが出た。原因は
/// 1. NSGridView を `addSubview` 後に **frame 尺寸を一度も与えなかった**（0 尺寸の grid の
///    子 view は tab view の描画領域外へ零れ出る — AppKit は既定でクリップしない）
/// 2. 行ごとに列数が違った（4,3,1,1）。NSGridView の列幅は列内最長セルに引きずられ、
///    ラベル（「ログイン時に起動 (ダ…」）が truncation した
/// 対策として **全行 4 列に統一**（空セルは NSView ス페이サ）し、長いラベル行は
/// `mergeCellsInRow` で全列結合。grid 本体は **Auto Layout で tab 内左上に固定**する
/// （NSGridView は intrinsic size を持つので manual frame 不要・リサイズにも追従する）。
///
/// ## selector 注意（K/N interop の陷阱・P1-REPORT に記録）
/// target-action で呼ばれるメソッドは ObjC 側へ出た **selector 文字列**で解決される。
/// K/N ではカスタムメソッドが ObjC runtime へ自動露出しないため、自前 action は
/// [installTargetAction]（runtime に `class_addMethod`）で結び、selector 名は生成箇所に
/// 1 回だけ書く。`--selftest` で `respondsToSelector` の実在確認をさせる
/// （ビルドでは検出できない事故の保険）。
internal class DemoSettingsWindow(private val settings: DemoSettings) :
    NSObject(), NSWindowDelegateProtocol {

    private var window: NSWindow? = null

    // --- 部品（配置の意味は build() 側のコメント参照） ---
    private var countField: NSTextField? = null
    private var stepper: NSStepper? = null
    private var autostartCheck: NSButton? = null
    private var statusLabel: NSTextField? = null
    private var recorder: LocalKeyRecorder? = null
    // レイアウト検証（--gui-selftest）とタイトル読み戻し用保持
    private var tabView: NSTabView? = null
    private var formGrid: NSGridView? = null
    private var recButton: NSButton? = null

    /// 現在表示中なら閉じる、無ければ開いて前面化（メニュー「設定窓を開閉」共用）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) w.orderOut(null) else show(w)
    }

    /// キーウィンドウなら閉じる（Esc ハンドラから。他所がキーのときは何もしない）。
    fun closeIfKey() {
        val w = window ?: return
        if (NSApplication.sharedApplication.keyWindow == w) w.performClose(null)
    }

    /// 検証用: 窓が今表示中か（`--gui-selftest` から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// 検証用（`--gui-selftest`・ラウンド 2 崩れの機械検査）:
    /// 強制レイアウト後に「フォーム（grid）が tab view のコンテンツ領域に収まっているか」
    /// と「録音ボタン表示が設定値（⌥⌘U）から不変か」を数値で返す。
    /// 崩れは「grid が tab 領域から脱出して窓下部へ零れる」症状だったので、
    /// 座標系を窓（contentView）基準へ統一して包含判定する。
    fun selfTestReport(): String {
        val w = window ?: return "settings: window 未構築"
        w.contentView?.layoutSubtreeIfNeeded() // 制約 → frame 反映を済ませてから読む
        val tv = tabView ?: return "settings: tabView 未構築"
        val grid = formGrid ?: return "settings: grid 未構築"
        val g = grid.convertRect(grid.bounds, toView = null) // 窓基準
        val c = tv.convertRect(tv.contentRect(), toView = null) // 同じく窓基準
        val gx = g.useContents { origin.x }
        val gy = g.useContents { origin.y }
        val gw = g.useContents { size.width }
        val gh = g.useContents { size.height }
        val cx = c.useContents { origin.x }
        val cy = c.useContents { origin.y }
        val cw = c.useContents { size.width }
        val ch = c.useContents { size.height }
        val inside = gw > 200.0 && gh > 40.0 &&
            gx >= cx - 1.0 && gy >= cy - 1.0 &&
            gx + gw <= cx + cw + 1.0 && gy + gh <= cy + ch + 1.0
        // ラウンド 3 検査: tabView がコンテンツ領域（タイトルバー下）に収まるか。
        // 非 flipped なので上端は maxY。判定 = `frame.maxY ≤ bounds.height` かつ
        // 上余白（bounds.height - maxY）≥ 8px。タイトルバーへ食い込んだら tabClip=true。
        val contentH = w.contentView?.bounds?.useContents { size.height } ?: 0.0
        val tvY = tv.frame.useContents { origin.y }
        val tvH = tv.frame.useContents { size.height }
        val tvMaxY = tvY + tvH
        val tabTopGap = contentH - tvMaxY
        val tabClip = tvMaxY > contentH + 0.5 || tabTopGap < 8.0 - 0.5
        val title = recButton?.title ?: ""
        val cps = title.map { it.code.toString(16) }.joinToString(" ")
        val unchanged = title == settings.recordedShortcut
        return "form ${gw.toInt()}x${gh.toInt()} at(${gx.toInt()},${gy.toInt()}) " +
            "tabContent ${cw.toInt()}x${ch.toInt()} at(${cx.toInt()},${cy.toInt()}) " +
            "formInsideTab=$inside tabClip=$tabClip tab上余白=${tabTopGap.toInt()}px " +
            "tabViewFrame y=${tvY.toInt()} h=${tvH.toInt()} contentH=${contentH.toInt()} " +
            "録音ボタン='$title' cps=[$cps] 表示不変=$unchanged"
    }

    private fun show(w: NSWindow) {
        refreshFromSettings()
        w.center()
        NSApplication.sharedApplication.activateIgnoringOtherApps(true)
        w.makeKeyAndOrderFront(null)
    }

    /// 赤ボタンで閉じるときも録音中なら中止する（張りっぱなし monitor の取り残し防止・
    /// Swift 側 windowShouldClose と同じ理由）。
    override fun windowShouldClose(sender: NSWindow): Boolean {
        recorder?.stop()
        return true
    }

    // MARK: - 組み立て

    private fun build(): NSWindow {
        // titled + closable の通常窓（設定はフォーカスして打ち込むもの。履歴窓と違う理由も
        // 手本 SettingsWindow.swift と同じ）。
        val w = NSWindow(
            contentRect = CGRectMake(0.0, 0.0, 460.0, 300.0),
            styleMask = (NSWindowStyleMaskTitled.toULong() or NSWindowStyleMaskClosable.toULong()
                or NSWindowStyleMaskMiniaturizable.toULong()),
            backing = NSBackingStoreBuffered,
            defer = false,
        )
        w.title = "KonpeTools Kotlin/Native UI デモ 設定"
        w.setReleasedWhenClosed(false) // 閉じてもインスタンス保持（開閉再入でクラッシュ防止）
        w.delegate = this

        // --- タブ 1「一般」: NSGridView で列ぞろえ（行ぞろえフォーム） ---
        // 自前 action はすべて installTargetAction（runtime に class_addMethod して trampoline
        // 経由で Kotlin メソッドを呼ぶ・ObjCTargetAction.kt 参照）。selector 名はここだけに書く。

        // 行ぞろえフォーム（4 列固定・ラウンド 2）。列の役割:
        //   col0=ラベル / col1=主コントロール / col2=副コントロール / col3=余白（空セル）
        // 件数: ラベル + 数値フィールド + stepper
        val countLabel = NSTextField.labelWithString("履歴の件数上限:")
        val field = NSTextField().apply {
            alignment = NSTextAlignmentRight
            // grid 内は Auto Layout 管理。フィールドは intrinsic width を持たないので
            // 幅制約を明示する（無いと 0 幅〜可変幅になりフォーカスリングが伸びて見えた）。
            translatesAutoresizingMaskIntoConstraints = false
            widthAnchor.constraintEqualToConstant(56.0).active = true
            target = this@DemoSettingsWindow
            action = installTargetAction(this@DemoSettingsWindow, "demoCountFieldChanged:") {
                demoCountFieldChanged(it)
            } // Enter / フォーカスアウトで発火
        }
        val step = NSStepper().apply {
            minValue = 1.0
            maxValue = 100.0
            increment = 1.0
            target = this@DemoSettingsWindow
            action = installTargetAction(this@DemoSettingsWindow, "demoStepperChanged:") {
                demoStepperChanged(it)
            }
        }
        // ショートカット: ラベル + 録音ボタン + 既定に戻すボタン
        val shortcutLabel = NSTextField.labelWithString("ショートカット:")
        // 角丸 push ボタンは `+buttonWithTitle:target:action:`（K/N 名 `buttonWithTitle(...)`・
        // 先頭 selector 部が関数名になり残り部が引数名になる）。
        val recBtn = NSButton.buttonWithTitle(
            title = "ショートカットを記録",
            target = this@DemoSettingsWindow,
            action = installTargetAction(this@DemoSettingsWindow, "demoRecorderClicked:") {
                demoRecorderClicked(it)
            },
        )
        recBtn.bezelStyle = NSBezelStyleRounded
        val resetBtn = NSButton.buttonWithTitle(
            title = "既定に戻す",
            target = this@DemoSettingsWindow,
            // sender.identifier で項目を引く
            action = installTargetAction(this@DemoSettingsWindow, "demoResetShortcut:") {
                demoResetShortcut(it)
            },
        )
        resetBtn.bezelStyle = NSBezelStyleRounded
        resetBtn.identifier = RESET_ID
        // チェックボックスは Swift 側と同じ `+buttonWithCheckboxWithTitle:target:action:`。
        // K/N 名は `checkboxWithTitle(...)`。全列マージ行に置くので文言は短縮しない。
        val check = NSButton.checkboxWithTitle(
            title = "ログイン時に起動（ダミー・ファイルは書きません）",
            target = this@DemoSettingsWindow,
            action = installTargetAction(this@DemoSettingsWindow, "demoAutostartToggled:") {
                demoAutostartToggled(it)
            },
        )
        // 状態行: 操作ごとに結果を書く情報行（同样全列マージで truncation させない）
        val status = NSTextField.labelWithString("")
        status.font = NSFont.systemFontOfSize(11.0)
        status.textColor = NSColor.secondaryLabelColor

        // grid 本体: 全行きっちり 4 列（列数不一致が列幅の連動崩れを生む・ラウンド 2 の主因）。
        // 空セルは 0 サイズ NSView のス페이サ。
        val grid = NSGridView()
        grid.addRowWithViews(listOf(countLabel, field, step, NSView()))
        grid.addRowWithViews(listOf(shortcutLabel, recBtn, resetBtn, NSView()))
        grid.addRowWithViews(listOf(check, NSView(), NSView(), NSView()))
        grid.addRowWithViews(listOf(status, NSView(), NSView(), NSView()))
        // 長いラベルの行（checkbox=2 行目・状態=3 行目）は全列結合 → ラベル列幅に縛られず
        // 「ダ…」の truncation が出ない。
        // 実 API は `mergeCellsInHorizontalRange:verticalRange:`（NSGridView.h 実測。
        // 巷の mergeCellsInRow:fromColumnIndex: はこの SDK に存在しない）。
        // hRange=列の範囲・vRange=行の範囲（location/length）。
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL }, // 全 4 列
            cValue<NSRange> { location = 2uL; length = 1uL }, // 2 行目（checkbox）
        )
        grid.mergeCellsInHorizontalRange(
            cValue<NSRange> { location = 0uL; length = 4uL },
            cValue<NSRange> { location = 3uL; length = 1uL }, // 3 行目（状態行）
        )
        grid.rowSpacing = 10.0
        grid.columnSpacing = 8.0
        // ラベル列（col0）だけ幅を揃えて「行ぞろえ」に見えるようにする
        // （Swift 側 column(at: 0).width と同じ意図）。コントロール列は自動幅。
        grid.columnAtIndex(0L).width = 150.0

        val generalTab = NSView(frame = CGRectMake(0.0, 0.0, 420.0, 240.0))
        generalTab.addSubview(grid)
        // grid は Auto Layout で tab 内左上に固定。NSGridView は intrinsic size を持つので
        // 幅・高さは自動計算される — manual frame（0 尺寸で addSubview）が崩れの直接原因だった。
        grid.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activateConstraints(
            listOf(
                grid.leadingAnchor.constraintEqualToAnchor(generalTab.leadingAnchor, constant = 20.0),
                grid.topAnchor.constraintEqualToAnchor(generalTab.topAnchor, constant = 16.0),
            ),
        )

        // --- タブ 2「情報」: デモ識別 + 終了ボタン ---
        // 複数行は `+wrappingLabelWithString:`（labelWithString は折返ししない）
        val aboutLabel = NSTextField.wrappingLabelWithString(
            "KonpeTools Kotlin/Native UI デモ（P1-C)\n" +
                "bundle id: app.konpeto.konpetools.ui.demo\n" +
                "AppKit interop 検証用。本番 app.konpeto.konpetools とは別 ID（TCC 保護）",
        )
        val quitButton = NSButton.buttonWithTitle(
            title = "デモを終了",
            // 終了は AppKit 既定の terminate: へ直結（自前 selector を経由しない）。
            // selector: "terminate:" target = NSApplication
            target = NSApplication.sharedApplication,
            action = TERMINATE_SEL,
        )
        quitButton.bezelStyle = NSBezelStyleRounded
        val aboutTab = NSView(frame = CGRectMake(0.0, 0.0, 420.0, 240.0))
        aboutTab.addSubview(aboutLabel)
        aboutTab.addSubview(quitButton)
        // 情報タブも同じく Auto Layout（ラベル左上・その下に終了ボタン）。
        // manual frame だと tab コンテンツ高と無関係に置かれて位置がズレる。
        aboutLabel.translatesAutoresizingMaskIntoConstraints = false
        quitButton.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activateConstraints(
            listOf(
                aboutLabel.leadingAnchor.constraintEqualToAnchor(aboutTab.leadingAnchor, constant = 20.0),
                aboutLabel.topAnchor.constraintEqualToAnchor(aboutTab.topAnchor, constant = 16.0),
                quitButton.leadingAnchor.constraintEqualToAnchor(aboutTab.leadingAnchor, constant = 20.0),
                quitButton.topAnchor.constraintEqualToAnchor(aboutLabel.bottomAnchor, constant = 14.0),
            ),
        )

        // --- NSTabView 本体（2 タブ）---
        // 載せ方（frame + springs）の理由は下の contentView 配置コメント参照（ラウンド 3）。
        val tabView = NSTabView()
        val generalItem = NSTabViewItem(identifier = "general")
        generalItem.label = "一般"
        generalItem.view = generalTab
        val aboutItem = NSTabViewItem(identifier = "about")
        aboutItem.label = "情報"
        aboutItem.view = aboutTab
        tabView.addTabViewItem(generalItem)
        tabView.addTabViewItem(aboutItem)

        val content = NSView(frame = CGRectMake(0.0, 0.0, 460.0, 300.0))
        // tabView の載せ方（ラウンド 3 最終形）: **frame + springs & struts**。
        // 経緯: ラウンド 2 の Auto Layout 四周アンカーは「top 定数 -10 = 10px 上はみ出し」
        // （符号取り違え）を直し、12/12 にしたが、実測は上 6px/下 2px のまま残った。
        // 制約ダンプの結論 — 4 本とも active なのに解がズレる。原因は
        // **NSTabView は isFlipped=true**（content=false）で、非 flipped 親と flip 子の間で
        // top/bottom 定数の解釈が特殊になるため（自前 constraint は全通、tab 内部の
        // NSAutoresizingMaskLayoutConstraint（tab strip minY 等）と合成された結果が
        // 6/2 になる）。手本 Sources/SettingsWindow.swift も tab を flipped の文書ビューへ
        // 入れており、平坦な NSView + Auto Layout は正攻法ではない。
        // 窓は non-resizable なので frame 計算で完全決定できる:
        //   上余白 12 = contentH(300) - origin.y(12) - height(276) — タイトルバー下から確定値。
        tabView.frame = CGRectMake(10.0, 12.0, 440.0, 276.0)
        tabView.autoresizingMask = (NSViewWidthSizable.toULong() or NSViewHeightSizable.toULong())
        content.addSubview(tabView)
        w.contentView = content

        // 初期フォーカス: 既定だと件数フィールドが選択状態で開き、青いフォーカスリングが
        // 全選択で伸びて「列が崩れた」ように見えた（ラウンド 2 指摘）。
        // 録音ボタンを initialFirstResponder にしてフィールドの自動フォーカスを止める。
        w.initialFirstResponder = recBtn

        // 部品参照の保持（refresh・録音部品結線・検証用）
        countField = field
        stepper = step
        autostartCheck = check
        statusLabel = status
        this.tabView = tabView
        formGrid = grid
        recButton = recBtn
        // 録音部品: ボタンの target-action（demoRecorderClicked…）から起動する。
        // 単一スロット = この窓に 1 台（kb-hotkey-recorder「録音は同時 1 本」）。
        recorder = LocalKeyRecorder(
            button = recBtn,
            onChange = { keyCode, mods, display ->
                settings.recordedShortcut = display
                statusLabel?.stringValue =
                    "記録完了 keyCode=$keyCode flags=$mods → $display（ダミー保存）"
            },
            onCancel = { statusLabel?.stringValue = "録音を中止しました" },
        )
        return w
    }

    /// 現在の（ダミー）設定をフォームへ写す。開くたび同期（Swift 側 refreshFromSettings 相当）。
    private fun refreshFromSettings() {
        countField?.integerValue = settings.maxHistoryCount
        stepper?.integerValue = settings.maxHistoryCount
        autostartCheck?.state =
            if (settings.autostartEnabled) NSControlStateValueOn else NSControlStateValueOff
        recorder?.display = settings.recordedShortcut
    }

    // MARK: - アクション（installTargetAction 経由で呼ばれる口）

    /// 件数フィールド Enter / フォーカスアウト。selector: `demoCountFieldChanged…`
    fun demoCountFieldChanged(sender: Any?) {
        val raw = countField?.integerValue ?: return
        val value = settings.clampCount(raw)
        settings.maxHistoryCount = value
        refreshFromSettings()
        statusLabel?.stringValue = "件数上限: $value に設定（ダミー保存）"
    }

    /// stepper 上下。selector: `demoStepperChanged…`
    fun demoStepperChanged(sender: Any?) {
        countField?.integerValue = stepper?.integerValue ?: return
        demoCountFieldChanged(null)
    }

    /// 録音ボタン。selector: `demoRecorderClicked…`
    fun demoRecorderClicked(sender: Any?) {
        statusLabel?.stringValue = "キーを押してください…（Esc で中止）"
        recorder?.start()
    }

    /// 「既定に戻す」。selector: `demoResetShortcut…`（sender.identifier で照会）
    fun demoResetShortcut(sender: Any?) {
        val id = (sender as? NSButton)?.identifier?.toString()
        if (id != RESET_ID) return
        settings.recordedShortcut = DEFAULT_SHORTCUT_DISPLAY
        recorder?.display = settings.recordedShortcut
        statusLabel?.stringValue =
            "ショートカットを既定（${SYMBOL_OPTION}${SYMBOL_COMMAND}U）に戻しました"
    }

    /// ログイン時起動チェック。selector: `demoAutostartToggled…`
    fun demoAutostartToggled(sender: Any?) {
        val on = autostartCheck?.state == NSControlStateValueOn
        settings.autostartEnabled = on
        statusLabel?.stringValue =
            if (on) "ログイン時起動: ON（ダミー）" else "ログイン時起動: OFF（ダミー）"
    }
}

/// 「既定に戻す」ボタンの identifier（representedObject 相当の照会キー）。
/// NSObject サブクラスの companion はフィールドを持てないため topLevel 定数。
private const val RESET_ID = "demo.reset.shortcut"
