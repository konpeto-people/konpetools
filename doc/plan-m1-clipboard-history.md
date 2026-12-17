# 計画: M1 クリップボード履歴記録（HistoryStore + changeCount ポーリング）

## 目的

裏でテキスト履歴を記録するだけ。**パネルもホットキーもペースト送出もしない**（M2）。
「コピーすると履歴ファイルに積まれ、件数が頭打ちで、シークレットな項目は入らない」
状態まで。M0 で作った境界（Shell → Core 一方向）に初めて実モジュールを積む。

## 手順

1. Core `AppSettings`（既定値の集約置き。AGENTS.md「散在リテラルにしない」）:
   - 履歴件数上限 既定 200 / ポーリング間隔 既定 0.5s（D-5）/ ファイル名 `history.json`
   - 保存 dir の既定 = `~/Library/Application Support/KonpeTools`（D-4）。
     テストで差し替えられるよう dir は引数で注入可
   - UserDefaults 読みは M3（設定 UI）で拡張。M1 は既定値のみ
2. Core `HistoryStore`: `HistoryItem` の add・保存・読込。
   - add = 直前と同じテキストならスキップ（重複寄せ）、上限超過で古い尾を落とす、即 save
   - load 失敗・JSON 壊れ = 空で開始（常駐アプリは起動が最優先）。add は @MainActor 前提
3. Core `PasteboardBridge` protocol: OS 差分の唯一の穴（D-7）。
   M1 で使うのは `changeCount` と `stringForRecord()`（読取系）のみ。書込は M2 で足す
4. シェル `MacPasteboard`: NSPasteboard 実装。読取時に
   `org.nspasteboard.ConcealedType` / `TransientType` を検したら nil（パスワードマネージャ等を書かない）
5. シェル `ClipboardHistoryModule`: `Utility` 実装（id `clipboard-history`）。
   Timer 0.5s で changeCount を見て、かわっていればテキストを読み `HistoryStore.add`。
   起動時に前回の changeCount を初期化して過去分を巻き込まない
6. `AppDelegate`: モジュールを `utilities` に登録（メニューの「モジュール: 1」）、
   メニューを開くたびに「履歴: N 件」を更新（記録が生きていることの目視口）
7. テスト（`swift test --package-path Core`）: add / 直前重複スキップ / 上限頭打ち /
   JSON ラウンドトリップ / 壊れた JSON で空開始
8. 検証: ビルド → swift test → 起動 → ユーザーが適当なテキストをコピー →
   `cat ~/Library/Application Support/KonpeTools/history.json` とメニューの「履歴: N 件」で確認

## 完了条件

- [x] `swift test --package-path Core` 緑（HistoryStore のテスト増）
- [x] `xcodebuild -scheme` ビルド成功
- [x] 実機: コピー→ history.json に積まる / メニューに件数が出る /
      パスワード欄コピーは入らない（**ユーザー目視確認**: 2026-12-17 OK）
- [x] plan / 知見（出た場合）が PROGRESS から参照できる

## リスク・落とし穴

- **シークレット漏れ**: ConcealedType 検知をサボるとパスワードが平文 JSON に。
  規約（nspasteboard.org）を見ていないアプリも多い前提で、自分側は必ず守る
- 自分自身のペースト（M2 以降）で history にループ登録する。M2 で
  「自分の書き込みは changeCount を見てスキップ」を入れる（今回ではないと明記しておく）
- 起動時に changeCount を初期化しないと、起動前にコピーしていたものが
  「新しい履歴」として 1 件入る（許容だが挙動として把握しておく）
- JSON 全書き換えは 200 件・低頻度なら無視可（D-4）。実測で苦しくなるまで変えない
- Timer はメインスレッド。NSPasteboard 読取は軽いのでブロックしない前提
