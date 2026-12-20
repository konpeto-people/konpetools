# plan: ヘルプ タブのデバッグログスイッチ（M11）

## 目的

M9 切り分けで威力を発揮した DiagLog（diag.log 直書き）を恒久機能にする。
設定ウィンドウ「ヘルプ」タブのデバッグスイッチで ON/OFF を切り替え、
**ON のときだけ** `~/Library/Application Support/KonpeTools/diag.log` に書く。
通常は OFF（何も書き込まない）。不発・誤発火の再発時にユーザー自身が即仕込める。

## 手順

1. Core `AppSettings` に bool `debugLogEnabled`（既定 false）を追加。
2. `DiagLog.log` は書き込み直前に `AppSettings().debugLogEnabled` を読む
   （値読み取り型・反映口クロージャ不要 — M10 と同じ形）。
3. 設定 UI「ヘルプ」タブにチェックボックス「デバッグログを書く（diag.log）」。
   切替で即保存し、statusLabel にファイルパス／停止の案内。
   表示同期は `refreshFromSettings()` に乗せる。
4. Core テストに既定 false / 書き込み往復 を 1 件追加。

## 完了条件

- OFF（既定）: diag.log に何も追記されない
- ON: タイル/ドラッグの遷移行が追記され、OFF で止まる（再起動後も設定保持）
- build-check 緑・`swift test --package-path Core` 緑
- ✅ はユーザー実機確認 OK を受けてから

## リスク

- diag.log はローテートせず肥大しうる（遷移のみ・ON 期間限定なので実害は小さいと見る。
  肥大したらファイル削除で回復、と UI 案内に書く）
