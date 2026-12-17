# 計画: M3 設定（ショートカット・件数上限）と LaunchAgent 常駐化

## 目的

- 既定値をユーザー上書きできるようにする（件数上限 / 履歴ショートカット。ポーリング間隔も枠だけ）
- **再起動不要の常駐化**: LaunchAgent をアプリからインストール/アンインストールできる
- 手動起動 + LaunchAgent の二重起動を止める（単一インスタンスガード）
- 権限は引き続き 0 個（設定 UI は自アプリの window なので不要）

## 設計判断（DESIGN に D-11 / D-12 として記録）

- **D-11 設定の表現**: Core `AppSettings` は UserDefaults に**生整数**で持つ
  （`shortcutKeyCode: UInt32` / `shortcutModifiers: UInt32`）。その数値が Carbon を意味するのは
  macOS シェルだけ — 解釈はシェル責任とし、Core に Carbon を漏らさない（D-7 の境界維持）
- **D-12 LaunchAgent**: `RunAtLoad = true` / **`KeepAlive = false`**（落ちた時に無限再起動の
  ループモンスターにしない。実測で必要になってから考える）。ラベルは bundle ID と同値。
  二重起動ガードは `NSRunningApplication`（同一 bundle ID が他にもいたら終了）

## 手順

1. Core `AppSettings` 本実装（ UserDefaults 注入式。既定値は既存 static を流用 ）:
   - `maxHistoryCount`（既定 200、1...2000 に clamp。当初の下限 10 は「5 に変更しても
     反映されない」の原因になったので実機指摘で引き下げ。2026-12-17）
   - `pollInterval`（既定 0.5、0.2...5 に clamp）
   - `shortcutKeyCode` / `shortcutModifiers`（生整数。D-11）
   - 読み書きテスト（suiteName 注入で実 UserDefaults を汚さない）
2. Core `HistoryStore`: 上限を後から変えられる `updateMaxCount(_:)`（超過分を落として save）
3. シェル `HotKeyCenter.unregister(id:)`: `UnregisterEventHotKey` + ハンドラ除去
   （ショートカット変更時に old を消して new を登録。失敗したら old を戻す）
4. シェル `ShortcutRecorder`: 「クリック → 次のキー入力を capture」の小さな自前コントロール。
   keyCode + modifiers を Carbon 生整数で返す（表示は ⌥⌘V 形式）。 modifier 単体押下は無視
5. シェル `LaunchAgent`: plist 生成（ProgramArguments=[現 executablePath]、RunAtLoad）→
   `~/Library/LaunchAgents/app.konpeto.konpetools.plist` へ。
   install: 書込 → `launchctl bootstrap gui/<uid>`（済なら bootout してから再 bootstrap）。
   uninstall: `launchctl bootout` → plist 削除（失敗はエラー文言で返す）
6. シェル `SettingsWindow`: 通常 titled window（設定はフォーカスしてよい）:
   - 件数上限: NSTextField + NSStepper（change で即 AppSettings 保存 → store.updateMaxCount）
   - 履歴ショートカット: ShortcutRecorder（変更 → HotKeyCenter 再登録 → 失敗時ロールバック+表示）
   - ログイン時に起動: チェックボックス（check で install / uncheck で uninstall、結果文言表示）
   - 値は即保存・即反映（OK ボタン方式にしない。甜品は軽く）
7. 単一インスタンスガード: `applicationDidFinishLaunching` 冒頭で同一 bundle ID が
   他にいれば `terminate`（LaunchAgent と手動起動の競合対策）
8. `AppDelegate` 結線: `AppSettings` → store.maxCount / poll 間隔 / ホットキー既定 or 上書き。
   メニューに「設定…」（⌘,）
9. テスト: AppSettings（既定・ラウンドトリップ・clamp）/ updateMaxCount
10. 検証（GUI セッションで）:
    - 設定… でパネルが開く。件数 200→5 にして保存 → メニューの件数が 5 以下に収まる
    - ショートカットを ⌃⌥H 等に変更 → 新キーで開く・旧キーは無反応
    - 「ログイン時に起動」ON → `launchctl print gui/$(id -u)/app.konpeto.konpetools` に表示
      OFF → plist が消える
    - 二重起動防止: 起動中に `open` してもアイコンは 1 個のまま

## 完了条件

- [x] `swift test --package-path Core` 緑（AppSettings 等）
- [x] `xcodebuild -scheme` ビルド成功
- [x] 実機: 検証項目 + ログアウト/ログインでの起動（**ユーザー目視確認**: 2026-12-17 OK。
      件数下限クランプと外クリック閉じの追跡修正含む）
- [x] D-11 / D-12 が DESIGN に載り、plan が PROGRESS から参照できる

## リスク・落とし穴

- **launchctl bootstrap** はアプリ自身の uid で `gui/<uid>` に打つ。失敗理由が多彩
  （ Already loaded / domain 違い ）→ bootout→bootstrap の順で冪等にする
- plist の executablePath は**現在のビルド成果物**。`.app` を移動/別名ビルドしたら
  設定で入れ直しが必要（チェックを外して入れ直す、と UI に注記）
- ショートカット recorder は**自アプリにフォーカスが必要**（設定 window が前面の時だけ）。
  入力捕捉は local monitor。他アプリに取られているキーを採っても登録失敗になるので
  失敗時のメッセージとロールバックを丁寧にする
- 単一ガードは NSRunningApplication ベース。完璧なロックではない（ほぼ同時起動の競合は
  運任せ）が甜品として十分。実害が出たら bundle ID ベースの起動確認を強化する
- UserDefaults は plist 実体。壊れた値が来ても clamp で救う（crash させない）
- ポーリング間隔のその場反映は module の stop/start。Timer 再生成なので軽量
