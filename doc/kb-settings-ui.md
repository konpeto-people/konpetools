# 知見: 設定 window の UI（スクロール・整列・タブ）

出典タスク: M7（2026-12-19）

## 行列表の枠はみ出し → スクロールペイン

- 行が増えると tabView 固定高さ（340→470 と拡張してきた）からはみ出す。
  高さのいたちごっこをやめ、**NSScrollView + isFlipped な documentView 入れ物**で
  上詰め表示にした（スクロール設定は HistoryPanel のペインにならう）
- documentView の AutoLayout 形: `document.width == scrollView.contentView.width` に固定し、
  中身を top/bottom/leading でピン留め（trailing は lessThanOrEqual）→
  高さは中身内容から決まり、はみ出してもスクロールで到達できる
- **スクロールバー常時表示**: `autohidesScrollers = false` だけでは足りない。
  オーバーレイ式だとシステム設定「スクロールバーを表示」で自動隠れするため、
  `scrollerStyle = .legacy`（常時表示のレガシーバー）で抗う

## 行の x ぞろえ（NSGridView）

- 「アイコン / ラベル / 録音 / ボタン」のような複数列行を横スタックの寄せ集めで組むと、
  **ラベル幅のぶれが右の列すべてに波及**して段違いになる（M7 実機指摘）
  → `NSGridView` の**列幅固定**（アイコン自前 / ラベル 115 / 録音 105 / 既定・解除 76）で解消
- API メモ: 2 次元配列は `NSGridView(views:)`（`init(rows:)` は無い）。
  列・行の plural 配列プロパティは Swift から出ないので `numberOfColumns`/`column(at:)` で回す。
  列幅は `column(at:).width`、詰める際は `columnSpacing` とあわせて可視幅
  （tab 内側 − 常時表示レガシーバーぶん）に収める

## メニューから設定への表示移設（デバッグ表示）

- バージョン・モジュール数・履歴件数・ホットキーの「デバッグ表示」はメニューから
  設定の「ヘルプ」タブへ移した（メニューは操作項目だけにして密度を上げる・ユーザー指示）。
  移管先は読み取り専用ラベル + `helpLinesProvider`（AppDelegate 側結線・開くたび取得）。
  メニュー側のライブ更新は `menuNeedsUpdate` の貼付権行だけ残った
- メニュー項目から「実効キー文字列の追記表示」は廃止し、間取りミニ図で配置を表す
  （キーの単一のデータ源はキー表と設定タブのまま・詳細: kb-menu-icons）
