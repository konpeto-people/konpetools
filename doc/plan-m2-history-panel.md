# 計画: M2 ⌘⌥V 履歴パネルとペーストボード戻し（送出なし）

## 目的

⌘⌥V で履歴パネルを出し、選んだ項目をペーストボードに戻すところまで。
**⌘V の自動送出はしない（D-10: M4 の正式署名之后にまとめる）**。
「入力中に ⌘⌥V → 選む → 自分で ⌘V」の体験が完成する。権限は引き続き 0 個。

## 手順

1. Core `PasteboardBridge` 拡張: `writeForPaste(_ text:)`（履歴→貼付板の書込口）。
   実装はシェル。OS 差分の穴は増やさない（D-7）
2. シェル `HotKeyCenter`: Carbon `RegisterEventHotKey` を全モジュール分一元管理（D-6・AGENTS.md）。
   - 既定 ⌘⌥V（keycode 9 + cmdKey+optionKey）→ 履歴パネル開閉コールバック
     （2026-12-17 ユーザー希望で ⌘⇧V から変更。定義は `HistoryToggleShortcut` 1 箇所）
   - 登録失敗（他アプリと衝突）は握らず状態として保持し、メニューに出す
   - HotKeyCenter はシェル内に 1 個。モジュールが勝手に Register しない
3. シェル `HistoryPanel`: **nonactivating NSPanel**（D-3）+ NSTableView（新しい順）。
   - Enter / ダブルクリック / 先頭 9 件は数字キー 1〜9 で選択
   - nonactivating なのでアプリを activate せず、**フォーカスは元の入力欄に残る**
     （選んだあとユーザーが ⌘V を打てばそのまま入る。D-10 の UX の前提）
   - Esc / 再 ⌘⌥V で閉じる。フルスクリーン Space に載せるよう
     collectionBehavior = .canJoinAllSpaces + .fullScreenAuxiliary
4. シェル `PasteEngine`（M2 は「戻す」だけ。CGEvent 送出は M4）:
   - `bridge.writeForPaste(text)` + `store.add(text)`（選んだ項目を最新に繰り上げ。
     store は文面グローバル一意なので、中央・尾を選んで古い項目は消え先頭だけ増える。2026-12-17 ユーザー要望）
   - **自書き込みマーカー**: 書込時に独自 type `app.konpeto.konpetools.self` を添える。
     `MacPasteboard.stringForRecord()` はこの type を見たら nil（記録スキップ）。
     これがないと自分の戻しを polling がもう 1 件積んで順序が壊れる（M1 plan の予告どおり）
5. `AppDelegate` 結線: HotKeyCenter 起動・⌘⌥V→panel 開閉・メニューに「履歴を表示…」。
   モジュールの `Utility` 登録は維持
6. テスト: Core 側の追加ロジックは薄いため、既存 HistoryStore 挙動（再 add で先頭繰り上げ、
   直前重複スキップ）で選択後の順序を担保できていることをテスト名で明示。
   パネル/Carbon はシェル側なのでユニットテストなし（実機確認）
7. 検証（GUI セッションで。開発シェルは System domain — kb-xcodeproj）:
   - ⌘⌥V でパネルが出る / Esc で消える
   - 選択→パネルが閉じ、貼り付け先にそのテキストが入る（自分で ⌘V）
   - 自分の戻しで履歴件数が増えない・順序が繰上がるだけ
   - 他アプリが ⌘⌥V を取っている環境では登録失敗がメニューに出る（できれば）

## 完了条件

- [x] `swift test --package-path Core` 緑
- [x] `xcodebuild -scheme` ビルド成功
- [x] 実機: 上の検証 3 項目（**ユーザー目視確認**: 2026-12-17 OK。既定キーは要望により ⌘⌥V。
      追加要望の LRU 順序（B,A,C）も実機確認 OK）
- [x] plan / 知見が PROGRESS から参照できる

## リスク・落とし穴

- **フォーカス**: nonactivating panel でも makeKey しないと数字キーが効かない。
  効かせすぎると元のアプリのキーウィンドウを奪って「選んだあと ⌘V」が打てない。
  panel を閉じたらキーウィンドウが戻ることを実機で確認する
- **フルスクリーン**: デフォルトだとフルスクリーンアプリの Space に panel が出ない
- Carbon 登録は権限不要だが**衝突時は静かに失敗**する。エラーコードを見て状態を持つ
- 履歴 0 件のときのパネル表示（空欄 or 「履歴はまだありません」）
- NSTableView の再生成は 200 件でも軽い前提。重くなったら遅延描画（実測までやらない）
