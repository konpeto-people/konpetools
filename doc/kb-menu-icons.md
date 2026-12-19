# kb: メニュー項目アイコン（NSMenuItem.image）

## macOS 27 SDK ビルドでメニュー項目画像が既定で全隠し（2026-12-19 実測・M7）

**症状**: ステータスメニューの NSMenuItem に `image` を設定しても実機で画像が出ない。
titles は正常。lazy `drawingHandler` 版 → bitmap 実写像版と描画方式を変えても同じ出方。
「設定…」のギアだけ出るため「メニューは画像を描画できない」という誤結論に誘導される。

**原因**: macOS 27 の仕様変更。macOS 27 SDK でビルドしたアプリは
**symbol / 非 symbol を問わず** NSMenuItem の画像が自動で隠される（visibility 既定が
`automatic` の新ポリシー）。Settings / Share / Print などシステム標準項目だけ免除され、
これが「ギアだけ出る」の正体。macOS 26 SDK ビルドでは非 symbol 画像は表示されたままなので、
新 SDK でビルドするまで踏まない。

**対処**: 項目ごとに `item.preferredImageVisibility = .visible`（macOS 27 で追加の API）を
明示する。アイコンが主役のアプリ（当リポジトリのタイル間取りミニ図など）は必須。
target が古い macOS の場合は `if #available(macOS 27.0, *)` で守る。
`visible` を入れれば bitmap 実写像・lazy drawingHandler のどちらの画像でも
実機表示することを確認済み（2026-12-19・M7）。

**落とし穴**: 描画側の問題と誤診しやすい。bitmap 実写像版のピクセルは alpha 統計で
正常（活性セル α≈0.46 / 非活性 ≈0.26）と確認済みの時点で、描画は疑うのをやめること。

出典: Apple Developer Forums thread/832718・thread/849308（Frameworks Engineer の回答で
仕様と対処を確認）、macOS 27 release notes の menu image 関連項目。

## 間取りミニ図の実装（タイルメニュー・M7 2026-12-19）

- `AppDelegate.tileIcon(for:)` が単一の入口（設定タブの行アイコンからも呼ぶため internal）。
  内部は `tileGrid`（家族単位の格子: 半分=2 列・4 隅=2×2・1/3 と 2/3=3 列・最大化=1）と
  `tileDiagram`/`drawTileDiagram`（`UnitRect` から格子の各セル矩形を求め、
  対象領域=塗り・残り=薄色で描画）。
  どのセルが塗られるかは矩形から自動決定なので 2/3 は「3 列中 2 セル塗り」になる
- 濃度の下限実測値: 活性セル α=0.95・非活性 α=0.28・外枠 0.8。
  薄すぎる（0.18/0.6）とメニューで視認しにくい（実機スクショ指摘）。
  描画の正しさは alpha 統計（活性セルの帯が有意に濃い）で機械検証できる
- 画面間移動は配置の意味が無いので SF Symbols の矢印（`arrow.left/right.to.line`）
- **lazy drawingHandler と bitmap 実写像の選択**: `preferredImageVisibility` 導入後、
  どちらでも実機表示を確認。実行時の省エネ差は計測不能で、drawingHandler のほうが
  必要スケールで自動再ラスタライズされる（2 倍固定 bitmap は非 Retina/拡大で劣化）。
  → menu 用小アイコンは drawingHandler + template でよい（bitmap は不要）

関連タスク: M7
