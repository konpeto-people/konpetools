# plan-lt-review-fixes — feature/lt-port マルチレビュー指摘の対処（#1〜#11）

## 目的

M21（プレゼンツール）に対する 3 並列レビュー（Core 移植 / macOS シェル / Web・成果物・検査台）で出た
**Blocker 1 + Major 10** を、優先度順に 1 指摘 1 コミットで潰す。
funnel（外部公開）を伴う機能のため、「クラッシュ経路」と「外部公開の証跡・失敗の沈黙」を最優先とする。
Minor / Nit は対象外（必要なら本 plan の追記節へ転載して個別対応）。

レビューの全体像（Minor/Nit 含む）は各レビュー結果が会話ログにある。知見化が要るものは本 plan の
「完了後に kb へ」節に従い `doc/kb-presentation.md` へ移管する。

## 対象と方針（1 項目 = 1 コミット）

### 最優先（funnel 公開前に必須）

| # | 深刻度 | 指摘 | 場所 | 方針 |
|---|---|---|---|---|
| 1 | Blocker | `Content-Length` 負値で `subdata` 不正 Range、巨大値で加算 overflow trap（**要認証リモート crash**） | `PresentationServer.swift` parseRequest | パース結果を `.request / .needMore / .malformed` の enum にし、負値・`shareMaxBody` 超は 400 を返して切断。`check-api.sh` に回帰検査（不正 CL 後も healthz が生きる）を追加 |
| 2 | Major | funnel を閉じ損ねても証跡フラグを無条件クリア（唯一の公共安全装置が消える） | `PresentationRuntime.stop` / `clearFunnelAttempt` / `PresentationServe.installShutdown` | `closeFunnel()` の戻り値（`⚠` を含むか）で判定し、**閉じた確認が取れたときだけ**証跡を消す。3 経路すべて統一 |
| 3 | Major | bind 失敗（EADDRINUSE 等）が `.failed` コールバックのみで沈黙。「動いていないのに稼働中」表示が続く | `PresentationServer.start` / `PresentationRuntime` / `PresentationModule` | `onListenFailure` コールバックを Runtime に上げ、メインで DiagLog + 停止処理 + アラート（Module 経由） |

### 高優先（構造・正確性）

| # | 深刻度 | 指摘 | 場所 | 方針 |
|---|---|---|---|---|
| 4 | Major | 「PresentationState / sseClients の単一所有者 = server.queue」原則の違反（`stop()` がメインで反復、`saveNow`/`stop` がメインで state を読む、`toggleFunnel` が opQueue で `setBaseUrl`、getter がメインで state を読む） | `PresentationServer.swift` / `PresentationRuntime.swift` | `start()/stop()` の状態操作を `queue.sync` に集約。読み取りは `snapshotSync`（queue.sync）経由に。`setBaseUrl` は `queue.async`。funnel 状態（`funnelURL`/`funnelTried`）はロック付きアクセサに |
| 5 | Major | メニュー停止で `closeFunnel()` がメイン同期（`usleep` ポーリング）で最悪 ~22 秒フリーズ。`applicationWillTerminate` 経由だと OS kill されうる | `PresentationRuntime.stop` / `PresentationServe.closeFunnel` | メニュー由来 stop の funnel 閉じを opQueue へ。終了フック専用 `stopForTermination()`（同期だが短タイムアウト 5s）に分離。`closeFunnel(timeout:)` 追加 |
| 6 | Major | `PresentationJSON.intValue` が `isFinite` だけ見て範囲を見ない。`1e300` で `Int(d)` トラップ（autosave.json 経由でアプリ死亡）。encode 側の `9.2e18` ガードとの非対称 | `PresentationModels.swift` | 境界定数を 1 箇所に集約し `intValue` にも適用、範囲外は nil（→ fromSnapshot の「壊れていたら新規開始」フォールバックに乗る）。テスト追加 |
| 7 | Major | `jsTrimSet` に U+FEFF が無く「U+FEFF のみの投稿」だけ TS と合否が反転（同ファイルが掲げた契約自身の破れ） | `PresentationValidate.swift` | 集合に `U+FEFF` 追加 + 「U+FEFF のみ投稿は空扱い」テスト |
| 8 | Major | バイト契約の本体 `PresentationJSONEncode`（string エスケープ・U+2028 raw・pretty 状態機械・キー sorter 順）の単体テストが皆無 | `Core/Tests` 新規 | `PresentationJSONEncodeTests.swift` を追加。期待値は**実 bun の `JSON.stringify` 出力を固定**して golden 化 |

### 中優先（再現性・検査の誠実さ）

| # | 深刻度 | 指摘 | 場所 | 方針 |
|---|---|---|---|---|
| 9 | Major | コミット済み成果物（`Resources/PresentationWeb`）の再ビルド検証が人力運用のみ。`package.json` が `latest` で解決版が漂移しうる | `Web/presentation/package.json` / `bun.lock` / `Resources/PresentationWeb/SOURCE.txt` / 新規 `scripts/check-web-artifact.sh` | 依存を bun.lock 解決版に exact 固定 → `bun install` でロック更新 → 再ビルドしてコミット済み成果物と差分ゼロを確認。`check-web-artifact.sh`（install → `STABLE_ASSET_NAMES=1 bun run build` → dist と diff）を追加。SOURCE.txt に当リポジトリ側のビルド時コミット SHA を併記 |
| 10 | Major | `check-api.sh` の SSE 圧縮検査が `timeout` 不在環境で「何も測らず緑」（偽陽性）。curl にタイムアウトが無い箇所が多い。`LOG` デフォルト `/tmp/rt.log` が前回残骸で全崩れしうる | `scripts/lt-check/check-api.sh`（`check-interop.sh` の curl も） | 外部 `timeout` を全廃し `curl --max-time` に。ヘルパ curl に既定タイムアウト。LOG 未指定時は `/tmp/rt-<pid>.log` 相当へ（既存運用文書はヘッダコメント更新） |
| 11 | Major | `check-interop.sh` が `/opt/homebrew/bin/bun` ハードコードで 1 台依存。「29/0 緑」の再現口が見えない | `scripts/lt-check/check-interop.sh` / `AGENTS.md` | `BUN=${BUN:-$(command -v bun ...)}` 化。AGENTS.md「ビルド/テスト」に lt-check の実行口 4 本と前提 runtime を 1 節で明記 |

## 手順

1. 本 plan + PROGRESS 登録（docs コミット）
2. #1 → #2 → #3 → #4 → #5 → #6 → #7 → #8 → #9 → #10 → #11 の順。
   各項目で: 修正 → 該当検証（下表）→ **1 項目 1 コミット**
3. 全項目完了後に通し検証（`swift test` / build-check / 可能なら check-api・check-interop）を 1 回
4. 「完了後に kb へ」を `doc/kb-presentation.md` へ追記（docs コミット）→ 実機確認 → ✅ 判定はユーザー

| 検証の口 | 対象項目 |
|---|---|
| `swift test --package-path Core` | #6 #7 #8（+#4/#5 後の回帰） |
| `xcodebuild … -derivedDataPath build-check`（ad-hoc） | #1〜#5 |
| `bash -n` + 実行（`--lt-serve` を build-check バイナリで起動し当機械で可） | #1 の回帰検査、#10 #11 |
| `bun install` + `STABLE_ASSET_NAMES=1 bun run build` + diff | #9 |

## 完了条件

- #1〜#11 の修正がそれぞれ個別コミット済み（コミットメッセージに `レビュー#N` を冠）
- `swift test` 緑・build-check 緑・`bash -n` 緑・check-web-artifact 差分ゼロ
- check-api の新規回帰検査（不正 Content-Length）が実サーバで ok
- PROGRESS の該当行が 🚧（**✅ はユーザー実機確認後**）

## リスク

- **#5 の順序変更**: 終了 1 経路の契約は「保存 → 外部公開を閉じる」だが、メニュー停止では
  サーバ停止が先・funnel 閉じが数秒遅れる（閉じ待ちで UI を止めないため）。外部から見た
  公開期間は実質同じ（サーバ停止済みなら funnel 越しに届くものはない）。**閉じ損ない時は
  証跡が残る（#2）ので次回起動警告で回収できる**。この設計変更は kb へ記録
- **#4 の `queue.sync`**: メインがサーバキューを待つ。キュー上の処理はすべて有界（gzip ms 級）で、
  キューからメインへ同期待ちする経路はないことを読んで確認済み。万一の詰まりは #3 の
  失敗通知で可視化される
- **#9 の再ビルド**: 依存 exact 化で解決版が変わらなければ成果物は同一のはず。差分が出たら
  勝手に上書きせずレビュー（成果物コミットの来歴が崩れる）
- **#2 の証跡保持**: 閉じ失敗時に証跡を残すと次回起動で警告が出る。誤警告より安全側だが、
  tailscale 恒久障害時は「reset する」で消せる
- funnel 実測（開けて閉じて）は当機械の tailscale 状況に依存するため、実機確認はユーザーへ

## 結果（2026-12-22 完了・実機確認待ち）

- #1〜#11 すべて 1 指摘 1 コミットで完了（#1 `9559b00` … #11 `6eb81ec`。plan 登録 `5ce6d87`）
- 通し検証: `swift test` **123/0**（新規 PresentationJSONTests 3 本 + EncodeTests 6 本 + FEFF 1 本）、
  build-check 緑、check-api **180/0**（新検査: CL -1/非数/Int.max の 400 と生存確認）、
  check-start **49/0**（CLI 終了 1 経路の口）、check-web-artifact 差分ゼロ、
  check-interop は当機械に LT-System が無く preflight exit 2（他機で回す）
- 知見は `doc/kb-presentation.md` §13 へ移管済み
- 実機待ち: メニュー停止のフリーズ解消 / bind 失敗アラート / funnel 閉じ損ない警告（#2 #3 #5 の GUI 経路）

## 完了後に kb へ（`doc/kb-presentation.md`）

- HTTP パーサの Content-Length 検証は「読み足し判定の前に」やる（`bodyStart + cl` の加算が先に溢れる）
- `NWListener(using:on:)` はバインド失敗を throw しない。失敗は `stateUpdateHandler(.failed)` で
  非同期到着するため、`do/catch` のエラー文は実質死んでいる
- tailscale の「閉じた」報告は文字列確認まで含めてから証跡を消す（exit 0 嘘問題と同じ根）
- funnel 閉じの `usleep` ポーリング（既定 20s+grace）をメインで待つと ~22s フリーズ。
  終了フックだけ同期・短タイムアウト、通常停止は非同期の 2 経路にする
