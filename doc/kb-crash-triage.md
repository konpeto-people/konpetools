# 知見: クラッシュ切り分け（実機ログの読み方）

## .ips クラッシュログの読み方（この機械）

- GUI アプリが落ちたら `~/Library/Logs/DiagnosticReports/KonpeTools-*.ips` を見る。
  1 行目がメタ JSON・2 行目以降が本文 JSON。`exception.type` と **crashed thread の
  frames 上位**（`_assertionFailure` 直下の実函数）を見れば原因が即特定できる
- `EXC_BREAKPOINT / SIGTRAP` + `_assertionFailure` = **Swift の強制実行時失敗**
  （IUO の nil 参照・force cast 失敗等）。コードのバグであって環境の壁ではない

## IUO（`var panel: NSPanel!`）は初回表示前に落ちる

- M2 実測: `HistoryPanel.toggle` が初回 `open` 前の `panel`（IUO）を
  `panel.isVisible` で触り、⌘⌥V 初回押下でクラッシュした（2026-12-17）
- 教訓: **後から初期化する AppKit オブジェクトは IUO より Optional**。
  状態判定（isVisible 等）は nil を「まだ無い」扱いにできる Optional で書く。
  IUO を許すのは「必ず beforeUse する」とコールバーで担保できるものだけ
- 教訓 2: ホットキー由来のコードパスは**初回押下＝初期化前**が来やすい。
  ローカルで叩かずにユーザー実機任せにした最初の入力がクラッシュになった。
  System domain の壁でこちらから打てないパスこそ、初期化順を念入りに読む
