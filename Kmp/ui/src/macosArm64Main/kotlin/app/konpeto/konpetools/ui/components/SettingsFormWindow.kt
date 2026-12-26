@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.components

import kotlinx.cinterop.cValue
import kotlinx.cinterop.useContents
import platform.AppKit.*
import platform.CoreGraphics.CGRectMake
import platform.darwin.NSObject
import platform.Foundation.NSRange

/// 設定窓が読み書きする対象の結線口（Swift 版 Utility の出稿思想に寄せた protocol 注入）。
/// 保存先（CFPreferences / NSUserDefaults / ダミー）はこの部品から見て不透明。
/// 値の即時反映（OK ボタンなし）前提で、get/set がそのまま保存の読み書きになること。
interface SettingsFormTarget {
    /// 履歴件数上限。書き込み側は必ず [clampCount] を通して渡す。
    var maxHistoryCount: Long

    /// ショートカットの表示文字列（例 "⌥⌘V"）。未設定フォールバックの既定値は
    /// 実装側が返す（部品はただ表示するだけ = D-11 の解釈境界）。
    val shortcutDisplay: String

    /// ログイン時起動トグルの値。実体（LaunchAgent）の適用は結線側（B）の責務。
    var autostartEnabled: Boolean

    /// 件数の clamp（散在リテラル防止: 実装は Core の範囲定数を通す）。
    fun clampCount(raw: Long): Long

    /// 録音確定の受け取り。`modifiers` は **NSEvent modifierFlags** の生値
    /// （Carbon 生値への換算は結線側の責務・KeyRecorder の KDoc 参照）。
    fun commitShortcut(keyCode: Long, modifiers: ULong, display: String)

    /// ショートカットを「未設定（= 実装側既定）」へ戻す。
    fun resetShortcut()
}

/// 「既定に戻す」ボタンの identifier（representedObject 相当の照会キー）。
private const val RESET_ID = "konpe.settings.reset.shortcut"

/// 設定ウィンドウ部品（Swift 側 SettingsWindow の K/N 版・P2 で components 化）。
///
/// 構成は手本に従い **NSTabView 2 タブ + NSGridView の行ぞろえフォーム**:
/// - タブ「一般」: 件数上限（NSTextField + NSStepper）/ ショートカット録音（[KeyRecorder]）
///   / ログイン時起動（checkbox）/ 状態行ラベル
/// - タブ「情報」: [aboutText] + 終了ボタン（terminate: へ直結・[quitButtonTitle]=null で非表示）
///
/// 値は変更即反映・OK ボタンなし（Swift 側と同じ設計）。保存先は [SettingsFormTarget] 注入。
///
/// ## レイアウトの約束（実機反馈ラウンド 2/3 で確定した形・崩すな）
/// - NSGridView は **全行きっちり 4 列**（列数不一致が列幅の連動崩れを生む）。
///   空セルは NSView ス페이サ。長いラベル行は `mergeCellsInHorizontalRange:verticalRange:`
///   で全列結合（truncation 防止）
/// - grid は **Auto Layout で tab 内左上に固定**（0 寸法 addSubview だと AppKit の
///   非クリップ挙動でフォームが tab 枠外へ零れる）
/// - tabView 自体は **frame + springs & struts**（NSTabView は isFlipped=true なので
///   非 flipped 親への Auto Layout top/bottom が内部 autoresizing 制約と合成されて
///   定数どおりの解にならない — ラウンド 3 の制約ダンプ実測）
/// - フィールドは幅制約明示 + `initialFirstResponder` を録音ボタンへ（自動フォーカスの
///   全選択リング防止）
class SettingsFormWindow(
    private val target: SettingsFormTarget,
    /// 窓タイトル（メニュー/タスクバー識別）。
    private val windowTitle: String = "設定",
    /// 情報タブに出す識別文（版数・bundle id 等）。
    private val aboutText: String = "",
    /// 情報タブの終了ボタン文言。null ならボタン自体を出さない。
    private val quitButtonTitle: String? = "終了",
    /// 件数 stepper の可動域。既定はデモ域（製品域は Core の範囲定数を結線側が渡す）。
    private val countRange: LongRange = 1L..100L,
    /// ログイン時起動 checkbox の文言（LaunchAgent 実体は B の領域なので表示と値だけ）。
    private val autostartTitle: String = "ログイン時に起動",
) : NSObject(), NSWindowDelegateProtocol {

    private var window: NSWindow? = null

    // --- 部品（配置の意味は build() 側のコメント参照） ---
    private var countField: NSTextField? = null
    private var stepper: NSStepper? = null
    private var autostartCheck: NSButton? = null
    private var statusLabel: NSTextField? = null
    private var recorder: KeyRecorder? = null
    // レイアウト検証（--gui-selftest）とタイトル読み戻し用保持
    private var tabView: NSTabView? = null
    private var formGrid: NSGridView? = null
    private var recButton: NSButton? = null

    /// 現在表示中なら閉じる、無ければ開いて前面化（メニュー「設定を開く」共用）。
    fun toggle() {
        val w = window ?: build().also { window = it }
        if (w.isVisible()) w.orderOut(null) else show(w)
    }

    /// キーウィンドウなら閉じる（Esc ハンドラから。他所がキーのときは何もしない）。
    fun closeIfKey() {
        val w = window ?: return
        if (NSApplication.sharedApplication.keyWindow == w) w.performClose(null)
    }

    /// 窓が今表示中か（検証・結線側から）。未構築なら false。
    fun isVisible(): Boolean = window?.isVisible() == true

    /// 開いている窓の設定値をフォームへ再同期する（外部から値が変わったとき用）。
    fun refresh() {
        if (window != null) refreshFromTarget()
    }

    /// 検証用（`--gui-selftest`・ラウンド 2/3 の機械検査を製品構成でも維持するため public）:
    /// 強制レイアウト後に「フォーム（grid）が tab view のコンテンツ領域に収まっているか」
    /// 「tabView がタイトルバー下に収まり上部余白 ≥8px か（tabClip）」「録音ボタン表示が
    /// 設定値から不変か」を数値で返す。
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
        val unchanged = title == target.shortcutDisplay
        return "form ${gw.toInt()}x${gh.toInt()} at(${gx.toInt()},${gy.toInt()}) " +
            "tabContent ${cw.toInt()}x${ch.toInt()} at(${cx.toInt()},${cy.toInt()}) " +
            "formInsideTab=$inside tabClip=$tabClip tab上余白=${tabTopGap.toInt()}px " +
            "tabViewFrame y=${tvY.toInt()} h=${tvH.toInt()} contentH=${contentH.toInt()} " +
            "録音ボタン='$title' cps=[$cps] 表示不変=$unchanged"
    }

    private fun show(w: NSWindow) {
        refreshFromTarget()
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
        w.title = windowTitle
        w.setReleasedWhenClosed(false) // 閉じてもインスタンス保持（開閉再入でクラッシュ防止）
        w.delegate = this

        // --- タブ 1「一般」: NSGridView で列ぞろえ（行ぞろえフォーム） ---
        // 自前 action はすべて installTargetAction（runtime に class_addMethod して trampoline
        // 経由で Kotlin クロージャを呼ぶ・TargetAction.kt 参照）。selector 名は生成箇所に 1 回書く。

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
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsCountChanged:") {
                onCountFieldChanged(it)
            } // Enter / フォーカスアウトで発火
        }
        val step = NSStepper().apply {
            minValue = countRange.first.toDouble()
            maxValue = countRange.last.toDouble()
            increment = 1.0
            target = this@SettingsFormWindow
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsStepperChanged:") {
                onStepperChanged(it)
            }
        }
        // ショートカット: ラベル + 録音ボタン + 既定に戻すボタン
        val shortcutLabel = NSTextField.labelWithString("ショートカット:")
        // 角丸 push ボタンは `+buttonWithTitle:target:action:`（K/N 名 `buttonWithTitle(...)`・
        // 先頭 selector 部が関数名になり残り部が引数名になる）。
        val recBtn = NSButton.buttonWithTitle(
            title = "ショートカットを記録",
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsRecorderClicked:") {
                onRecorderClicked(it)
            },
        )
        recBtn.bezelStyle = NSBezelStyleRounded
        val resetBtn = NSButton.buttonWithTitle(
            title = "既定に戻す",
            target = this@SettingsFormWindow,
            // sender.identifier で項目を引く
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsResetShortcut:") {
                onResetShortcut(it)
            },
        )
        resetBtn.bezelStyle = NSBezelStyleRounded
        resetBtn.identifier = RESET_ID
        // チェックボックスは Swift 側と同じ `+buttonWithCheckboxWithTitle:target:action:`。
        // K/N 名は `checkboxWithTitle(...)`。全列マージ行に置くので文言は短縮しない。
        val check = NSButton.checkboxWithTitle(
            title = autostartTitle,
            target = this@SettingsFormWindow,
            action = installTargetAction(this@SettingsFormWindow, "konpeSettingsAutostartToggled:") {
                onAutostartToggled(it)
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
        // truncation が出ない。実 API は `mergeCellsInHorizontalRange:verticalRange:`
        // （NSGridView.h 実測。巷の mergeCellsInRow:fromColumnIndex: はこの SDK に存在しない）。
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

        // --- タブ 2「情報」: about 文 + 終了ボタン（quitButtonTitle=null で非表示にできる） ---
        // 複数行は `+wrappingLabelWithString:`（labelWithString は折返ししない）
        val aboutLabel = NSTextField.wrappingLabelWithString(aboutText)
        aboutLabel.translatesAutoresizingMaskIntoConstraints = false
        val aboutTab = NSView(frame = CGRectMake(0.0, 0.0, 420.0, 240.0))
        aboutTab.addSubview(aboutLabel)
        val aboutCons = mutableListOf<NSLayoutConstraint>(
            aboutLabel.leadingAnchor.constraintEqualToAnchor(aboutTab.leadingAnchor, constant = 20.0),
            aboutLabel.topAnchor.constraintEqualToAnchor(aboutTab.topAnchor, constant = 16.0),
        )
        if (quitButtonTitle != null) {
            val quitButton = NSButton.buttonWithTitle(
                title = quitButtonTitle,
                // 終了は AppKit 既定の terminate: へ直結（自前 selector を経由しない）。
                // selector: "terminate:" target = NSApplication
                target = NSApplication.sharedApplication,
                action = TERMINATE_SEL,
            )
            quitButton.bezelStyle = NSBezelStyleRounded
            quitButton.translatesAutoresizingMaskIntoConstraints = false
            aboutTab.addSubview(quitButton)
            aboutCons += quitButton.leadingAnchor.constraintEqualToAnchor(
                aboutTab.leadingAnchor, constant = 20.0,
            )
            aboutCons += quitButton.topAnchor.constraintEqualToAnchor(
                aboutLabel.bottomAnchor, constant = 14.0,
            )
        }
        // 情報タブも Auto Layout（manual frame だと tab コンテンツ高と無関係に置かれてズレる）
        NSLayoutConstraint.activateConstraints(aboutCons)

        // --- NSTabView 本体（2 タブ）---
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
        // Auto Layout の四周アンカーは 4 本とも active なのに解がズレた — 原因は
        // **NSTabView は isFlipped=true**（親 content=false）で、非 flipped 親に対する
        // top/bottom 定数が tab 内部の NSAutoresizingMaskLayoutConstraint（tab strip minY 等）と
        // 合成された。手本 Sources/SettingsWindow.swift も tab を flipped の文書ビューへ入れて
        // おり、平坦な NSView + Auto Layout は正攻法ではない。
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
        // 録音部品: ボタンの target-action（konpeSettingsRecorderClicked…）から起動する。
        // 単一スロット = この窓に 1 台（kb-hotkey-recorder「録音は同時 1 本」）。
        recorder = KeyRecorder(
            button = recBtn,
            onChange = { keyCode, mods, display ->
                target.commitShortcut(keyCode, mods, display)
                statusLabel?.stringValue = "記録完了 keyCode=$keyCode flags=$mods → $display"
            },
            onCancel = { statusLabel?.stringValue = "録音を中止しました" },
        )
        return w
    }

    /// 現在の設定をフォームへ写す。開くたび同期（Swift 側 refreshFromSettings 相当）。
    private fun refreshFromTarget() {
        countField?.integerValue = target.maxHistoryCount
        stepper?.integerValue = target.maxHistoryCount
        autostartCheck?.state =
            if (target.autostartEnabled) NSControlStateValueOn else NSControlStateValueOff
        recorder?.display = target.shortcutDisplay
    }

    // MARK: - アクション（installTargetAction 経由で呼ばれる口）

    /// 件数フィールド Enter / フォーカスアウト。selector: `konpeSettingsCountChanged…`
    private fun onCountFieldChanged(sender: Any?) {
        val raw = countField?.integerValue ?: return
        val value = target.clampCount(raw)
        target.maxHistoryCount = value
        refreshFromTarget()
        statusLabel?.stringValue = "件数上限: $value に設定"
    }

    /// stepper 上下。selector: `konpeSettingsStepperChanged…`
    private fun onStepperChanged(sender: Any?) {
        countField?.integerValue = stepper?.integerValue ?: return
        onCountFieldChanged(null)
    }

    /// 録音ボタン。selector: `konpeSettingsRecorderClicked…`
    private fun onRecorderClicked(sender: Any?) {
        statusLabel?.stringValue = "キーを押してください…（Esc で中止）"
        recorder?.start()
    }

    /// 「既定に戻す」。selector: `konpeSettingsResetShortcut…`（sender.identifier で照会）
    private fun onResetShortcut(sender: Any?) {
        val id = (sender as? NSButton)?.identifier?.toString()
        if (id != RESET_ID) return
        target.resetShortcut()
        recorder?.display = target.shortcutDisplay
        statusLabel?.stringValue = "ショートカットを既定（${target.shortcutDisplay}）に戻しました"
    }

    /// ログイン時起動チェック。selector: `konpeSettingsAutostartToggled…`
    private fun onAutostartToggled(sender: Any?) {
        val on = autostartCheck?.state == NSControlStateValueOn
        target.autostartEnabled = on
        statusLabel?.stringValue = if (on) "ログイン時起動: ON" else "ログイン時起動: OFF"
    }
}
