# Plan: ソースコード重複の調査と解消（duplicate-code-cleanup）

## 目的

M0〜M6 で増えたソース（`Core/Sources/KonpeToolsCore` と `Sources/` の macOS シェル）に
溜まったコード重複を洗い出し、ユーザーが取捨選択した番号のみを共通化して
修正漏れ・挙動の不一致のリスクを減らす。

## スコープ

- 対象: `Core/Sources/KonpeToolsCore/*.swift`・`Sources/*.swift`（第 1 級ソース）
- 除外: `Core/.build`（ビルド生成物）・`Core/Tests`（テスト。指示があれば含める）・
  `KonpeTools.xcodeproj`・`.github`・`scripts`

## 手順

1. ブランチ `chore/duplicate-code-cleanup` を切る（本作業はここで行い、PR にする）
2. **フェーズ 1（調査）**: grep と全ソース読解で重複を検出し、番号付き一覧表を
   会話内に提示する。修正は着手しない
3. **フェーズ 2（修正）**: ユーザーが指定した番号のみ、方針提示 → 承認 → 修正 → 検証。
   1 番号 1 コミットを目安にする
4. 検証: `swift test --package-path Core` と開発シェルでのコンパイル検証
   （`xcodebuild ... -derivedDataPath build-check CODE_SIGN_IDENTITY="-"`）。
   実機動作確認が必要なものはユーザーに依頼
5. 完了後、知見（重複が生じた背景・共通化の勘所）が生まれていれば
   `doc/kb-*.md` に移管し、plan は plan-docs-cleanup で削除してよい

## 完了条件

- [x] 一覧表を提示し、ユーザーが番号を選べた状態にする（フェーズ 1 完了・14 件提示）
- [x] 指定された番号（#1〜3・5〜12 の 11 件。#4・13・14 は対象外指定）すべてで:
      修正 → `swift test`（22 件緑）と build-check コンパイル検証が緑（1 番号 1 コミット）
- [x] 挙動不変の自認。UI・ホットキー絡みを実機確認済み（2026-12-19 ユーザー OK:
      メニュー文言・二重起動・パネル・録音・メニュー同期・タイル変更/既定戻し・タイル動作）
- [x] PROGRESS.md のタスク表が現状と一致している

## リスク

- 挙動を変えないリファクタリングを原則とするが、AppKit 初期化順や Carbon
  ホットキーの登録順など「見かけの重複が実際は意図的な差異」な箇所がある可能性。
  一覧表で差異を明示し、安易な統合をしない
- 共通化のために新ファイルを増やすと pbxproj 同期グループに乗る（ Sources/ は
  自動、Core は Package target 内なので自動）。ファイル移動時は kb-xcodeproj を確認
