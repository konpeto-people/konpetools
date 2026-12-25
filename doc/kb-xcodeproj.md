# 知見: 手書き pbxproj / xcodebuild 運用

M0 足場で実測した制約と落とし穴。コマンドの正は README と AGENTS.md。

## -target ではローカルパッケージが解決できない（M0 実測）

- `xcodebuild -target KonpeTools ... build` だと `import KonpeToolsCore` が
  `Unable to resolve module dependency: 'KonpeToolsCore'` で失敗する。
  パッケージターゲット自体はビルドされるが、アプリターゲットに
  `PackageFrameworks/` への変更記述が渡らない（`-target` の生ターゲット記述は
  SPM のパッケージグラフを作らない）
- 解決は **scheme 経由のみ**。`-scheme KonpeTools` に変えて成功。
  共有 scheme を意図的に置かない方針だったが、Core 依存の時点で必要化したため
  `xcshareddata/xcschemes/KonpeTools.xcscheme` を追加（2026-12-17）
- 付随して `-derivedDataPath` は `-scheme` 必須のフラグ
  （`-target` と併用すると `The flag -scheme ... is required` エラー）

## -derivedDataPath build の成果物パス

- 成果物は `build/Build/Products/Debug/KonpeTools.app`（`build/Debug/` ではない）。
  `build/Debug/` に来るのは SYMROOT 既定（`-derivedDataPath` なしの `-target` ビルド）のときだけ
- `-target` 失敗後の残骸が `build/Debug/` に残り二重の .app になる。
  パスで紛らわしいので検証前に `rm -rf build` してクリーンで回すこと

## GUI アプリはこのシェルから起動できない（launchd System domain の壁）

- この開発シェルは launchd の **System domain**（`launchctl managername` = `System`）。
  ユーザーの Aqua セッションとは別ドメインで、**ペーストボードにアクセスできない**
  （`pbcopy` 自体が exit=1、`NSPasteboard.general` は `changeCount=0 / types=nil`）
- 結果、シェルから直接 exec した KonpeTools はメニューバーには出ても
  クリップボード履歴が一切記録されない（コードのバグではない。セッションの問題）
- `open` 時の `RBSRequestErrorDomain Code=5 / launchd 125` もこれが原因
  （System domain から Aqua ドメインへの起動は拒否される）。
  `launchctl asuser` は root 必須でこのシェルでは不可
- **正しい起動**: GUI セッション側（Terminal.app / Finder）から `open build/Build/Products/Debug/KonpeTools.app`
- M3 の LaunchAgent はユーザーの Aqua domain に置く（`~/Library/LaunchAgents`）ので
  ペーストボードアクセスは問題ない見込み。実機で再確認すること

## Debug ビルドのリンク構造（KonpeToolsCore は静的リンク）

- `Contents/MacOS/KonpeTools` は thin stub で、実体は `@rpath/KonpeTools.debug.dylib`
- `KonpeToolsCore` は framework として埋め込まれず**静的リンク**される
  （`nm` で KonpeToolsCore シンボル 122 件。frameworks/ が空でもリンクは成立している）
  → バンドルに framework が入らないので TCC の bundle ID + 署名 ID 判定には影響しない見込み（M4 で再確認）

## 手書き pbxproj（objectVersion 77）で動いた最小構成

- `PBXFileSystemSynchronizedRootGroup`（同期グループ）で `Sources/` を丸ごと対象化。
  ファイル追加時の pbxproj 編集が不要
- ローカルパッケージは `XCLocalSwiftPackageReference`（`relativePath = Core`）+
  `XCSwiftPackageProductDependency`（productName のみ）+
  アプリターゲットの `packageProductDependencies` + Frameworks の `PBXBuildFile`（`productRef`）の 4 点セット
- `XCLocalSwiftPackageReference` の relativePath は**プロジェクト基準**。
  プロジェクトごとディレクトリを動かす（worktree 含む）と参照が切れる
- Xcode で開くと pbxproj / scheme が書き換えることがある。開いたら毎回ビルド再確認（plan のリスクどおり。未実施なら開かない）
