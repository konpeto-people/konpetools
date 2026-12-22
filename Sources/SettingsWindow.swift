import AppKit
import KonpeToolsCore

/// 設定ウインドウ（M3 で新設 → M6 で機能別タブ化）。
///
/// タブ: 「クリップボード履歴」（件数上限・履歴ショートカット・ログイン時起動）、
/// 「タイルショートカット」（`TilingShortcuts.bindings` から生成的に組む 14 行）、
/// 「メニューバー表示」（バッテリー残量チェック・M12）、
/// 「プレゼンツール」（サーバ設定・M17・D-18。次回起動反映）、
/// 「ヘルプ」（メニューバーから移設した情報表示・ユーザー指示 2026-12-19）。
/// 値は変更即保存・即反映（OK ボタン方式にしない — 甜品は軽く）。
/// 反映の口は AppDelegate がクロージャで渡す（モジュール同士 direct 結線を避ける）。
/// 設定はフォーカスして打ち込むものなので、履歴パネルと違い通常 titled window。
final class SettingsWindow: NSObject, NSWindowDelegate, NSTextFieldDelegate {
    // MARK: - 反映口（AppDelegate 結線）

    /// 件数上限の変更（新上限）。
    var onMaxCountChange: ((Int) -> Void)?
    /// 履歴ショートカット変更（keyCode, Carbon 修飾, 表示）。false を返すと失敗＝ロールバック。
    var onShortcutChange: ((UInt32, UInt32, String) -> Bool)?
    /// ログイン時起動の切替。true=install。返り値は失敗文言（nil=成功）。
    var onAutostartChange: ((Bool) -> String?)?
    /// タブ「メニューバー表示」のバッテリー残量チェック切替（M12）。true=表示。
    var onBatteryMenuBarChange: ((Bool) -> Void)?
    /// タイルショートカット変更（id, keyCode, Carbon 修飾, 表示）。false を返すと失敗＝ロールバック。
    var onTilingShortcutChange: ((String, UInt32, UInt32, String) -> Bool)?
    /// タイルショートカットを既定に戻す。false を返すと失敗。
    var onTilingShortcutReset: ((String) -> Bool)?
    /// 有効中のタイルキー表示マップ（id → "⌘←"）。再表示とロールバック用に AppDelegate が渡す。
    var tilingDisplaysProvider: (() -> [String: String])?
    /// ヘルプタブの表示行（バージョン・モジュール・履歴件数・ホットキー）。開くたびに取得。
    var helpLinesProvider: (() -> [String])?

    // MARK: - 部品

    private var window: NSWindow?
    private let countField = NSTextField()
    private let stepper = NSStepper()
    private let recorder = ShortcutRecorder()
    private let autostartCheck = NSButton(checkboxWithTitle: "ログイン時に起動", target: nil, action: nil)
    /// タイル「ドラッグ時に元のウインドウサイズに戻す」の切替（M10）。
    private let dragRestoreCheck = NSButton(checkboxWithTitle: "ドラッグ時に元のウインドウサイズに戻す", target: nil, action: nil)
    private let statusLabel = NSTextField(labelWithString: "")
    /// タブ「タイル」の録音コントロール（id → recorder）。
    private var tilingRecorders: [String: ShortcutRecorder] = [:]
    /// タブ「ヘルプ」の表示行（AppDelegate の helpLines を改行連結して写す）。
    private let helpLabel = NSTextField(wrappingLabelWithString: "")
    /// デバッグログスイッチ（M11）。ON の間だけ diag.log に書く。
    private let debugLogCheck = NSButton(checkboxWithTitle: "デバッグログを書く（diag.log）", target: nil, action: nil)
    /// バッテリー残量のメニューバー表示チェック（M12・ユーザー指示 2026-12-20）。
    private let batteryMenuBarCheck = NSButton(checkboxWithTitle: "バッテリー残量", target: nil, action: nil)
    /// プレゼンツール（M17・D-18）。すべて**次回起動時に反映**（ポートは稼働中に動かさない）
    private let presPortField = NSTextField()
    private let presPortStepper = NSStepper()
    private let presBaseField = NSTextField()
    private let presAutosaveCheck = NSButton(checkboxWithTitle: "60 秒ごとに自動保存する", target: nil, action: nil)
    private let presAutoOpenCheck = NSButton(checkboxWithTitle: "メニューから起動とき司会画面を自動で開く（localhost）", target: nil, action: nil)
    private let settings: AppSettings

    init(settings: AppSettings) {
        self.settings = settings
    }

    /// ウインドウを開く（開き済みなら前面に出すだけ）。
    func show() {
        if window == nil { build() }
        guard let window else { return }
        statusLabel.stringValue = ""
        refreshFromSettings()
        window.center()
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
    }

    /// 設定ウインドウからの操作は閉じてもアプリを終了しない。
    /// 閉じる前に録音中なら中止する（でないとグローバルホットキーが退避されたまま取り残される）。
    func windowShouldClose(_ sender: NSWindow) -> Bool {
        ShortcutRecorder.cancelActiveRecording()
        return true
    }

    // MARK: - 組み立て

    private func build() {
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 580, height: 550),
            styleMask: [.titled, .closable],
            backing: .buffered,
            defer: false
        )
        window.title = "KonpeTools 設定"
        window.isReleasedWhenClosed = false
        window.delegate = self

        // 機能別タブ。タブ切り替えだけで完結させる（画面遷移は作らない）。
        let tabView = NSTabView()
        let historyTab = NSTabViewItem(identifier: "history")
        historyTab.label = "クリップボード履歴"
        historyTab.view = historyContent()
        let tilingTab = NSTabViewItem(identifier: "tiling")
        tilingTab.label = "タイルショートカット"
        tilingTab.view = tilingContent()
        // 「ヘルプ」タブ: メニューバーから移設した情報表示（読み取り専用・開くたび更新）。
        let helpTab = NSTabViewItem(identifier: "help")
        helpTab.label = "ヘルプ"
        helpTab.view = helpContent()
        // 「メニューバー表示」タブ: メニューバーに出す項目のオンオフ（M12）。
        let menuBarTab = NSTabViewItem(identifier: "menubar")
        menuBarTab.label = "メニューバー表示"
        menuBarTab.view = menuBarContent()
        // 「プレゼンツール」タブ: サーバの設定（M17・D-18「オプションは全部設定ウィンドウ」）。
        let presentationTab = NSTabViewItem(identifier: "presentation")
        presentationTab.label = "プレゼンツール"
        presentationTab.view = presentationContent()
        tabView.addTabViewItem(historyTab)
        tabView.addTabViewItem(tilingTab)
        tabView.addTabViewItem(menuBarTab)
        tabView.addTabViewItem(presentationTab)
        tabView.addTabViewItem(helpTab)

        // 警告・報告はタブ共通の最下行ラベルに出す（どちらのタブからでも見える）。
        statusLabel.font = .systemFont(ofSize: 11)
        statusLabel.textColor = .secondaryLabelColor

        let content = NSView()
        let stack = NSStackView(views: [tabView, statusLabel])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        content.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: content.topAnchor, constant: 16),
            stack.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 16),
            // タブ高さはタイル 14 行ぶん＋下の余白（行 22pt×14 + spacing 8×13 + 内側の余白 + タブバー）。
            // 足りないと最下行が枠外へはみ出て警告ラベルと重なる（9 行時代に実測）。
            // 幅は 5 タブ（クリップボード履歴/タイルショートカット/メニューバー表示/プレゼンツール/ヘルプ）が
            // タブとして読める広さ（388 では 4 タブですらラベルが詰まって潰れた — ユーザー実機指摘 2026-12-20。
            // プレゼンツールタブ追加で +20）
            tabView.widthAnchor.constraint(equalToConstant: 540),
            tabView.heightAnchor.constraint(equalToConstant: 470),
        ])
        window.contentView = content
        self.window = window
    }

    /// タブ 1「クリップボード履歴」。件数上限・履歴ショートカット・ログイン時起動（M3 のまま）。
    private func historyContent() -> NSView {
        // 件数上限: 数字フィールド + stepper（許容域は `AppSettings.maxHistoryCountRange`。AppSettings 側でも clamp）。
        // 入力中は controlTextDidChange で即反映、Enter / フォーカスアウトで正規化。
        let countLabel = NSTextField(labelWithString: "履歴の件数上限:")
        countField.alignment = .right
        countField.delegate = self
        countField.target = self
        countField.action = #selector(countFieldChanged)
        stepper.minValue = Double(AppSettings.maxHistoryCountRange.lowerBound)
        stepper.maxValue = Double(AppSettings.maxHistoryCountRange.upperBound)
        stepper.increment = 1
        stepper.target = self
        stepper.action = #selector(stepperChanged)

        // 履歴ショートカット: 録音コントロール。既定表示は結線側（AppDelegate）が持つ。
        let shortcutLabel = NSTextField(labelWithString: "履歴のショートカット:")
        recorder.target = self
        recorder.action = #selector(recorderClicked(_:))
        recorder.onChange = { [weak self] keyCode, modifiers, display in
            guard let self else { return }
            let ok = self.onShortcutChange?(keyCode, modifiers, display) ?? false
            if !ok {
                // 登録失敗（衝突）は元に戻して警告表示。
                self.recorder.setDisplay(self.settings.shortcutDisplay ?? "")
                self.statusLabel.stringValue = "そのキーは登録できませんでした（衝突の可能性）。元に戻しました"
            } else {
                self.statusLabel.stringValue = ""
            }
        }
        // Esc 中止は状態行の録音中メッセージを消すだけ。
        recorder.onCancel = { [weak self] in self?.statusLabel.stringValue = "" }

        // ログイン時起動（LaunchAgent install/uninstall）。
        autostartCheck.target = self
        autostartCheck.action = #selector(autostartToggled)
        let note = NSTextField(labelWithString: "※ .app を移動したら、チェックを外して入れ直してください")
        note.font = .systemFont(ofSize: 10)
        note.textColor = .secondaryLabelColor

        let stack = NSStackView(views: [
            row(leading: countLabel, trailing: NSStackView(views: [countField, stepper])),
            row(leading: shortcutLabel, trailing: recorder),
            autostartCheck,
            note,
        ])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        return container(with: stack)
    }

    /// タブ 2「タイルショートカット」。行はキー表（単一のデータ源）から生成する。
    /// 1 行 = 間取りミニ図 + ラベル + 録音 + 「既定」/「解除」（既定キーなし行は解除）。
    /// 列幅固定の表組みで録音・ボタンの x を全行そろえ、14 行はスクロールペインに入れる
    /// （4・5 巡目・ユーザー指示 2026-12-19）。表の下に動作切替チェック（M10）。
    private func tilingContent() -> NSView {
        var rows: [[NSView]] = []
        for binding in TilingShortcuts.bindings {
            let recorder = ShortcutRecorder()
            recorder.target = self
            recorder.action = #selector(recorderClicked(_:))
            let id = binding.id
            recorder.onChange = { [weak self] keyCode, modifiers, display in
                guard let self else { return }
                let ok = self.onTilingShortcutChange?(id, keyCode, modifiers, display) ?? false
                if !ok {
                    // 失敗（衝突・他機能のキーと同一）は有効中の表示へ戻す。
                    // 既定キーなし（D-15）で未録音なら「未設定」へ戻る。
                    let back = self.tilingDisplaysProvider?()[id] ?? binding.display ?? "未設定"
                    recorder.setDisplay(back)
                    self.statusLabel.stringValue = "そのキーは登録できませんでした（衝突・他機能割当済み）。元に戻しました"
                } else {
                    self.statusLabel.stringValue = ""
                }
            }
            // Esc 中止は onChange を通らないので、状態行の録音中メッセージをここで消す。
            recorder.onCancel = { [weak self] in self?.statusLabel.stringValue = "" }
            tilingRecorders[binding.id] = recorder

            // 既定キーなし（D-15）の行は「解除」（録音済みなら外して未設定へ）。それ以外は「既定」。
            let reset = NSButton(
                title: binding.keyCode == nil ? "解除" : "既定",
                target: self, action: #selector(tilingResetClicked(_:))
            )
            reset.bezelStyle = .rounded
            reset.identifier = NSUserInterfaceItemIdentifier(binding.id)

            // 行頭の間取りミニ図 = メニュー項目と同じアイコン（単一の描画・AppDelegate.tileIcon）。
            let iconView = NSImageView()
            iconView.image = AppDelegate.tileIcon(for: binding.kind)
            iconView.contentTintColor = .secondaryLabelColor  // template 画の塗り色（適応色）
            iconView.imageScaling = .scaleProportionallyDown

            rows.append([iconView, NSTextField(labelWithString: binding.label + ":"), recorder, reset])
        }
        // 4 列固定の表組み（アイコン / ラベル / 録音 / 既定・解除）。
        // 録音・ボタンの x 位置が全行でそろう（行ごとの幅ぶれが列全体をずらすため
        // 列幅を固定・ユーザー指示 2026-12-19）。録音列は固定幅なので録音中の長い
        // メッセージは途中までしか入らない — 全文は statusLabel（recorderClicked）に出す。
        let grid = NSGridView(views: rows)
        grid.rowSpacing = 8
        grid.columnSpacing = 6
        // 列幅は可視幅（tab 内側 − 常時表示スクロールバーぶん）に収まる保守値。実機で余れば広げる。
        grid.column(at: 1).width = 115
        grid.column(at: 2).width = 105
        grid.column(at: 3).width = 76
        for i in 0..<grid.numberOfColumns { grid.column(at: i).xPlacement = .leading }
        for i in 0..<grid.numberOfRows { grid.row(at: i).yPlacement = .center }
        grid.translatesAutoresizingMaskIntoConstraints = false
        // 動作切替（M10・ユーザー要望 2026-12-20）: チェック切替即反映。
        // 値は TilingCenter が UserDefaults を直接読むので反映口クロージャは不要。
        dragRestoreCheck.target = self
        dragRestoreCheck.action = #selector(dragRestoreToggled)
        let stack = NSStackView(views: [grid, dragRestoreCheck])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        return scrollable(document: stack)
    }

    /// スクロールペイン化（タイルタブ専用）。documentView は isFlipped（左上起点）で
    /// 上詰め表示、幅は可視幅に固定し高さは中身から決まる → 収まる分はそのまま見え、
    /// はみ出してもスクロールで到達できる。スクロールバーはシステムの
    /// 「スクロールバーを表示」設定に抗って legacy スタイルで常時見せる（ユーザー指示）。
    private func scrollable(document content: NSView) -> NSScrollView {
        let scroll = NSScrollView()
        scroll.hasVerticalScroller = true
        scroll.autohidesScrollers = false
        scroll.scrollerStyle = .legacy  // オーバーレイ（自動で隠れる）ではなく常時表示のレガシーバー
        scroll.drawsBackground = false
        scroll.borderType = .noBorder

        let document = FlippedDocumentView()
        document.translatesAutoresizingMaskIntoConstraints = false
        document.addSubview(content)
        scroll.documentView = document

        NSLayoutConstraint.activate([
            document.widthAnchor.constraint(equalTo: scroll.contentView.widthAnchor),
            content.topAnchor.constraint(equalTo: document.topAnchor, constant: 8),
            content.bottomAnchor.constraint(equalTo: document.bottomAnchor, constant: -8),
            content.leadingAnchor.constraint(equalTo: document.leadingAnchor, constant: 8),
            content.trailingAnchor.constraint(lessThanOrEqualTo: document.trailingAnchor, constant: -8),
        ])
        return scroll
    }

    /// タブ 3「ヘルプ」。ステータスメニューから移設したデバッグ表示（バージョン・モジュール・
    /// 履歴件数・ホットキー）。加えてデバッグログスイッチ（M11・ユーザー要望 2026-12-20）。
    /// 表示行は `refreshFromSettings`（開くたび）で更新する。
    private func helpContent() -> NSView {
        helpLabel.font = .systemFont(ofSize: 12)
        helpLabel.textColor = .secondaryLabelColor
        helpLabel.setContentHuggingPriority(.defaultHigh, for: .vertical)
        debugLogCheck.target = self
        debugLogCheck.action = #selector(debugLogToggled)
        let stack = NSStackView(views: [helpLabel, debugLogCheck])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        helpLabel.widthAnchor.constraint(equalToConstant: 340).isActive = true  // wrapping に幅が必要
        return container(with: stack)
    }

    /// タブ「メニューバー表示」（M12）。メニューバーに出す項目のオンオフ。
    /// チェック即保存・即反映（バッテリーが無い機械では ON でも何も出ない）。
    private func menuBarContent() -> NSView {
        batteryMenuBarCheck.target = self
        batteryMenuBarCheck.action = #selector(batteryMenuBarToggled)
        let note = NSTextField(labelWithString: "※ メニューバーにバッテリーアイコンと残り時間（不明時はパーセント）を出します")
        note.font = .systemFont(ofSize: 10)
        note.textColor = .secondaryLabelColor
        let stack = NSStackView(views: [batteryMenuBarCheck, note])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 12
        stack.translatesAutoresizingMaskIntoConstraints = false
        return container(with: stack)
    }

    /// タブ「プレゼンツール」（M17・D-18）。ポート・base URL・autosave・自動 open。
    /// **すべて次回起動時に反映**（ポートは稼働中に移設しない。QR を配り直している最中に
    /// 土台を動かさないためで、停止→起動の 2 操作で足りる）。保存先パスは
    /// `PresentationDefaults.autosaveRelativePath` 固定（散在リテラル化と見間違い防止）
    private func presentationContent() -> NSView {
        presPortField.alignment = .right
        presPortField.delegate = self
        presPortField.target = self
        presPortField.action = #selector(presPortChanged)
        presPortField.widthAnchor.constraint(equalToConstant: 70).isActive = true
        presPortStepper.minValue = Double(PresentationDefaults.portRange.lowerBound)
        presPortStepper.maxValue = Double(PresentationDefaults.portRange.upperBound)
        presPortStepper.increment = 1
        presPortStepper.target = self
        presPortStepper.action = #selector(presStepperChanged)

        presBaseField.placeholderString = "空欄で自動（LAN IP）。例 https://your-name.ts.net"
        presBaseField.delegate = self
        presBaseField.target = self
        presBaseField.action = #selector(presBaseChanged)
        presBaseField.widthAnchor.constraint(equalToConstant: 300).isActive = true

        presAutosaveCheck.target = self
        presAutosaveCheck.action = #selector(presAutosaveToggled)
        presAutoOpenCheck.target = self
        presAutoOpenCheck.action = #selector(presAutoOpenToggled)

        let pathNote = NSTextField(labelWithString: "※ 保存先: ~/\(PresentationDefaults.autosaveRelativePath)")
        pathNote.font = .systemFont(ofSize: 10)
        pathNote.textColor = .secondaryLabelColor
        let applyNote = NSTextField(labelWithString: "※ 変更はプレゼンツールの次回起動時に効きます")
        applyNote.font = .systemFont(ofSize: 10)
        applyNote.textColor = .secondaryLabelColor

        let stack = NSStackView(views: [
            row(leading: NSTextField(labelWithString: "ポート:"), trailing: NSStackView(views: [presPortField, presPortStepper])),
            row(leading: NSTextField(labelWithString: "base URL:"), trailing: presBaseField),
            presAutosaveCheck,
            pathNote,
            presAutoOpenCheck,
            applyNote,
        ])
        stack.orientation = .vertical
        stack.alignment = .leading
        stack.spacing = 14
        stack.translatesAutoresizingMaskIntoConstraints = false
        return container(with: stack)
    }

    /// 「ラベル: ── コントロール」の横 1 行。コントロール列は均等に伸びる。
    private func row(leading: NSView, trailing: NSView) -> NSView {
        let stack = NSStackView(views: [leading, trailing])
        stack.orientation = .horizontal
        stack.spacing = 8
        leading.setContentHuggingPriority(.defaultHigh, for: .horizontal)
        return stack
    }

    /// タブページ入れ物。中は上部揃え（高さは tabView 側で固定）。
    private func container(with stack: NSStackView) -> NSView {
        let container = NSView()
        container.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.topAnchor.constraint(equalTo: container.topAnchor, constant: 12),
            stack.leadingAnchor.constraint(equalTo: container.leadingAnchor, constant: 12),
            stack.trailingAnchor.constraint(equalTo: container.trailingAnchor, constant: -12),
        ])
        return container
    }

    /// 現在の状態をフォームへ写す（表示のたびに同期）。
    private func refreshFromSettings() {
        countField.integerValue = settings.maxHistoryCount
        stepper.integerValue = settings.maxHistoryCount
        autostartCheck.state = LaunchAgent.isInstalled ? .on : .off
        dragRestoreCheck.state = settings.tilingDragRestoreEnabled ? .on : .off
        debugLogCheck.state = settings.debugLogEnabled ? .on : .off
        batteryMenuBarCheck.state = settings.batteryMenuBarEnabled ? .on : .off
        presPortField.integerValue = settings.presentationPort
        presPortStepper.integerValue = settings.presentationPort
        presBaseField.stringValue = settings.presentationBaseURLOverride ?? ""
        presAutosaveCheck.state = settings.presentationAutosaveEnabled ? .on : .off
        presAutoOpenCheck.state = settings.presentationAutoOpenHost ? .on : .off
        recorder.setDisplay(settings.shortcutDisplay ?? "")
        let displays = tilingDisplaysProvider?() ?? [:]
        for binding in TilingShortcuts.bindings {
            // 未登録（既定なし・未録音）は「未設定」を出す（空表示だと録音ボタンと区別がつかない）。
            tilingRecorders[binding.id]?.setDisplay(displays[binding.id] ?? binding.display ?? "未設定")
        }
        helpLabel.stringValue = (helpLinesProvider?() ?? []).joined(separator: "\n")
    }

    // MARK: - アクション（変更即反映）

    /// 入力中のリアルタイム反映。**件数フィールドのみ**（プレゼン系は Enter / フォーカスアウトで確定。
    /// base URL の途中入力やポートの途中値を毎回当てにいく意味がない）
    func controlTextDidChange(_ notification: Notification) {
        guard (notification.object as? NSTextField) === countField else { return }
        let raw = countField.integerValue
        guard raw >= AppSettings.maxHistoryCountRange.lowerBound else { return }
        settings.maxHistoryCount = raw
        onMaxCountChange?(settings.maxHistoryCount)
    }

    /// Enter / フォーカスアウト時の正規化（clamp 結果をフィールドと stepper に戻す）。
    @objc private func countFieldChanged() {
        let range = AppSettings.maxHistoryCountRange
        let value = min(max(countField.integerValue, range.lowerBound), range.upperBound)
        countField.integerValue = value
        stepper.integerValue = value
        settings.maxHistoryCount = value
        onMaxCountChange?(value)
    }

    @objc private func stepperChanged() {
        countField.integerValue = stepper.integerValue
        countFieldChanged()
    }

    /// 録音クリック共通（履歴・タイル兼用）。録音中メッセージは状態行に出す
    /// （録音コントロールは列幅固定で全文が収まらないため・sender が録音中状態になる）。
    @objc private func recorderClicked(_ sender: ShortcutRecorder) {
        statusLabel.stringValue = "キーを押してください…（Esc で中止）"
        sender.startRecording()
    }

    @objc private func tilingResetClicked(_ sender: NSButton) {
        guard let id = sender.identifier?.rawValue else { return }
        let ok = onTilingShortcutReset?(id) ?? false
        let binding = TilingShortcuts.bindings.first { $0.id == id }
        if ok, binding?.keyCode == nil {
            // 既定キーなし（D-15）の行の「解除」は再登録なしで未設定へ戻る。
            statusLabel.stringValue = "「\(binding?.label ?? id)」のキーを解除しました（未設定）"
        } else if ok {
            statusLabel.stringValue = "「\(binding?.label ?? id)」を既定のキーに戻しました"
        } else {
            statusLabel.stringValue = "既定に戻せませんでした（既定キーが他機能に割当済みの可能性）"
        }
        refreshFromSettings()
    }

    /// デバッグログスイッチ切替（M11）。書き込み可否は `DiagLog` が呼ばれる度読むので
    /// 即反映・追加の結線は不要。ファイルは消さない（残した方が後で読める）。
    @objc private func debugLogToggled() {
        let on = debugLogCheck.state == .on
        settings.debugLogEnabled = on
        statusLabel.stringValue = on
            ? "デバッグログを \(DiagLog.fileURL.path) に書き始めます"
            : "デバッグログを止めました（既存の diag.log はそのまま残ります）"
    }

    /// バッテリー残量のメニューバー表示チェック切替（M12）。即保存 → 反映口で
    /// `BatteryCenter` が読み直す（表示可否の判定は Center 側の一箇所に寄せる）。
    @objc private func batteryMenuBarToggled() {
        let on = batteryMenuBarCheck.state == .on
        settings.batteryMenuBarEnabled = on
        onBatteryMenuBarChange?(on)
        statusLabel.stringValue = on
            ? "メニューバーにバッテリー残量を表示します（バッテリーが無い機械では出ません）"
            : "メニューバーのバッテリー残量を隠しました"
    }

    /// 「ドラッグ時に元のウインドウサイズに戻す」切替（M10）。書き込みのみで、
    /// 反映は `TilingCenter` 側の読み取り（次のタイル／監視中なら 0.1s 以内）で済む。
    // MARK: プレゼンツール（M17）。次回起動反映なので onXxxChange 結線は無し（読むのは起動時のみ）

    /// Enter / フォーカスアウトでポート確定（clamp 結果を戻す）。0 や特権ポートは入れない
    @objc private func presPortChanged() {
        let range = PresentationDefaults.portRange
        let value = min(max(presPortField.integerValue, range.lowerBound), range.upperBound)
        presPortField.integerValue = value
        presPortStepper.integerValue = value
        settings.presentationPort = value
        statusLabel.stringValue = "ポート \(value)：プレゼンツールの次回起動時に効きます"
    }

    @objc private func presStepperChanged() {
        presPortField.integerValue = presPortStepper.integerValue
        presPortChanged()
    }

    /// base URL 上書き。空で自動（LAN IP）へ戻る。末尾 `/` は AppSettings 側で落ちる（`//p/` 回帰）
    @objc private func presBaseChanged() {
        settings.presentationBaseURLOverride = presBaseField.stringValue
        presBaseField.stringValue = settings.presentationBaseURLOverride ?? ""
        statusLabel.stringValue = presBaseField.stringValue.isEmpty
            ? "base URL: 自動（LAN IP）に戻しました。次回起動時に効きます"
            : "base URL: \(presBaseField.stringValue) に設定。次回起動時に効きます"
    }

    @objc private func presAutosaveToggled() {
        settings.presentationAutosaveEnabled = presAutosaveCheck.state == .on
    }

    @objc private func presAutoOpenToggled() {
        settings.presentationAutoOpenHost = presAutoOpenCheck.state == .on
    }

    @objc private func dragRestoreToggled() {
        settings.tilingDragRestoreEnabled = dragRestoreCheck.state == .on
    }

    @objc private func autostartToggled() {
        let wantOn = autostartCheck.state == .on
        let error = onAutostartChange?(wantOn)
        if let error {
            // 失敗したらチェックを押し戻す。
            autostartCheck.state = wantOn ? .off : .on
            statusLabel.stringValue = error
        } else {
            statusLabel.stringValue = wantOn
                ? "ログイン時に起動するようになりました: \(LaunchAgent.plistURL.path)"
                : "ログイン時起動を解除しました"
        }
    }
}

/// タイルタブのスクロール documentView 入れ物。isFlipped=true でスクロール位置が
/// 上（0）から始まり、行が上詰め表示になる（NSView の既定は左下原点で下から伸びる）。
private final class FlippedDocumentView: NSView {
    override var isFlipped: Bool { true }
}
