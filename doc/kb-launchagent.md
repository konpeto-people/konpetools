# 知見: LaunchAgent 常駐化（M3）

## launchctl 運用（この機械の実測手順）

- plist: ラベル = bundle ID（`app.konpeto.konpetools`）、`RunAtLoad=true`、
  **`KeepAlive=false`**（無限再起動のループモンスターにしない。判断は DESIGN D-12）
- install: plist を `~/Library/LaunchAgents/` へ書いて
  `launchctl bootstrap gui/<uid> <plist>`。
  失敗理由が多彩（`Already loaded` / domain 違い）→ **bootout → bootstrap の順で冪等**にする
- uninstall: `launchctl bootout gui/<uid>/<label>` → plist 削除
- 検証: `launchctl print gui/$(id -u)/app.konpeto.konpetools` に出ていれば生きている
- plist の `ProgramArguments` は**現在のビルド成果物のパス**。
  `.app` を移動/別名ビルドしたら設定画面でチェックを外して入れ直す（UI にも注記済み）

## ドメインの話

- LaunchAgent はユーザーの **Aqua domain** に載るのでペーストボードにアクセスできる。
  （開発シェルは System domain で pbcopy がそもそも失敗する — `doc/kb-xcodeproj.md`。
  「シェルで動かない」をコードのバグと勘違いしない）
- 二重起動ガードは `NSRunningApplication`（同一 bundle ID が他にいれば終了）。
  完璧なロックではなく同時起動の競合は運任せだが、実害が出るまでこれで足りない（D-12）
