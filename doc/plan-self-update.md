# 計画: 自己アップデート（R6）— GitHub Release zip 感知 → 検証 → 差し替え

調査済みの実現可能性は `doc/feasibility-self-update.md`。**repo は public 化済み（2026-12-21 実測: `/releases/latest` が v0.4.0 + zip アセットで 200）**。
外部依存なし（Sparkle 不採用）。判断根拠は feasibility md を参照し、ここでは手順と完了条件だけ書く。

## 目的

- 新しいリリース zip が GitHub Release に上がったら、アプリが自分で感知して
  「ダウンロード → 署名検証 → bundle 差し替え → 再起動」まで行う。
  今の更新手順（zip を人がダウンロードして入れ直し・R1）を無くす。

## 手順

### 1. Core（`swift test` の口で検証可能にする部分）

- 新規 `Core/Sources/KonpeToolsCore/Update.swift`
  - `ReleaseInfo`（Decodable・最小フィールドのみ: `tag_name` と `assets[].name` / `browser_download_url`。
    URL は String で受け、選出時に https を要求して URL 化 — 1 アセットの壊れで全体を落とさない）
  - `SelfUpdate.decide(release:currentVersion:) -> .upToDate / .waitingAsset / .update(target)`
    - semver 比較（`v` 除去・数値ドット区切り・短い側 0 補完）
    - **`development` や `0.4.0-beta.1` は parse 失敗 = 更新対象外**（dev ビルドが本番に上書きされない fail-safe）
    - zip アセット `KonpeTools-<version>-Release.zip` 存在必須 → Publish 後の「タグ先行・zip 未 upload」谷間は `.waitingAsset`（次回 poll まで見送り）
  - アセット名テンプレの単一データ源（`scripts/build.sh` の出力名と一致させる）
- `AppSettings` 既定値セクションに `defaultUpdateCheckInterval`（1 日）

### 2. シェル

- `AppIdentity` に `releaseRepo` と `signingTeamID`（信頼アンカー・単一データ源）
- 新規 `Sources/Updater.swift`（`Utility` 登録・id `self-update`）
  1. 起動 10s 後 + 1 日ごと + メニュー「アップデートを確認…」から `/releases/latest` を GET（認証なし・ETag なし。この頻度でレート制限 60/h は消費し尽くせない）
  2. `.update` → NSAlert で確認 → zip をダウンロード（URLSession は quarantine を付けない → 未公証でも Gatekeeper を通る）
  3. **bundle と同一ボリューム**に展開（`.konpetools-update-<ver>/`）→ `codesign --verify --strict` + `codesign -dvv` の TeamIdentifier == `5VYPKFVQYU` + Info.plist の版数一致を検証。不一致は差し替え前に中断
  4. 旧プロセス終了待ち → **同一ボリューム mv 二段**で bundle 差し替え（失敗時は旧を復元）→ `open` で再起動。bundleID + TeamID 不変なので TCC 権限はそのまま（D-2）
- `AppDelegate`: メニューに「アップデートを確認…」（終了の区切り線の前）+ `updater.start()`

### 3. 検証

- `swift test --package-path Core`（比較・パース・谷間・dev ビルド・https 要求の各分岐）
- コンパイル検証（build-check・ad-hoc）

## 完了条件

- [ ] swift test 全緑（新規テスト含む）
- [ ] build-check 緑
- [ ] 実機: メニュー「アップデートを確認…」で「最新です」表示（現行 0.4.1 > latest release 0.4.0 なのでこの経路がそのまま通る）
- [ ] 実機: **更新フル経路** — GUI ターミナルで `MARKETING_VERSION=0.3.0 ./scripts/build.sh Release`（build.sh は env で版数上書き可）→ 起動 → v0.4.0 zip への「検出→確認→ダウンロード→検証→差し替え→再起動」を確認。再起動後にアクセシビリティ権限が維持されていることも確認。検証後に `./scripts/build.sh Release` で正規版数に戻す
- [ ] ✅ はユーザー実機確認 OK を受けてから（progress-flow）

## リスク

- **zip 未 upload 谷間**: Publish 直後~`gh release upload` までタグだけ存在する。アセット必須条件で見送り扱いになるので誤動作しない（想定）。手動確認時は「zip のアップロードがまだです」と出す
- **差し替え中の破損窓**: 同一ボリューム mv 二段。復元は「退避に成功した場合だけ」行う
  （最初の mv 失敗時に live bundle を触らない — レビュー指摘で修正）。成否は必ず
  `.konpetools-update.log`（bundle 隣）へ残る。3 失敗分岐はサンドボックスで実挙動検証済み（2026-12-21）
- **置き換え先の権限**: `Bundle.main.bundleURL` の親に書き込めない場所（read-only 巻など）にアプリを置いていると差し替え失敗 → エラー表示して現状維持（フェイルセーフ）
- **TeamID 不一致**: 改ざん・別ビルド混入として弾く（許可しない）
- **自動チェックの再通知**: 「あとで」を押した版数は同一プロセス生存中は再通知しない（メモリ保持・
  再起動でリセット）。手動確認は常に答える
