# 計画: M0 足場（リポジトリ + Core + メニューバー skeleton）

## 目的

KonpeTools の土台を作る。**機能はまだ実装しない**（履歴記録は M1 以降）。
「ビルドが通る・メニューバーにアイコンが出る・モジュール登録の穴が import で担保できる」
状態まで。

## 手順

1. リポジトリ整理: `doc/`（DESIGN / PROGRESS / 調査 / 本計画）、`README.md`、
   `AGENTS.md`、`.gitignore`（Xcode 流儀: build/・xcuserdata・.DS_Store）
2. 共有コア `Core/`（Swift Package `KonpeToolsCore`）:
   - `Utility` protocol（モジュール登録単位。id・表示名）
   - `HistoryItem`（M1 の履歴モデルの型。ここで形を決める）
   - ユニットテスト 1 本（`swift test` が回ることを示す）
3. macOS シェル（`Sources/`・同期グループ）:
   - `main.swift` / `AppDelegate.swift`: NSStatusItem（symbol: wrench.and.screwdriver）+
     メニュー（バージョン表示・モジュール数表示・終了）。LSUIElement で Dock に出さない
   - ローカルパッケージ `Core` を packageProductDependencies でリンク（境界の実証）
4. `KonpeTools.xcodeproj`（手書き pbxproj・objectVersion 77・FS 同期グループ）。
   bundle ID `app.konpeto.konpetools`、Info.plist は `Resources/Info.plist`（LSUIElement）
5. 検証: `xcodebuild -scheme KonpeTools -derivedDataPath build build` 成功
   （実測: `-target` はローカルパッケージを解決できず scheme 必須。知見 `doc/kb-xcodeproj.md`）
   → `swift test --package-path Core` 成功 →
   生成 .app を起動してメニューバーにアイコンが出ることをユーザー確認

## 完了条件

- [x] `xcodebuild build` がコケない（ad-hoc 署名 `"-"` で通ること。正式署名は M4）
- [x] `swift test --package-path Core` が緑
- [x] メニューバーにアイコンが現れ、メニューの「終了」で落ちる（**ユーザー目視確認**: 2026-12-17 OK）
- [x] `doc/PROGRESS.md` に本計画が載り、計画 md が行方不明にならない

## リスク・落とし穴

- **手書き pbxproj** は壊れやすい。FS 同期グループ（objectVersion 77）でファイル参照を
  最小化し、`xcodebuild` で機械検証してから受け入れる
- 手書き pbxproj を Xcode が開いた瞬間に書き換えることがある → 以降の編集差分は
  毎回ビルド再確認
- ローカルパッケージ参照（XCLocalSwiftPackageReference）は路径がプロジェクト基準。
  ディレクトリを動かすと切れる
- ad-hoc 署名で権限を許可すると後で消える（M4 で正式署名へ。M0 は権限不要の範囲のみ）
