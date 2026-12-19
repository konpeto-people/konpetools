# Plan: UI・コメント・ドキュメントの日本語修正（language-rules-jp）

## 目的

ソースコメント・UI 文字列・doc md に混入した簡体字中国語語彙（ユーザー・メニュー・ここ・
一度限り・問題・リスト 等が中国語側の字形で入っていた。原文は git 履歴）
や不自然な漢字表記を見つけて修正し、日本語として統一する。language-rules-jp の趣旨
（日本語を維持し中国語語彙を混入させない）をリポジトリの text にも適用する。

## スコープ

- `Sources/*.swift`・`Core/Sources/**/*.swift` のコメントと UI 文字列（メニュー・ラベル・警告文言）
- `doc/*.md`（DESIGN / PROGRESS / plan / kb / feasibility）
- 除外: `*.pbxproj`・`.github`・`scripts`・ビルド生成物・識別子（コード名は英語のまま — 変えない）

## 手順

1. ブランチ `chore/japanese-text-fix` を `chore/duplicate-code-cleanup` の上に積む
   （R3 PR マージ後なら base を main にずらして PR 化）
2. 明らかな簡体字（日本語に無い字形の中国語漢字。具体的な検出文字・語彙は修正コミットに）の
   grep スキャン + 全ファイル人の読解で不自然な日本語（中混入・誤字・表記揺れ）を列挙
3. 修正は性質別にコミット分割: ①コメント中の中国語混入 ②UI 文字列 ③doc md
4. 検証: コアテスト + build-check コンパイル。UI 文字列を変えたものは実機確認項目として明示
5. PROGRESS 更新

## 完了条件

- [x] 簡体字混入が 0 になる（再スキャン: 語彙パターン 0 件。計画 md 自身の引用も排除済み）
- [x] UI 文字列の変更は**ゼロ**と確認（混入はコメントと doc のみ）。データ（bundle ID・
  UserDefaults キー・HotKey id・ショートカット表示）は無変更
- [x] 検証: swift test 22 件緑・build-check 緑（コード側差分はコメントのみ）
- [x] ユーザー確認 OK（2026-12-19。UI 文字列不変のため UI 実機の再確認は不要との判断で確定）
- [x] PROGRESS.md のタスク表が現状と一致している

## リスク

- UI 文字列の変更は保存値・識別子に一切触れてはならない（bundle ID・UserDefaults キー・
  HotKey id・ショートカット表示文字列「⌥⌘V」等は**データ**なので対象外）
- doc の技術的内容（計測値・判断）は変えず、表記のみ直す
