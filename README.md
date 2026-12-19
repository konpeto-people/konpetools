# KonpeTools

macOS 常駐の**自前ユーティリティ・スイーツアプリ**。メニューバーアイコン 1 個・
権限 1 セット・LaunchAgent 1 本に、自作ユーティリティをモジュールとして集約する。

- **クリップボード履歴**: 裏でテキスト履歴を記録。⌘⌥V で履歴を出して選ぶと
  そのまま入力欄に入る（⌘V 自動送出。権限が無い環境では戻すだけ）
- **ウィンドウタイル**: 既定で ⌘←/→ 左右半分（連打でディスプレイ間も周回）・⌘⌃←/→ 上 1/4・⌘⇧←/→ 下 1/4・⌘↑ 最大化↔復元。
  **キーは設定画面の「タイルショートカット」タブで変更可**。
  タイル済み窓をドラッグするとドラッグ中に浮元のサイズへ戻る。
  ⚠ ⌘ 系はグローバル奪取のため、そのキーのテキスト編集操作（行頭/行末・範囲選択等）は
  全アプリで使えなくなる（自覚済の選択。`doc/DESIGN.md` D-13）

**外部依存ゼロ・ネイティブ API だけ。軽量と安定を最優先。**

## 構成

| 置き | 役割 |
|---|---|
| `Core/` | 共有コア（Swift Package `KonpeToolsCore`）。OS 非依存。AppKit/UIKit を import しない |
| `Sources/` | macOS シェル（AppKit）。NSStatusItem・ホットキー・ペースト・タイル |
| `KonpeTools.xcodeproj` | アプリターゲット（bundle ID `app.konpeto.konpetools`） |
| `doc/` | 設計・進捗・計画・知見（`PROGRESS.md` がハブ） |

## ビルド / 実行

**正式署名の運用ビルドは GUI セッション（Terminal.app）で `./scripts/build.sh`**
（開発シェルは login 鍵束を使えない。知見: `doc/kb-signing-tcc.md`）。
`Release` を付けると `dist/` に配布用 zip も出る（`./scripts/build.sh Release`）。

```bash
# コンパイル検証だけ（署名なしで可。build/ を傷つけないよう build-check/ に行わせる）
xcodebuild -project KonpeTools.xcodeproj -scheme KonpeTools -configuration Debug \
  -derivedDataPath build-check CODE_SIGN_IDENTITY="-" CODE_SIGN_STYLE=Manual DEVELOPMENT_TEAM="" build

# 共有コアのテスト
swift test --package-path Core

# 起動（LSUIElement。Dock には出ずメニューバーにアイコンが出る）
open build/Build/Products/Debug/KonpeTools.app
```

## 状態

M8 まで実装。クリップボード履歴は「⌘⌥V → 選ぶ → **自動で入力**」、
ウィンドウタイルは「⌘ 矢印系で半分/4 隅/最大化（キーは設定画面で変更可）・ドラッグで浮元へ」
（権限取得済・2026-12-19 実機）。LaunchAgent で常駐・Release zip で他 Mac へ配布可。
以降は `doc/PROGRESS.md` を見る。

## リリースの流儀

開発はブランチ → PR（`fix/…` `feature/…` 等の prefixes で semver ラベル自動付与）。
マージで GitHub が版数を採番し、配布 zip はローカル署名ビルドで添付する。
細目: `AGENTS.md`「リリース」/ `doc/kb-release-drafter.md`。

**ドラフト Release → アップロード**（PR マージ後、この順）:

1. **bump を受け取る**: Release workflow がドラフトを更新し、pbxproj の
   `MARKETING_VERSION` を bump するコミットを main に入れる。`git pull` で取る
   （取らないとビルドの版数＝zip 名がタグとズレる）
2. **Publish**: 人が Releases 画面でドラフト `vX.Y.Z` を Publish（ここでタグ確定。GitHub はビルドしない）
3. **署名 Release ビルド**（**GUI セッションの Terminal.app で**。開発シェルは login 鍵束が使えない）:

   ```bash
   git checkout main && git pull   # bump コミット入りを実行する
   ./scripts/build.sh Release      # → dist/KonpeTools-X.Y.Z-Release.zip
   ```

4. **Release へ添付**:

   ```bash
   gh release upload vX.Y.Z dist/KonpeTools-X.Y.Z-Release.zip --clobber
   ```

配布先は quarantine の付かない経路（AirDrop / scp）限定・未公証（`doc/kb-signing-tcc.md`）。
