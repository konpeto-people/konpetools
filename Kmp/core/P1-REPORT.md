# P1-REPORT — エージェント A（core）

M22・P1 エージェント A。Swift `Core/Sources/KonpeToolsCore`（14 ファイル）の Kotlin 移植と
`swift test` の kotlin.test 1:1 移管。所有 path は `Kmp/core/`（+ 本報告）。

## 結果（要約）

| 項目 | 結果 |
|---|---|
| `:core:build` | **BUILD SUCCESSFUL** |
| `:core:macosArm64Test` | **tests=124 / failures=0 / errors=0 / skipped=0** |
| テスト本数 | Swift 実測 124 → Kotlin 124（クラス別 1:1。下表） |
| 実装 TODO(`P1-A`) | 全解消（残 TODO ゼロ） |

注: 指示書の「123 本」に対し `swift test --package-path Core` の実測は **124 本**だった
（`Executed 124 tests, with 0 failures`）。**欠落・水増しなしの 1:1 で 124 本**。
完了条件の数字を 124 に読み替えてほしい（司会判断事項 ①）。

## 実施内容

### 実装（commonMain・契約スタブの body 埋め。public シグネチャ無変更）

- `Tiling.kt` / `Update.kt` / `BatteryDisplay.kt` / `PresentationURLString.kt` /
  `PresentationValidate.kt` / `PresentationJSONEncode.kt` / `PresentationModels.kt`（JSON パーサ含む）/
  `PresentationRandom.kt` / `AppSettings.kt` / `HistoryStore.kt`（ISO8601・history.json codec 含む）/
  `PresentationState.kt`（ring・lease・fromSnapshot の typed decode 含む）
- `Platform.kt`（新規・internal）: OS の穴の expect 宣言
  （`defaultUserHome` / `platformSecureBytes` / `makeDirectories` / `readFileBytes` /
  `writeFileBytesAtomic` / `makeTempDirectory` / `removeRecursively`）
- `macosArm64Main/…/Platform.macosArm64.kt`（新規・actual）: `platform.posix` 実装
  （`getenv` / `arc4random_buf` / stdio `fopen/fread/fwrite/rename` / `mkdir` / `access`）
- 自前実装（common stdlib 非搭載のため・kb-kotlin-native の「A 実測待ち」項）:
  ISO8601 format/parse（Hinnant civil_from_days/days_from_civil）、JSON パーサ（再帰下降・
  深さ 256 上限）、base64（標準+url パディング除去）、`%.1f` 相当、JS trim 集合、
  コードポイント数、`String(Double)` の Swift 表記変換（`1e+300` 形）、`swiftDoubleString`

### テスト（commonTest・`app.konpeto.konpetools.core`）

| クラス | 本数 | 移管元 Swift |
|---|---|---|
| AppSettingsTests | 8 | AppSettingsTests.swift（クラス 1 目） |
| HistoryStoreMaxCountTests | 2 | AppSettingsTests.swift（クラス 2 目） |
| BatteryDisplayTests | 13 | BatteryDisplayTests.swift |
| HistoryItemTests | 1 | HistoryItemTests.swift |
| HistoryStoreTests | 9 | HistoryStoreTests.swift |
| PresentationJSONEncodeTests | 6 | PresentationJSONEncodeTests.swift |
| PresentationJSONTests | 3 | PresentationJSONTests.swift |
| PresentationRandomTests | 4 | PresentationRandomTests.swift |
| PresentationStateTests | 48 | PresentationStateTests.swift |
| PresentationValidateTests | 11 | PresentationValidateTests.swift |
| TilingTests | 11 | TilingTests.swift |
| UpdateTests | 8 | UpdateTests.swift |
| **計** | **124** | swift test 実測 124 と一致 |

- `AppSettingsTests.swift` は 1 ファイルに 2 クラスを含んでいたため、**クラス単位 1:1** で
  Kotlin 2 ファイルに分離（「1 ファイル = 1 クラス」の字面よりクラス対応を優先）。
- メソッド名は Swift の `testXxx` のまま（日本語名は Kotlin でもバッククォート不要で通った）。
- `InMemoryKeyValueStore.kt`（commonTest・テスト用注入）追加。
- `ContractSmokeTest.kt` は削除（指示どおり）。

## 自己検証コマンドと結果

```
$ swift test --package-path Core        # 読み取り専用比較（成果物 Core/.build のみ）
Executed 124 tests, with 0 failures (0 unexpected) in 0.163 (0.180) seconds

$ cd Kmp && ./gradlew :core:macosArm64Test --no-daemon
124 tests completed（XML: tests=124 failures=0 errors=0 skipped=0）

$ cd Kmp && ./gradlew :core:build :core:macosArm64Test --no-daemon
BUILD SUCCESSFUL in 1m 28s
20 actionable tasks: 5 executed, 15 up-to-date
```

XML 内訳（`Kmp/core/build/test-results/macosArm64Test/`・全クラス failures=0 errors=0）:
AppSettingsTests 8 / BatteryDisplayTests 13 / HistoryItemTests 1 / HistoryStoreMaxCountTests 2 /
HistoryStoreTests 9 / PresentationJSONEncodeTests 6 / PresentationJSONTests 3 /
PresentationRandomTests 4 / PresentationStateTests 48 / PresentationValidateTests 11 /
TilingTests 11 / UpdateTests 8。

## 契約への変更申請（1 件）

**`PresentationJSON.intValue: Int?` の 32bit 問題。** Swift の `Int` は 64bit、Kotlin の `Int` は
32bit。P0 契約スタブは `PRESENTATION_JSON_INT_SAFE_BOUND = 9.2e18`（Swift の Int 基準）のまま
`Int?` を凍結しており、`9.0e18` は Kotlin `Int` に載らない。変更は行わず次の形で吸収した:

- `intValueOrNull()` は「境界内・整数値・**Kotlin Int に載る**」で返す（載らないのは null =
  フェイルセーフ側へ倒れる。公開面は無変更）
- Swift が 64bit `Int` で読んでいた箇所（`fromSnapshot` の seq/startedAt・topics/items の
  createdAt・seq 等の状態復旧経路）は **internal の `longValueOrNull()`**（同幅 64bit・同じ境界定数）
  で読んでおり、**Swift と挙動一致**（golden test `testSnapshotのJSON字节列…` は byte 一致で通過）
- 移管テスト `PresentationJSONTests.test通常の整数は従来どおり通る` の 1 行のみ、
  `9.0e18 → 9e18` 検証を `longValueOrNull()`（internal・同テストから可視）で固定した（注記コメント済）

→ 提案: P2 で `intValue` を `Long?` へ（=`longValueOrNull` を public 化）変えるか、現行凍結のまま
internal 穴で運用するか。どちらでも現コードは対応可能。

## 司会・ユーザー判断が要る事項

1. **テスト本数 123 → 124**（上表）。plan/PROGRESS の合否ライン読み替え要否。
2. **platform 穴の承認拡張**: CSPRNG（`arc4random_buf`）は承認済み特例として
   `macosArm64Main` のみで実装済み。**同クラスの穴としてファイル IO
   （`HistoryStore.load/save` 用: posix stdio / mkdir / rename）と `HOME` 参照も同じ
   macosArm64Main に置いた**（commonMain は `platform.*` import ゼロを維持・D-7 境界健在。
   public 契約は無変更）。特例承認thisを formal にお願いしたい。
   `P2 で shell 側注入（KeyValueStore 型のような protocol 注入）へ作り替えることも可能。
3. `HistoryStore.defaultDirectory()` の HOME 不在フォールバックは `"."`（相対カレント）にした
   （通常経路は `$HOME`。Swift は非 null 前提でフォールバック自体が異常経路）。

## 挙動一致のための差分吸収（実装判断・kb 行き）

- **charLen**: 指示文に「Swift は unicodeScalars.count でサロゲート 2」とあったが、
  Swift ソース実測は `unicodeScalars.count`（サロゲートペア=**1**、=JS スプレッド）。
  Swift ソースを正とし Kotlin もコードポイント数（サロゲート 1）で実装・テスト一致。
- `AppSettings` 読み取りは Swift の `object as? Int/Double`（NSNumber ブリッジ）寄せ。
  `InMemoryKeyValueStore.double()` は保存済み整数も Double で返す（UserDefaults と同じ方向）。
- `SelfUpdate.decide`: Swift は `URL(string:)+scheme=="https"`。common に URL パーサが無いため
  `startsWith("https://")` で同等防御（大文字スキーム `HTTPS://` だけ差が出るが見送り側に倒れる
  方向は無害。GitHub 実応答は常に小文字）。
- `BatteryDisplay.menuInfo` の `%.1f` 相当は「×10 して +0.5 の floor」（half-up）。
  C の printf（round-half-even）とは理論上のハーフ一致系で差り得るが、常識域の実測値
  （27.025 W → 27.0）では一致。golden テスト通過。
- `history.json` 書き出しは Swift prettyPrinted のレイアウト（`" : "` 区切り・インデント 2・
  `date`,`text` sorted 順）を模写。**ただし Swift JSONEncoder 既定の `\/`（スラッシュ）
  エスケープは出さない**（JS 標準側）。Swift JSONDecoder は `/` をそのまま読めるので
  相互読込は保たれる（テストは Swift 書き込み想定の文字列を織り込んでいないため差は不問）。
- `AppSettings` の per-id キー `shortcut.<id>.<field>`・素キー名は Swift `Key` enum と byte 一致。
- Swift の `trimmingCharacters(.whitespacesAndNewlines/.whitespaces)`（CharacterSet）は
  Kotlin `trim()`（ISWSPACE 全集）と字母集合が違うため、`HistoryStore.add` と
  `PresentationURLString.normalizedBase` は**字母集合を明示**して 1:1（NBSP/全角が落ちる
  `trim()` 既定は使わない）。
- Kotlin `%` は負オペランドで負を返す → 巡回索引は二重 `%` で正へ寄せる（Swift 式と同値）。
- Swift `split(separator:)` は空部分列を省く → `parseVersion` で `filter{it.isNotEmpty()}`。
- `clamp` 汎用: stdlib `max/min` は T:Comparable 総称で無いため比較演算で自前実装。
- K/N の raw string（`"""`）は**最初の改行を含まない Swift multiline と違い先頭 `\n` を含む**
  → pretty golden で 1 バイトズレた（`removePrefix("\n")` で吸収）。**Kotlin → Swift 逆方向の
  golden 移植時も同じ罠**。
- `formatISO8601`: Hinnant civil_from_days の「1-2 月は年 +1」調整漏れで 1 年ズレた
  （round-trip テストで検出）。ISO8601 自前実装時の定番陷阱。

## 契約変更（非）確認

- public シグネチャ変更ゼロ（`Platform.kt` の穴はすべて internal・テストから見えるだけで
  公開面に露出しない）。`DemoMain.kt`（P0 link 検査台）は無変更維持。
- 外部依存追加ゼロ（`build.gradle.kts` は無変更。commonTest の `kotlin("test")` のみ）。

## 残課題（P2 引き継ぎ）

- `KeyValueStore` の macOS 実装（CFPreferences/NSUserDefaults 包み）は shell/bind 側（P2）。
  `AppSettings` は注入待ちの形で完成済み。
- `PasteboardBridge` / `Utility` は契約のみ（Swift と同様、実装はシェル側・P2）。
- `HistoryStore` の save/load は posix IO 穴に依存。シェル注入 IO へ差し替えるなら
  `Platform.kt` の internal 宣言だけを差し替えればよい。

---

## 司会裁定（2026-12-25・レビュー済み）

1. **テスト本数 124**: 承認。swift test 実測 124 を以て合否ラインとする（plan の 123 は試算数字。plan/PROGRESS 更新済み）
2. **platform 穴の拡張**: **承認**。`Platform.kt` internal expect/actual（HOME 参照・posix ファイル IO・`arc4random_buf`）は
   「OS プリミティブの穴」として core 内 macosArm64Main 持込可（commonMain の platform import ゼロ・public 契約無変更が条件、
   両立を確認）。`PasteboardBridge` / `KeyValueStore` のような**機能抽象は引き続き shell 側注入**（境界の線引きは kb-kotlin-native §5 に記載）
3. **`PresentationJSON.intValue`**: **契約変更を司会実施で承認採用** — `Int?` → `Long?`（Swift の Int=64bit と同幅）。
   internal 穴 `longValueOrNull` は廃止し `intValueOrNull(): Long?` に統合。PresentationState 復元経路・テストを追随、
   `:core:macosArm64Test` 124 緑を司会再実行で確認
4. HOME 不在フォールバック `"."`: 承認（異常経路。常経路は `$HOME`）
