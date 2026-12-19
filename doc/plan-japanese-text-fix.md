# Plan: UI・コメント・ドキュメントの日本語修正（language-rules-jp）

## 目的

ソースコメント・UI 文字列・doc md に混入した簡体字中国語語彙（「用户」「菜单」「这里」「这次」等）
や不自然な漢字表記を見つけて修正し、日本語として統一する。language-rules-jp の趣旨
（日本語を維持し中国語語彙を混入させない）をリポジトリの text にも適用する。

## スコープ

- `Sources/*.swift`・`Core/Sources/**/*.swift` のコメントと UI 文字列（メニュー・ラベル・警告文言）
- `doc/*.md`（DESIGN / PROGRESS / plan / kb / feasibility）
- 除外: `*.pbxproj`・`.github`・`scripts`・ビルド生成物・識別子（コード名は英語のまま — 変えない）

## 手順

1. ブランチ `chore/japanese-text-fix` を `chore/duplicate-code-cleanup` の上に積む
   （R3 PR マージ後なら base を main にずらして PR 化）
2. 明らかな簡体字（这/用户/菜单/这里/过/样/…）の grep スキャン + 全ファイル人の読解で
   不自然な日本語（中混入・誤字・表記揺れ）を列挙
3. 修正は性質別にコミット分割: ①コメント中の中国語混入 ②UI 文字列 ③doc md
4. 検証: コアテスト + build-check コンパイル。UI 文字列を変えたものは実機確認項目として明示
5. PROGRESS 更新

## 完了条件

- [ ] 簡体字混入が 0 になる（スキャン再実行で検出なし）
- [ ] UI 文字列の変更を一覧で提示し、ユーザーが実機で確認できる状態にする
- [ ] 検証（swift test / build-check）緑
- [ ] PROGRESS のタスク表が現状と一致

## リスク

- UI 文字列の変更は保存値・識別子に一切触れてはならない（bundle ID・UserDefaults キー・
  HotKey id・ショートカット表示文字列「⌥⌘V」等は**データ**なので対象外）
- doc の技術的内容（計測値・判断）は変えず、表記のみ直す
