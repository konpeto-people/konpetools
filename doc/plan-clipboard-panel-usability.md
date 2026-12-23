# plan: クリップボード履歴パネルの操作性向上（M16）

分支: `feature/updateClipBoardHistoryUserbility`。対象は `Sources/HistoryPanel.swift` 1 ファイル。
Core・設定・ホットキーは変更しない。

## 目的

1. `^J` / `^K` で ↑ / ↓ と同じ移動（Vim 系キーバインドの導入）
2. 検索欄で履歴を絞り込めるようにする
3. 行にホバーすると全文を表示する

## 手順

### 1. 移動キー（^J / ^K / ↑ / ↓）

- `installKeyMonitor()` の switch に case を追加:
  - `kVK_ANSI_J` + control のみ（⌘/⌥ 併用は除外）→ 選択を 1 下へ
  - `kVK_ANSI_K` + control のみ → 1 上へ
- ↑ / ↓ も自前で `moveSelection(±1)` を呼んで握る。
  理由: 検索欄にフォーカスを移すため（下記 2）、従来どおり「テーブルがキーを持つ」前提の
  ネイティブ矢印操作が使えなくなる。1 経路に統一する。
- `moveSelection(_:)`: 選択行を `0..<items.count` にクランプして
  `selectRowIndexes` + `scrollRowToVisible`。

### 2. 検索欄

- ヘッダ下に `NSSearchField` を 1 本（制約: 左右インセット 16、テーブルはその下）。
- `allItems`（開いた時点のスナップショット）と `items`（フィルタ後）に分ける。
  表示・選択・数字選択・ダブルクリックはすべて `items`（絞り込み後）基準。
  ペーストは `items[row].text` なので番号対応の取り違えは起きない。
- 絞り込み: `localizedCaseInsensitiveContains(query)`（大文字小文字・日本語の扱いが
  境界で正しい方を選ぶ）。クエリ空は全件。
- ライブ絞り込み: `controlTextDidChange`（タイピング）+ searchField の action（✕ クリア）。
- パネルを開いたら検索欄を first responder にする（打鍵即検索）。開くたびにクエリは空にリセット。
- 数字 1〜9 の即選択は「クエリが空のときだけ」維持（検索欄にフォーカスがあっても
  ローカル監視が先に握る）。該当行が無いときはイベントを通し、検索欄に文字として入る。
- 0 件の案内: 履歴自体が空 →「履歴はまだありません」、絞り込み 0 件 →「該当なし」。

### 3. ホバー全文

- `viewFor` でセルに `cell.toolTip = items[row].text`。
  システムのツールチップが多行テキストをそのまま出してくれる（表示待ちあり・フェード不可）。
- 参考: フェード要望で自作プレビュー panel（tracking area + alpha 動畫）を作ったが、
  実機比較のうえ**ツールチップに戻した**（2026-12-23 ユーザー判断。pitfall は kb-clipboard）。

## 完了条件

- `xcodebuild`（build-check・ad-hoc）緑、`swift test --package-path Core` 緑
- 実機: ⌘⌥V → 打鍵で絞り込み / ^J^K と矢印で移動 / Enter・数字でペースト /
  ホバーで全文 / 外クリック閉じが壊れていないこと（ユーザー確認で ✅）

## リスク

- **数字のみの検索ができない**（クエリ空の数字は即選択が優先される）。
  困ったら数字選択を ⌥数字に移す。まず現状維持で出す。
- nonactivating panel の検索欄で日本語 IME の候補ウィンドウが正しい位置に出るか。
  実機確認項目。ずれるなら kb-clipboard に追記。
- システムツールチップは表示待ちあり・フェード不可。自作プレビューは作って戻した
  （上記 3）。同じ要望が再燃したら kb-clipboard の pitfalls から再開する。
