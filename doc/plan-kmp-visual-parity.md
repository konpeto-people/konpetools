# plan: K/N 見た目の旧アプリ（Swift）完全一致（P2-V）

作成: 2026-12-26（P3 cutover 前・**ユーザー必須要件**）

## 目的

KonpeShell（Kotlin/Native）の見た目（メニュー・ステータスアイテム・設定窓・起動時動作の表示）を
旧アプリ（Swift `Sources/`・読み取り専用）と**全項目一致**にする。「旧アプリと同じ見た目」は P3 の前提条件。

## 司会点検で確定した差分（正 = Swift・スクリーンショット実物照合 2026-12-26）

### V1 メニュー本体

| 項目 | Swift 正 | KonpeShell 現状 | 対応 |
|---|---|---|---|
| ステータスアイテム | `wrench.and.screwdriver` template・squareLength・画像のみ | title "Konpe" + list.clipboard | 司会: シンボル差し替え・title なし |
| タイル項目（最上位 5 + submenu 7） | **間取りミニ図 22×15 template アイコン**・**keyEquivalent 表示なし**（「実効キー表示をやめた」AppDelegate:201） | アイコンなし・submenu に ⌘←/F1 系表示 | C: 描画移植 / 司会: 結線・キー表示廃止 |
| 「その他…」親 | アイコンなし | square.grid.2x2 付き | 司会: 除去 |
| 履歴表示 | 「**履歴を表示…** ⌥⌘V」 | 「貼付履歴… ⌥⌘V」 | 司会: ラベル一致 |
| 設定… | 「設定… ⌘,」+ ⚙ ギア表示（OS 自動注入。K/N では SF `gearshape` を明示設定して再現） | ギアなし | 司会+C |
| 貼付権限行 | 「貼付権限: 許可済 / 未許可（クリックで設定）」・menuNeedsUpdate で毎回更新・クリックでシステム設定アクセシビリティへ | **行そのものなし** | B: 状態 facade / 司会: 行+クリック誘導 |
| アップデートを確認… | あり（NSAlert 結果表示・Updater.swift 文面） | なし | B: 文面・司会: 項目+NSAlert |
| プレゼンツール… submenu | 稼働状態で組み替え: 停止中「プレゼンツールを起動 / 前回の保存から再開(保存実在時)」稼働中「参加者 URL をコピー / 司会画面を開く / funnel を開ける|閉じる / 保存 / ─ / プレゼンツールを停止」 | なし | **A**: PresentationRuntime 常駐移植+submenu |
| 終了 | 「終了 ⌘Q」 | 「KonpeTools を終了 ⌘Q」 | 司会: ラベル一致 |
| battery ライブ行 | メニューに**出さない**（下記 V2 の独立アイテム） | メニュー内に "8:11" 行 | 司会: メニュー行を廃止 |
| 編集メインメニュー | `NSApp.mainMenu` に「編集」（取消/やり直し/カット/コピー/ペースト/すべて選択）— LSUIElement で ⌘C/⌘V を効かせるため必須 | なし（設定窓テキストフィールドでコピペ不可） | 司会 |

### V2 バッテリー = 独立ステータスアイテム（Swift BatteryCenter）

- variableLength・アイコン 34+boltZone×20 template（**% を電池枠内に焼く**。font 10/11 bold・⚡バッジ）・
  text ありのとき `imageLeading` + `" 3:09"` 形式
- 更新: Swift は IOPSNotificationCreateRunLoopSource（C 関数 pointer + context）
- K/N: 状態は B BatteryModule.MenuState 済み（buttonText/percent/isCharging/changeKey）。
  **アイコン描画 = C**（ui）・**変更検知 = B**（staticCFunction で通知源。無理なら正直にポーリング代替）・
  **装配 = 司会**（StatusItemHost + changeKey ガード）

### V3 アイコン表示の macOS 27 抑制（**解決済み・司会 Swift プロブ実測**）

- klib に `preferredImageVisibility` は**無い**（C R7 実測は正しい）。ただし**ランタイム KVC が効く**:
  `item.setValue(NSNumber(1), forKey: "preferredImageVisibility")` / `value(forKey:)` で読み戻し可。
  rawValue: **default=0 / visible=1**（Swift プロブ `xcrun swift` 実測）
- C: MenuKit で image 設定時に KVC で visible を焼く自己実装 + menucheck で読み戻し検証（KVC が
  例外を投げる場合の try 包みと正直記録）

### V4 設定窓（Swift SettingsWindow.swift 545 行が正）

- `NSTabView` **5 タブ**: クリップボード履歴 / タイルショートカット / メニューバー表示 / プレゼンツール / ヘルプ
  （現状 2 タブ）。tabView 540×470・タイトル `<アプリ名> 設定`（**demo は KonpeShell 設定**）・下部 statusLabel
- 制御一覧（Swift 読み取り照合）: 件数上限 NSTextField+NSStepper（AppSettings.maxHistoryCountRange）・
  履歴ショートカット = ShortcutRecorder・ログイン時に起動 +「※ .app を移動したら…」注記・
  タイル行（ラベル+現キー+記録・ドラッグ時に元のウインドウサイズに戻す・既定に戻す）・
  メニューバー表示（バッテリー残量）・プレゼンツール（ポート+stepper・司会画面自動で開く・base URL）・
  ヘルプ（バージョン/モジュール数/履歴件数/ホットキー・デバッグログを書く）
- 結線: AppSettings（PreferencesKeyValueStore 実 plist）・履歴ショートカット記録は司会経由で
  BindHotKeys 再登録・ログイン時起動は KonpeAutostart 既存口
- **担当: C**（ui/uimods）。見た目の一致が主目的。記録機能は動く範囲で、届かない口は正直に報告

### V5 プレゼンツール常駐（A）

- `PresentationRuntime.swift`/`PresentationModule.swift` を読み取り常駐結線（メニュー起動で
  in-process サーバ・司会画面 localhost 自動で開く設定・保存/再開・funnel は**既存の番頭ポリシー**）
- **funnel 禁止は不変**: この機械では本物 tailscale を実行・検証しない（偽バイナリの sandbox PATH のみ）。
  メニュー項目自体は一致移植（実運用でユーザーが押せば効く = Swift と同じ挙動）
- 起動時 `checkFunnelLeak`（証跡 plist `presentationFunnelAttempted`）

## 手順・所有（path 排他・git は司会のみ）

1. **C**（`Kmp/ui/`・`scripts/kn-bundle.sh`）: TileIcons 描画 / MenuKit アイコン+KVC visible /
   SettingsFormWindow 5 タブ全一致 / KeyRecorder 一致 / バッテリーアイコン描画口 / selftest 追加
2. **B**（`Kmp/bind/`・`shell/system/`）: 貼付権限状態 facade（AXIsProcessTrusted・あれば流用）・
   IOPS 通知源（staticCFunction・無理なら正直に代替）・アップデート確認の文面と結果口
3. **A**（`shell/presentation/`）: PresentationRuntime 常駐移植 + submenu 部品 + checkFunnelLeak
4. **司会**: メニュー再構成（上の表）・編集 mainMenu・バッテリー status item 装配・
   アップデート確認 NSAlert・gui-selftest 拡張・bundle 実測・PROGRESS/kb 更新

## 完了条件

- ユーザー実機でスクリーンショット見比べ：**メニュー（アイコン含む）/ 菜单栏（wrench・バッテリー）/
  設定窓 5 タブ** の差異ゼロ（demo 由来のやむを得ない差=アプリ名・本番 ID 非接触は報告して承認）
- 自動: `:core:macosArm64Test` / `:ui:build` / `:bind:build` / `:shell:build` 緑・
  gui-selftest 全項目 PASS・check-api 180 回帰維持・serve-drift OK

## リスク

- KVC が macOS 27 で将来除去されたら → フォールバック: cinterop category 宣言（B の .def 実績的同型）
- 履歴ショートカットの再登録（ホットキー張り替え）は B facade 口が無い可能性 → 記録専用表示に
  留める可能性あり（正直報告して司会裁定）
- プレゼン常駐移植はサーバスレッドとメインの境界（既存 HttpServerEngine のスレッド設計に従う）

---

# 実機反馈ラウンド 2（2026-12-26・ユーザー「ほぼ復元」+ 残 3 点 + 差分表要求）

## V2-R2 の 4 項目

| # | 症状（実機） | 原因の切り分け（司会） | 担当 |
|---|---|---|---|
| F1 | 設定窓プレゼンタブが枠からはみ出す（base URL フィールド・注記行）。ポートが `8,787` と桁区切り込み表示 | フィールド幅制約と数値フォーマットが正と違う（正はおそらく素の integer 表示） | **C** |
| F2 | ⌘→/⌘← 連打後、入力をやめてもタイリングの変更が続く | Carbon の発火は正と同型の同期ハンドラ。イベント滞留に対し 1 件あたりの処理（AX 読み書き）が遅く**後片付けが残る**格好。真因を実測（applyTile 1 件の時間分解）してから**イベント共有化（古い未処理の破棄/gate）**で直す。破棄は正にない挙動なので差分表行き | **B** |
| F3 | メニューバーの submenu 子要素を開くと一瞬で消えて選択不能 | 司会結線の `onMenuNeedsUpdate` が **submenu 開放時にも発火**して main メニューごと rebuild（removeAllItems）→開いた submenu が壊れる。修正: フックは main メニューのときだけ発火（MenuKit ガード）。presentation submenu の更新は main 開放時で十分（正 refresh と同じ位置） | **司会** |
| F4 | 「同じアプリなのに違う書き方をしていないか」の棚卸し | 正 Swift と K/N を突合し **`doc/kb-swift-kotlin-divergence.md`** に表で作る。列: 領域 / 正の書き方 / K/N の書き方 / 区分（**基盤強制**=K/N klib・GC・27.3 実測制約 / **意図的改善** / **理由なし=寄せるべき**） / 理由と根拠（kb 参照） / 推奨。コードは触らない。理由なしのものは次回ラウンドの修正候補として番号を振る | **レビュー体**（新規・読み取り中心） |

## 体制と検証

- サブエージェント 3 体上限: C=F1、B=F2、レビュー体=F4（新規・コード変更なし、doc のみ追加）
- 司会: F3 修正（MenuKit ガード + 結線）・全合体検証（:core 240/:ui/:bind/:shell 緑・gui-selftest・
  check-api 180・check-start 52・bundle・drift）・レビュー体報告の受入と差分表のコミット
- **funnel 禁止不変**: どの体も本物 tailscale を実行しない（F2/F4 は関係なし、F4 は funnel 実装の
  「書き方の差」を文章で書くだけ）
- 完了条件: F1〜F3 はユーザー実機で解消確認（✅ は実機 OK 後）、F4 は表の受入 +
  「理由なし」項目の次回ラウンド行作成

