# KonpeTools

macOS 常駐の**自前ユーティリティ・スイーツアプリ**。メニューバーアイコン 1 個・
権限 1 セット・LaunchAgent 1 本に、自作ユーティリティをモジュールとして集約する。

- **クリップボード履歴**: 裏でテキスト履歴を記録。⌘⌥V で履歴を出して選ぶと
  そのまま入力欄に入る（⌘V 自動送出。権限が無い環境では戻すだけ）
- **ウィンドウタイル**（予定）: ショートカットでウィンドウを Rectangle 風にタイル表示。
  ネイティブタイルの穴（3 分割以上・ディスプレイ間・循環）を厚くする

**外部依存ゼロ・ネイティブ API だけ。軽量と安定を最優先。**

## 構成

| 置き | 役割 |
|---|---|
| `Core/` | 共有コア（Swift Package `KonpeToolsCore`）。OS 非依存。AppKit/UIKit を import しない |
| `Sources/` | macOS シェル（AppKit）。NSStatusItem・ホットキー・ペースト・タイル |
| `KonpeTools.xcodeproj` | アプリターゲット（bundle ID `app.konpeto.konpetools`） |
| `doc/` | 設計・進捗・計画・知見（`PROGRESS.md` がハブ） |

## ビルド / 実行

```bash
# ビルド（共有 scheme 経由必須。-target だと Core パッケージが解決できない。
# 知見: doc/kb-xcodeproj.md）
xcodebuild -project KonpeTools.xcodeproj -scheme KonpeTools -configuration Debug \
  -derivedDataPath build build

# 共有コアのテスト
swift test --package-path Core

# 起動（LSUIElement。Dock には出ずメニューバーにアイコンが出る）
open build/Build/Products/Debug/KonpeTools.app
```

## 状態

M4 まで実装。クリップボード履歴は「⌘⌥V → 選ぶ → **自動で入力**（権限取得済・2026-12-19）」、
LaunchAgent で常駐。以降は `doc/PROGRESS.md` を見る。
