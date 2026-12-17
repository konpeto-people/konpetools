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

## -derivedDataPath build の产物パス

- 产物は `build/Build/Products/Debug/KonpeTools.app`（`build/Debug/` ではない）。
  `build/Debug/` に来るのは SYMROOT 既定（`-derivedDataPath` なしの `-target` ビルド）のときだけ
- `-target` 失敗後の残骸が `build/Debug/` に残り二重の .app になる。
  パスで紛らわしいので検証前に `rm -rf build` してクリーンで回すこと

## 初回 `open` が launchd error 125 で落ちることがある

- 初回 `open build/.../KonpeTools.app` が `RBSRequestErrorDomain Code=5 /
  OSLaunchdErrorDomain Code=125 "Domain does not support specified action"` で失敗した
- `.app` を直接実行（`Contents/MacOS/KonpeTools`）すると正常起動するので**バンドルの問題はなし**。
  未登録アプリに対する LaunchServices 側の挙動とみられる。
  `lsregister -f <app>` の登録で回避できる見込み（恒久確認は M3 の LaunchAgent 運用ときに行う）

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
- Xcode で開くと pbxproj / scheme が書き換えることがある。開いたら毎回ビルド再確認（plan のリスクどおり。未実施なら開かない）
