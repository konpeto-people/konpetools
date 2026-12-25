# plan: bind 失敗の同期化（bind 失敗が 1 回あると以後の起動がsilent no-op になる問題）— R8

## 目的

実機フィードバック（2026-12-22・R7 の実機確認中）: 「1 回ポート競合で失敗すると、次にそのポートの
プロセスがなくなっても起動に失敗し続ける」。原因は **bind 失敗の非同期到着**で、
`PresentationRuntime.start()` が `srv.start()` の**後に** `srv.onListenFailure` を代入するため、
EADDRINUSE の `.failed` が代入前に server.queue で発火すると callback が nil で**握りつぶされ**、
死んだ srv が `server` に残る（=`isRunning` が嘘）。以後 `start()` は
`guard server == nil` で **成功扱いの no-op** を返し、ポートが空いても永久に起動できない。

再現（harness 実測・funnel 不使用）: `PresentationRuntime` を実ソースのまま CLI 駆動、
占有中ポートで start → `start1 returned OK, isRunning=true` かつ onAbnormalStop 不着、
占有者 kill 後の再 start も `returned OK / probe http=-1`（bind 試行すらされない）。

## 手順

1. `PresentationServer.start()`: `stateUpdateHandler` で**初回状態イベントを待つ**（有界 2s）。
   `.failed` を受け取ったら `stop()` で半端な開始をrollback し、その `NWError` を **throw** する。
   `.ready` / `.waiting` は成功として通す（`.waiting` は framework がリトライ、
   後の `.failed` は従来どおり `onListenFailure` 保険が拾う）。2s 無応答は通す
   （実測 EADDRINUSE は ~100ms 以内で着く。待ちすぎない／ハングしない）。
   初回エラーの受け渡しは queue 書き→main 読みなので signal の happens-after を使う
   （`@unchecked Sendable` の小箱 1 個。レビュー#4 の単一所有者原則に违わない）
2. `PresentationRuntime.start()`: 代入順序を直す — **`srv.onListenFailure` を `srv.start()` の前**に
   代入（`.waiting`→遅れて `.failed` の経路でも callback が存在する状態にする）。
   `server = srv` は成功後（従来どおり）。同期 throw は既存の catch が
   「ポート X を取れません」を返して**半端に開始しない**
3. CLI `--lt-serve` は変更不要: 既存の `do/catch` が exit(1) に変わるだけ
   （従来は失敗しても stderr だけ出して生き続けていた。死んで正解）
4. 回帰検査: `scripts/lt-check/check-start.ts` にシナリオ追加（funnel 不使用）
   - 占有者（`Bun.serve`）を立たせて `--lt-serve` → **exit(1) + 「起動失敗」メッセージ**
   - 占有者を stop 後に `--lt-serve` 再起動 → ready・HTTP 疎通（**ユーザー症状の回復側**）
   - 占有中に**同一プロセスで 2 回目起動を試みる**経路は GUI 相当（`start()` 同期化で
     1 回目からエラーが返る）なので、CLI 検査は上記 2 段で契約を見る
5. 検証: `swift test --package-path Core` / build-check 緑 / `check-start.ts` 全項目 /
   `check-api.sh`（既存挙動不変の確認）/ 破棄用 harness で GUI 手順再現の再走
6. 知見: `doc/kb-presentation.md` へ §14（NWListener は bind 失敗を throw しない／
   初回状態を待つ until 同期化・harness の作り方・`-presentationPort` argument domain が
   String 進入で `as? Int` 失败する副次落とし穴）

## 完了条件

- harness（実 PresentationRuntime 駆動）で: 占有中 start → **エラー文が同期で返る**・
  `isRunning=false`・占有消滅後の再 start → **ready・HTTP 疎通**
- check-start 新シナリオ緑（exit(1) → 占有解除 → 再起動 OK）
- check-api / check-start 既存項目すべて緑・swift test 緑・build-check 緑
- ユーザー実機確認（ポート競合→相手を殺す→メニュー再起動で復活）で ✅

## リスク

- 初回状態待ちで `start()` が最大 2s ブロックする。GUI はメインスレッドだが、
 bind はローカルで ~100ms（実測）。ハング要因にはならない（semaphore に timeout）
- `.waiting` を成功通しにする: funnel 用ではなく TCP listen の waiting は
  リトライ系（`.setup` 失敗等）で、死んだら後の `.failed` が保険を打つ。
  waiting を失敗扱いすると正常な一時的待機で起動を弾く
- CLI の挙動変化（bind 失敗で exit 1）: 従来「生きていて動かない」より正直。
  check-start の既存シナリオは空きポート起動なので影響なし
