@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.konpeto.konpetools.ui.demo

import platform.AppKit.*
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.darwin.NSObject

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
            contentRect = CGRectMake(0.0, 0.0, 460.0, 340.0),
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
        val countLabel = NSTextField.labelWithString("履歴の件数上限:")
        val field = NSTextField().apply {
            alignment = NSTextAlignmentRight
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
        val shortcutLabel = NSTextField.labelWithString("履歴のショートカット:")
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

        val recordLabel = NSTextField.labelWithString("録音（局所イベント監視）:")
        // チェックボックスは Swift 側と同じ `+buttonWithCheckboxWithTitle:target:action:`。
        // K/N 名は `checkboxWithTitle(...)`。
        val check = NSButton.checkboxWithTitle(
            title = "ログイン時に起動（ダミー・ファイルは書きません）",
            target = this@DemoSettingsWindow,
            action = installTargetAction(this@DemoSettingsWindow, "demoAutostartToggled:") {
                demoAutostartToggled(it)
            },
        )
        val status = NSTextField.labelWithString("")
        status.font = NSFont.systemFontOfSize(11.0)
        status.textColor = NSColor.secondaryLabelColor

        val grid = NSGridView()
        grid.addRowWithViews(listOf(countLabel, field, step, resetBtn))
        grid.addRowWithViews(listOf(shortcutLabel, recBtn, recordLabel))
        grid.addRowWithViews(listOf(check))
        grid.addRowWithViews(listOf(status))
        grid.rowSpacing = 10.0
        grid.columnSpacing = 8.0
        // ラベル列の幅を揃えて「行ぞろえ」に見えるようにする（Swift 側 column(at:).width と同じ意図）。
        grid.columnAtIndex(0L).width = 160.0
        grid.columnAtIndex(1L).width = 170.0

        val generalTab = NSView(frame = CGRectMake(0.0, 0.0, 420.0, 240.0))
        generalTab.addSubview(grid)
        grid.setFrameOrigin(CGPointMake(16.0, 130.0))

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
        aboutLabel.setFrameOrigin(CGPointMake(16.0, 160.0))
        quitButton.setFrameOrigin(CGPointMake(16.0, 110.0))

        // --- NSTabView 本体（2 タブ） ---
        val tabView = NSTabView(frame = CGRectMake(10.0, 10.0, 440.0, 292.0))
        val generalItem = NSTabViewItem(identifier = "general")
        generalItem.label = "一般"
        generalItem.view = generalTab
        val aboutItem = NSTabViewItem(identifier = "about")
        aboutItem.label = "情報"
        aboutItem.view = aboutTab
        tabView.addTabViewItem(generalItem)
        tabView.addTabViewItem(aboutItem)
        tabView.autoresizingMask = (NSViewWidthSizable.toULong() or NSViewHeightSizable.toULong())

        val content = NSView(frame = CGRectMake(0.0, 0.0, 460.0, 340.0))
        content.addSubview(tabView)
        w.contentView = content

        // 部品参照の保持（refresh と録音部品結線用）
        countField = field
        stepper = step
        autostartCheck = check
        statusLabel = status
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
        settings.recordedShortcut = "⌥⌘U"
        recorder?.display = settings.recordedShortcut
        statusLabel?.stringValue = "ショートカットを既定（⌥⌘U）に戻しました"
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

