# kb-kotlin-native: Kotlin/Native（Kmp/）再構築のビルド土台の知見

出典タスク: M22（plan-kotlin-native-migration P0・2026-12-25）。
Kmp/ 足場で実測して確定した制約・はまり所。**Kmp/ のビルドで詰まったら最初にここを見る**。

## 1. ツールチェーン構成（本機の実測で確定）

| 項目 | 値 | 根拠 |
|---|---|---|
| Kotlin | **2.4.21** | `~/.konan/kotlin-native-prebuilt-macos-aarch64-2.4.21` が既存（再 DL 不要）。Konpainter / Konpetomoide と同一版本 |
| Gradle | wrapper **9.8.2**（bin） | Konpainter と同一・`~/.gradle/wrapper/dists` にキャッシュ済み |
| JDK | Homebrew openjdk 27（既定の java_home）で Gradle/KGP とも動作 | Konpainter 運用と同一。`org.gradle.java.installations.auto-download=false`（未検証配布元の自動取得経路を作らない規約） |
| configuration-cache | 2.4.21 + Gradle 9.8.2 で KMP/K/N タスクと共存可（実測） | `Kmp/gradle.properties` で有効 |

- Kmp/ のビルド口は `scripts/kn-build.sh`（開発シェルで可）。**成果物パスは
  `Kmp/<mod>/build/bin/macosArm64/<binary名>DebugExecutable/<binary名>.kexe`** —
  1 ターゲットに executable が複数ある場合の既定レイアウト（`debug/` というディレクトリではない）
- テスト実行口: `./gradlew :core:macosArm64Test`（ホストで直接走る）。結果 XML は
  `Kmp/core/build/test-results/macosArm64Test/`

## 2. エントリポイント指定（P0 で踏んだ最大陷阱）

- **K/N 2.4 で `-Xbinary=entryPoint` は廃止**。効かせると
  `w: Unknown binary option 'entryPoint'` → `e: Could not find '/main' function`（`/main` は
  「ルートパッケージの main」を探しに行った結果。パッケージ付き main は自動発見されない）
- 正しい口は **`Executable.entryPoint`（文字列プロパティ）**:

  ```kotlin
  binaries {
      executable("konpeCoreDemo") {
          entryPoint = "app.konpeto.konpetools.core.demo.main"  // パッケージ付き関数名
      }
  }
  ```

- `NativeBinary.linkTask` は **deprecated-for-removal（ビルドスクリプトのコンパイルが error で止まる）**。
  使うなら `linkTaskProvider`。ただし `KotlinNativeLink.entryPoint` は読み取り専用
  （`binary.entryPoint` から導出されるだけ）なので、entry point は上のプロパティでしか入れない
- コンパイラ CLI には `-entry (-e) <qualified name>` が残っている（`kotlinc-native -help` で確認）

## 3. Swift → Kotlin 契約スタブの構文陷阱

- **Swift の引数ラベルは Kotlin に写せない**: `func isVersion(_ candidate:, newerThan current:)` を
  素直に `newerThan current: String` と写すとコンパイルエラー。Kotlin は引数名 1 つ
- `public private(set)` → `var ... private set`。`nonmutating set` → `set(value) { ... }`
- 二重 optional（`PresentationShareKind??`）は Kotlin に無い → `kindSpecified: Boolean` フラグで
  「明示 null」を表現する契約にした（`PresentationSharePatch`）
- `kotlin.time.Clock`（epoch ミリ秒）は 2.4.21 で opt-in なしで使用可（`nowEpochMillis()`）
- common stdlib に**無いもの**（移植時に自前実装が必要・A 実測待ちで追記）:
  `String.format`（`%.1f` 等）、`codePointCount`（JS と同じコードポイント数）、ISO8601 日時変換。
  `Regex` は common にあり native で使える

## 4. 依存方向の境界（Kmp での D-7 模倣）

- `:core` は `platform.*` を import しない（pure Kotlin）。OS の穴は protocol 注入で塞ぐ:
  `KeyValueStore`（macOS 実装 = CFPreferences 直叩きは shell/bind 側で提供する・P2）
  / `PasteboardBridge` / `SecureRandomSource`（CSPRNG。`PresentationRandom.source` に注入）
- 例外申請が必要な場合（例: CSPRNG を core の macosArm64Main で `platform.posix.arc4random_buf` 直呼び）は
  司会承認制（contract 変更と同じ gate）

## 5. ビルド競合（3 体並列）

- Gradle daemon / `~/.gradle` キャッシュ / `~/.konan` klib cache はプロセス間ロックで待つだけだが、
  link 待ちが伸びる。**並列エージェントは `--no-daemon` + 自分の `:<mod>:` タスクのみ**（plan の鉄則）
- git は司会がコミットする（エージェントは `git add`/`commit` しない — index.lock 競合と混在コミット防止）
