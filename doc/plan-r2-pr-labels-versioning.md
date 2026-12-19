# 計画: R2 PR ラベルによるバージョン自動採番（release-drafter ポート・ローカルビルド版）

## 目的

konpetomoide で実証済みの「PR ラベル → 採番 → Release ドラフト」仕組みを
konpetools に移植する。**ビルドだけは GitHub Actions でできない**（正式署名が
login 鍵束要 — kb-signing-tcc）ため、公開順序だけローカルビルドアプリ向けに決める。

- 採番・changelog・ドラフトは GitHub 側（Actions）で完結
- 版本源は pbxproj の `MARKETING_VERSION`（Action が sed で bump・**D-14**）
- zip 添付だけローカル: Publish（タグ）→ `./scripts/build.sh Release` → `gh release upload`

## 前提・運用変更

- **PR 運用への切替**: `fix/… chore/… feature/… docs/…` ブランチ → PR → merge。
  main 直 commit は採番対象外になる（ラベルが付かない）
- ベースライン: published Release `v0.1.0`（2026-12-19）。release-drafter の次版計算はこれ起点
- `CURRENT_PROJECT_VERSION` は 1 のまま（App Store の versionCode 要求なし。bump しない）
- リポジトリラベル 4 個の事前作成（ユーザー・GUI ターミナル）。API はラベルを作らないので
  無いと autolabeler が 422 で赤くなる（konpetomoide 実測）

## 手順

1. （ユーザー）ラベル作成: `semver:major` `semver:minor` `semver:patch` `skip-changelog`
2. `.github/release-drafter.yml`: ブランチ名 → semver ラベルの autolabeler + 採番規則 +
   changelog テンプレ。konpetomoide の落とし穴コメント（正規表現リテラル・permissions 加算
   でない・sync-labels 使わない）はそのまま踏襲
3. `.github/workflows/pr-labels.yml`: autolabel + 採番根拠検証。konpetomoide の実測制約
   （check-pr は payload snapshot しか見ない / payload 書き換えは runner が戻して無効 /
   GITHUB_TOKEN 起源の labeled は再発火しない）を引き継ぐので同じ失敗はしない
4. `.github/workflows/release.yml`: resolve(dry-run) → gate（厳密 semver・ダウングレード失敗・
   対象なし skip）→ **pbxproj の MARKETING_VERSION を sed bump**（差分は 2 行だけと機械検証
   してから push）→ ドラフト更新（commitish は bump commit の SHA）
5. `scripts/build.sh` Release 節: 公開後の添付コマンド（`gh release upload`）を hint 表示
6. `AGENTS.md` に「リリース」運用を追記（公開順序が迷子にならない場所）
7. 実機検証（ユーザー）: `chore/` テスト PR → ラベル自動付与 → merge → pbxproj が
   0.1.1 に bump + ドラフト更新 → 良ければ Publish → ローカルビルド → upload →
   リリースページに zip

## 完了条件

- [x] ラベル 4 個がリポジトリに存在（2026-12-19 ユーザー作成。autolabel 実働確認）
- [x] 採番根拠の無い PR は check が赤、`chore/…` は `semver:patch` 自動付与で緑
      （`fi` ポート漏れで一度赤→修正 `9f25fb5`。教訓は kb-release-drafter）
- [x] マージ後: pbxproj の MARKETING_VERSION 0.1.0→0.1.1（2 箇所・bot bump commit `86828e8`）+
      ドラフト Release v0.1.1（2026-12-19 実測。**直 push のみでも外部変更として採番された**件は kb）
- [ ] Publish → `./scripts/build.sh Release`（zip 名が 0.1.1）→ `gh release upload` →
      リリースページからダウンロードできる（**ユーザー判断でリファクタリング後の v0.1.1 出時に実施**。
      ドラフトは積み上げ待ち受けになるだけなので放置してよい）
- [ ] AGENTS.md の手順どおりに次の版が出せる（ユーザー実操作で確認）

## リスク

- Action の bump commit と並行 feature ブランチの衝突 → bump は MARKETING_VERSION 行のみ。
  rebase で吸収（konpetomoide で実害なし）
- sed の暴発 → gate で厳密 semver 検証後、`git diff` が 2 行のみであることを機械確認、
  違えば push せず失敗
- release-drafter は v7 に固定（konpetomoide と同一版でスキーマ漂移を避ける）
