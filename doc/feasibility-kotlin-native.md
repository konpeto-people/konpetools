# feasibility: Kotlin/Native 再構築（macosArm64 単一ターゲット）試算

2026-12-25 試算。動機は「マルチプラットフォームが欲しい」ではなく **Kotlin で書きたい**（ユーザー希望）。
そのため `commonMain`/expect-actual の多重展開は捨て、**単一 `macosArm64` ターゲット・純 Kotlin/Native 実行ファイル**
（Gradle `kotlin { macosArm64 { binaries { executable() } } }`）を前提とする。
JVM 系 KMP（Compose Desktop 等）は後述の理由で除外。

## 0. 前提の実測値（本試算の基準）

- 棚卸し（`find`・`wc -l` 実測・2026-12-25）:
  Swift 計 **48 ファイル / 9,585 LOC**
  - `Core/Sources` 14 / 2,048・`Core` tests 12 / 2,046（OS 非依存）
  - `Sources/`（macOS シェル）21 / 5,460
  - Web フロント（`Web/presentation` TS 9 本）と scripts は移行対象外・そのまま
- 常駐実測: kb-residency（v0.3.0 Release 全モジュール ON）**Footprint 12MB・RSS 44MB・CPU avg 0.03%**。
  本試算当日の Debug 起動直後実測 Footprint 22MB・CPU 0.0%（Release 実測を正とする）
- UI は xib/storyboard ゼロ・純コード構築 AppKit（`grep` で確認）。これが移植素性の良さの根拠

## 1. Kotlin で書けるファイル数：48 / 48（100%）

| 区分 | ファイル / LOC | 移植性質 | 見込み工期 |
|---|---|---|---|
| Core + tests | 26 / 4,094 | 機械変換。XCTest → `kotlin.test`。`AppSettings` の UserDefaults 部だけ CFPreferences を薄く包る | 1〜2 週 |
| HTTP・プレゼンロジック（PresentationServer/Serve/API/Runtime/Module/DiagLog/AppIdentity） | 7 / 2,075 | NWListener → 素の BSD socket（`platform.posix`）載せ替え。JSON は `PresentationJSONEncode` 相当を自前維持で外部依存ゼロ | 1 週 |
| UI（AppDelegate/SettingsWindow/HistoryPanel/ShortcutRecorder/main） | 5 / 1,616 | AppKit を ObjC interop 直呼び。`@ObjCAction`・delegate subclass・NSMenu validation すべて書ける | 1〜1.5 ヶ月 |
| システム統合（TilingCenter=AX・HotKeyCenter=Carbon・PasteEngine=CGEvent・BatteryCenter=IOKit・LaunchAgent/Updater/QR） | 8 / 1,705 | cinterop 定義（.def）自作 4 個: Carbon(HIToolbox) / ApplicationServices(AXUIElement+CGEvent) / IOKit(ps+pwr_mgt)。QR は `platform.CoreImage` で済む | 1〜1.5 ヶ月 |

- Info.plist / LaunchAgent plist / Web(TS) / scripts / GitHub Actions は Kotlin 化対象外（そのまま流用、bump 先のみ変更）
- 「他プラットフォームで再利用可能」は Core の 26 ファイル（約 43%）だけだが、
  単一ターゲット前提ではそれは問題にならない（D-7 の境界は Kotlin 側の source set / module 分割で模倣）
- **外部依存ゼロ原則（D-1）は維持可能**: socket・JSON・QR までネイティブ API と自前で揃う

## 2. ネイティブ UI の大変さ：3.5 / 5（5=不可能）

- 面倒の本体は UI ではなく **cinterop バインダ 4 個**。壁になるのは
  .def 定義・AX API の CFTypeRef メモリ管理・Carbon イベントコールバックのトランポリン
- AppKit interop は地味に面倒だが壊れていない。代价として **SwiftUI・IB・プレビューは永久に無い**。
  本アプリの UI 規模（ステータスメニュー 1・設定窓・履歴パネル・録音部品）なら十分足りる
- Compose Multiplatform は採用不可: macOS **ネイティブ**ターゲットは本番水準でなく（2026 時点で iOS/Android/Desktop-JVM/Web が本番）、
  Desktop=JVM は下記リソースと JNI/JNA 強制で D-1 に反する。メニューバーアプリの **NSMenu 自体は Compose に置換できない**
- ビルド/署名の土台が変わる: pbxproj → Gradle + .app バンドルスクリプト + codesign。
  **GUI セッション・login 鍵束制約（kb-signing-tcc）は Kotlin でもそのまま残る**
- リリース採番（D-14）は「pbxproj `MARKETING_VERSION` bump」→「`gradle.properties` bump」に読み替え
- TCC は bundle ID + 署名 ID 紐付（kb-signing-tcc）。`app.konpeto.konpetools` と署名 ID を維持すれば続く見込みだが、
  全面再構築ビルドなので**再許可 1 回は見積もる**

**総工数: 3〜5 人月**（週末移植なら半年〜1 年）。
推奨手順: Core を先に Kotlin 化して `swift test` 相当を緑に → shell を cinterop ごと段階移植（挟み撃ち）。

## 3. リソース増分見込み（実用圏内）

| | 現行（実測） | Kotlin/Native 見込み |
|---|---|---|
| Footprint | 12MB（Release・全モジュール ON） | **20〜35MB（+1.5〜2 倍）**。GC ヒープとランタイム静的領域の +10〜30MB |
| アイドル CPU | avg 0.03% | 0〜0.2%。実負荷はクリップボードポーリングと listen なので言語差は実質ゼロ |
| 起動 | 即時 | +50〜150ms（常駐なので無視可） |
| バイナリ / 配布 zip | 約 5MB | 10〜20MB |

JVM 系（Footprint 150〜300MB・7〜13 倍、GC ポーズ、+1〜3s 起動）は常駐メニューバーアプリに構造的に不向きで除外。

## 4. 判定

- マルチプラットフォームの回収価値はほぼゼロ（iPad は D-7/D-8 のとおり裏監視・ホットキー・注入・タイル全て不可の別シェル）。
  **判断基準は「Kotlin で書くこと自体の価値」に尽きる**
- その観点では移植先として良い部類: UI が小さく純コード構築・外部依存ゼロが維持できる・
  テスト 4,000 行が丸ごと Kotlin の回帰保証に化ける・リソース増分は常駐として許容範囲
- リスクは UI より **cinterop とビルド/署名の土台**に集中。ここが計画（plan-*.md）で先に潰すべき部分
- 着工するなら `feature/` でなく独立リファクタリング系列で、Core → socket → cinterop → UI の順に
  Swift 実装を生かしたまま段階検証する（既存 lt-check / measure-load 検査台を Kotlin バイナリへ向け替える設計も計画に含める）
