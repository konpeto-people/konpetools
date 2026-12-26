# plan: Kotlin/Native 再構築（サブエージェント 3 体並列）

前提試算: `doc/feasibility-kotlin-native.md`（48/48 Kotlin 化可・工数 3〜5 人月・Footprint +1.5〜2 倍）。
本 plan は「1 人が 3〜5 ヶ月直列」を **3 体並列で実工期 6〜8 週**に圧縮する分担設計。
スコープは macosArm64 単一ターゲット・純 Kotlin/Native。Swift 実装は差し替え完了まで生かす（並走）。

## 目的

- KonpeTools を Kotlin/Native（macosArm64・外部依存ゼロ）で再構築し、現行 Swift 版と同等機能・
  常駐実測 Footprint ≤35MB・CPU avg ≤0.2% を達成する
- サブエージェント 3 体を**所有ディレクトリ排他**で走らせ、統合は司会（本体セッション）だけがやる
  ことで競合と再ビルド待ちを最小化する

## 分担の鉄則（競合回避）

| ルール | 内容 |
|---|---|
| 所有権 | 各エージェントは自分の所有 path 以外**編集禁止**。ルートファイル（`settings.gradle.kts`・`gradle.properties`・`scripts/kn-*`）は司会専用 |
| 依存禁止 | P1 中、`:ui`/`:bind` は `:core` に依存しない（デモは自己完結）。core との結合は P2 で司会がやる |
| 契約凍結 | Core の public 面（`Utility`/`PasteboardBridge` 等 protocol 群）は Swift 側を正とし、P0 で司会が Kotlin インターフェース骨格（スタブ）を先に置き、3 体の契約書にする |
| ビルド競合 | Gradle daemon を共有すると link 時にロック待ちが起きる。エージェントには `--no-daemon` か `org.gradle.jvmargs` 分離を指示、link 系タスクは原則司会の統合時点で通す |
| 提出物 | 各体「コード + 自己検証コマンド + 結果ログ」。✅ 判定（実機確認）はユーザーのみ（progress-flow 準守） |
| 作業場 | 同一ブランチ `refactor/kotlinMultiPlatform` 上で path 排他。エージェント並列度が上がって競合したら worktree 分割へ切り替え（`worktree_create`） |

## 構成（新設・Swift 側には触らない）

```
Kmp/
  settings.gradle.kts        # 司会専用
  core/       # A: 純 Kotlin ロジック + kotlin.test
  bind/       # B: cinterop .def 4 個 + 検証用デモ実行ファイル
  ui/         # C: AppKit interop UI + .app バンドル/署名スクリプト
  shell/      # P2: 結合本体（司会が所有、P2 から A/B/C が領域別に参加）
```

## フェーズ

### P0 足場（司会単独・約 1 日）— 3 体の前提を先に固める

- Gradle + Kotlin（macosArm64 `binary(executable)`）3 モジュールスタブ、`scripts/kn-build.sh`
  （開発シェルは ad-hoc・`build-check/` 相当へ。正式署名は従来どおり GUI セッション制約 = kb-signing-tcc）
- 最小 main が「起動して終了する」まで。**ここが緑になるまで 3 体起動しない**
- Core public 面の Kotlin スタブ（contract）を `core/api` に配置
- 完了条件: `kn-build.sh` 緑・スタブ 3 モジュール link 通る・contract コンパイル可

### P1 並列 3 体（約 2〜3 週・ここが圧縮の本体）

**エージェント A「core」**（所有: `Kmp/core/`）
- Swift Core 14 ファイル 2,048 LOC を Kotlin へ。`AppSettings` の UserDefaults → CFPreferences 直叩き
- `swift test` **124 本**（plan 策定時の試算 123 は実測で 124 に修正・kb-kotlin-native §4）を **1 対 1 で kotlin.test へ移管**（本数の一致が合否ライン）
- 完了条件: `:core` ビルド緑・テスト 124 本緑・presentation JSON の golden（TS 互換）が Swift 版と byte 一致

**エージェント B「binders」**（所有: `Kmp/bind/`）
- cinterop .def 4 個 + 自己検証デモ（各 1 実行ファイル）:
  ① Carbon `RegisterEventHotKey`＋コールバック ② AX focused window の position/size 読み取り
  ③ IOKit ps の TimeRemaining 読み ④ BSD socket で `connection: close` HTTP/1.1 エコー
- 検証はスクリプト化（②は TextEdit、④は curl）。①は実機キー入力が必要なのでログ提出まで
- 完了条件: 4 デモの実測ログ（キー発火・AX 座標・残時間・HTTP 200）が揃う。
  CFTypeRef のリーク無し（②③をループして growth 確認）

**エージェント C「ui」**（所有: `Kmp/ui/`・`scripts/kn-bundle.sh`）
- NSStatusItem+NSMenu・設定ウィンドウ（タブ+GridView 相当）・履歴リスト・録音部品（局所イベント監視）
  を AppKit interop で。ショートカット 1 つで「メニュー表示→窓開閉→終了」するデモアプ
- .app バンドルスクリプト（Info.plist 流用・`LSUIElement`）と ad-hoc/正式の 2 経路
- 完了条件: デモアプが実機で操作できる動画 or ログ。バンドル .app が Gatekeeper 前提の解凍運用で起動

**司会（並行）** — lt-check / measure-load を Kotlin バイナリへ向け替える設計（`BASE`/`LOG` 口は流用）、
R2/R8 の Swift 側残クローズは本 series と独立に進めてよい

### P2 結合・機能移植（約 3〜4 週・司会統合 + 3 体を機能単位で再投入）

**P2 開始時追加取り決め（2026-12-26・司会）**:
- **shell 内の path 排他はパッケージ単位**: `shell/` 直下（main・結線シーム・登録センター）と
  `settings.gradle.kts` / `shell/build.gradle.kts` は司会専用。参加領域は
  `shell/presentation/`=A・`shell/system/`=B・`shell/uimods/`=C。互いのパッケージに手を入れない
- **足場実績（2026-12-26 司会）**: `:shell` 新設・`konpeShell` 1 実行ファイルに
  :core+:bind+:ui を結線して link 緑。`:core` の純関数を実呼び出しでクロスモジュール解決確認
- **検査台向け替え設計（司会並行・`BASE`/`LOG` 口は流用）**:
  ① `check-api.sh` 180 本 → `konpeShell --lt-serve`（kexe 直接起動・stdout を LOG ファイルへ、
  `--port`/`--state` 等の引数口は Swift 版と同一に寄せる）② `check-start.ts` 52 本 → 起動対象を
  konpeShell に。偽 tailscale/pmset 差し替えと fake HOME/UserDefaults 分離は踏襲
   （**2026-12-26 環境ポリシー: funnel 禁止 — 実 tailscale serve/funnel は検証でも実行しない。**
   funnel 項目は偽 tailscale スタブのみで決定的に検証し、実機疎通は待機項目に載せない・kb-presentation §2）
  ③ `measure-load.sh` → konpeShell 常駐で Footprint ≤35MB・CPU avg ≤0.2%
  ④ `check-web-artifact.sh` → フロント成果物（`Resources/PresentationWeb`）はそのまま同梱、差分ゼロ
- **R8 の教訓を Kotlin 側に先行移植**: listen 失敗は `start()` の同期 throw に寄せる
  （NWListener の非同期 `.failed` 握りつぶし競合は BSD socket 起点なら起きにくいが、
  「bind 失敗=即エラー・競合解消後に再投入 OK」の契約は check-start 52 本が要求する）

- `shell/main` が core+bind+ui を結線。**移植順は現行の機能依存と同じ**:
  クリップボード記録 → ホットキー → 履歴パネル+⌘V → タイル → バッテリー → 設定 → LaunchAgent/Updater → プレゼンサーバ
- 再分担: A=プレゼンロジック/SSE/funnel・B=システム機能（AX タイル・IOKit・LaunchAgent）・C=設定窓/履歴パネル UI
- 検査台向け替え: `check-api.sh` 180 本・`check-start.ts` 52 本・`check-web-artifact` 差分ゼロが
  **Kotlin バイナリに対して**緑。`measure-load.sh` で Footprint ≤35MB・CPU avg ≤0.2% 実測
- 完了条件: lt-check 全緑 + 常駐実測合格 + 全機能のデモが現行 Swift 版と横並びで動く

### P3 切替・リリース（約 1 週・ユーザー実機関門）

- bundle ID・署名 ID 維持で差し替え、TCC 再許可 1 回を見込んで実機確認（ユーザー）
- D-14 読み替え: bump 対象を pbxproj → `Kmp/gradle.properties` へ（Actions 修正）、`build.sh` は Kotlin 版へ
- 完了条件: v0.X.0 の Kotlin 版が Releases から配布でき、実機確認 OK を受けたら旧 Swift 実装を退避
  （即削除せず tag 遺置）

## リスクと緩和

| リスク | 緩和 |
|---|---|
| cinterop が動かず B が溶かす（最大リスク） | P1 の B は「デモ 1 個緑ずつ」の小刻み提出。4 個全部が壁なら ①②③ を FFI 直呼び（`useLibrary` なし）に切替 |
| K/N interop のretain cycle・解放クラッシュ | B/C のデモにループ検証を必須化。lldb 手順を kb 化して共有 |
| Gradle 共有キャッシュのロック待ち | `--no-daemon` 指示 + link は司会統合時に集中 |
| 3 体が別々の「Utility 像」を作ってしまう | P0 の contract スタブを凍結。変更は司会承認のみ |
| pbxproj 側とActions の二重管理 | 切替完了まで **Swift 版が正**。Kmp/ は CI で build 緑だけ確認、リリース系 workflow は触らない |
| TCC 消え | bundle ID・署名 ID 不変を絶対条件化（D-2/kb-signing-tcc）。切替は P3 で一度にやる |
| エージェント成果が AGENTS.md 逸脱（外部依存・英語コメント混乱） | 各体起動 prompt に「外部依存ゼロ・public に日本語 ///」を明記、司会がレビュー gate |

## 完了条件（全体）

1. `Kmp/` 産の .app で全機能（クリップボード・タイル・バッテリー・設定・プレゼン）が現行同等に動く
2. `swift test` 124（実測）→ `kotlin.test` 124 緑、lt-check（api 180 / start 52）が Kotlin バイナリで緑
3. `measure-load.sh`: Footprint ≤35MB・CPU avg ≤0.2%
4. ユーザー実機確認 OK → ✅（progress-flow 準守。✅ はユーザー判定のみ）
