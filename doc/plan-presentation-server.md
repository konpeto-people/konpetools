# 計画: プレゼンツール（LT-System）サーバ実装と同居統合（M21・D-16/D-17/D-18）

**仕様書の位置づけ**: LT-System `doc/plan-swift-menubar.md`（P23・2026-12-21 確定）が
サーバ側の仕様書。HTTP/1.1 の切り方・SSE ワイヤフォーマット・認可の 404 同型・
delivers 7 分岐・検証文言など**詳細は P23 を正とし、ここには KonpeTools への
マッピングと差分だけ書く**。リポジトリ同居（フロント・成果物・検査器）は
`doc/plan-lt-port.md`（フェーズ A）が済んでいる前提。

## P23（単体 `lts.app` 前提）→ KonpeTools（単一アプリ）の差分マッピング

| P23 の形 | KonpeTools での形 | 理由 |
|---|---|---|
| 別アプリ `lts.app`（MenuBarExtra + popover） | **KonpeTools の Utility モジュール**。既存 NSStatusItem メニューに「プレゼンツール起動」トグル + 稼働時項目を追加。設定は**設定ウィンドウの新タブ** | D-9（1 アプリ集約）/ D-18。TCC・ファイアウォール許可・LaunchAgent が 1 セットで済む |
| `MenuBarExtra(.window)` popover（SwiftUI） | **不採用**。メニュー項目化（参加者 URL コピー・司会画面を開く・funnel 開閉・続きを再開・保存）。**URL/QR の完全体は司会画面のモーダルが唯一の面**（★QR 拡大は既に実装済み）。メニューに QR を重複実装しない | D-3（AppKit 固定）・P20 の「ボタン 2 個病」教訓 |
| `apps/menubar/` SwiftPM 実行ファイル + `scripts/build-app.sh` | `Core/Sources/KonpeToolsCore/`（LTCore 相当）+ `Sources/`（LTServer・UI 相当、同期グループ）。ビルドは既存 `scripts/build.sh` のみ | 二重のビルド系を作らない。`swift test --package-path Core` が唯一のテスト口 |
| 終了時保存の終了経路 3 つ（SIGTERM・メニュー・applicationShouldTerminate） | 同じ 3 経路 + **トグル OFF** を加えた 1 関数集約。多重発火ガード `closing` | LSUIElement 常駐でも SIGTERM/終了は来る。加えて**クラッシュ時は funnel が開いたまま残る**ので、funnel 開試行を UserDefaults に残し次回起動時に赤警告（P23 §7.2 の app 版強化） |
| 起動ブロック（tty のとき stdout） | 維持。加えて **`--lt-serve` ヘッドレスモード**（メニュー UI なしでサーバのみ）。`check:start` の `CHECK_BIN` とデバッグ裏口は `.app/Contents/MacOS/KonpeTools --lt-serve` を叩く | 単一アプリなので検査が「lts 単体実行」ができない。同じ契約を守る入口を作る |
| 既定保存先 `~/Library/Application Support/LTSystem/` | `~/Library/Application Support/KonpeTools/presentation/autosave.json`（**既定値は Core に集約**・散在リテラル禁止） | agents.md 規約 |
| スリープ対策を常時 | **トグル ON 期間だけ** `IOPMAssertion ×2` + `beginActivity(.latencyCritical)`。OFF で解除 | KonpeTools は常駐甜品。プレゼンしていない時に会場 Mac を眠らせない理由がない |
| `THIRD-PARTY-NOTICES.md`（lts.zip 用） | `Resources/THIRD-PARTY-NOTICES.md` を .app に同梱。**KonpeTools の zip 配布（R1/R6・repo public）で react 系 MIT の表記は必須になった** | D-17。同梱物が増えたときの表記口もここで固定 |
| 環境変数（PORT / AUTOSAVE / PUBLIC_BASE_URL 等） | env 上書きは**検査互換のため維持**（env > 設定 > Core 既定）。運用者の設定は**プレゼンツールタブ**（ポート・base URL・funnel・autosave・自動で司会を開く・レート制限） | ユーザー方針「オプションは全部設定画面のタブ」。env は検査・上級者用に残す |

## 配置（D-7 の境界）

```
Core（AppKit/ネットワーク非 import・swift test で検証）
├─ PresentationModels.swift     … Session/Topic/Item/Onair/Control/Share/Snapshot + Codable（JSON キーは shared/index.ts と一致必須・P23 §1.1）
├─ PresentationValidate.swift   … line() 1 本 + LIMITS。grapheme 数え・エラー文言ごと移植（P23 §1.2）
├─ PresentationState.swift      … emit/relay/framesSince + 変更関数一式 + toSnapshot/fromSnapshot。**関数名は仕様書なのでリネームしない**（P23 §1.3）
├─ PresentationAuth.swift       … roleOf・定数時間比較（XOR 畳み込み自前）（P23 §1.4）
├─ PresentationQR.swift         … QR 行列（[[Bool]]）を受け取る**SVG 文字列生成のみ**（純粋。生成自体はシェル）
├─ PresentationSettings.swift   … タブのオプション群（AppSettings の生値保持・clamp・既定値集約）
└─ Tests: state.test.ts + shared/index.test.ts の 1:1 ポート + snapshot golden（TS 実出力を読み込ませる）

Sources（シェル: OS 統合・UI）
├─ PresentationModule.swift     … Utility 実装（id `presentation`）。メニュー出稿 + 設定タブ出稿 + ライフサイクル（トグル→サーバ start/stop→アサーション張替）
├─ PresentationServer.swift     … NWListener + 自作 HTTP/1.1（keep-alive なし・404 同型・ヘッダ 8KB・body 4096/32768）（P23 §2）
├─ PresentationRouter.swift     … (method, pattern, roles) テーブル。split("/") だけで素片を取る（P23 §2.2）
├─ PresentationSSE.swift        … chunked frame・heartbeat 20s・relay 無 id・delivers 7 分岐（P23 §3）
├─ PresentationStatic.swift     … Bundle の PresentationWeb 3 個 + WEB_DIST 上書き + gzip（Compression）（P23 §4.4）
├─ PresentationQRImage.swift    … CIQRCodeGenerator → 行列 →（SVG 文字列は Core へ／NSImage はシェル）（P23 §4.3）
└─ PresentationSystem.swift     … tailscale 探索順・open・LAN IP（getifaddrs）・IOPM/ION、起動ブロック printf（P23 §4.1/§4.2/§7）
```

**スレッドモデル**: P23 どおり**直列 dispatch queue 1 本**（ロック禁止）。メニュー更新・
ラベルの状態点だけはメインスレッドへ hop。前提は「参加者 30 台 + 上映 + 司会」。

## フェーズと完了条件（各フェーズ末に緑）

**S0 spike は作らない（ユーザー決定 2026-12-22）**。設計を変えるほど安い QR 行列計測は
実施済み（`kb-presentation.md` §7・PASS）。funnel / App Nap / 初回許可は「実物でしか忠実に
測れない」ので、対応フェーズで**実装した実サーバ**で測る（spike は作って測る対象をズラす）。

- **P-A（設計ゲート）— 済**: QR 行列 extent を実測（1 extent=1px=1モジュール・quiet zone 内蔵、
  PNG 撤退案は不要と確定 → `kb-presentation.md` §7）。会場 Mac は macOS 15+ 確認済み（下記リスク）。
  NWListener 最小 HTTP の「3 画面が動くか」は P-C に畳む（最小 HTTP が実装本体とほぼ同じ）
- **P-B（S1 LTCore）— 済（2026-12-22）**: Core の Presentation*（Models/State/Validate/Random/JSONEncode）+ XCTest 全ケース緑（`swift test` 113 個 0 失敗）+ snapshot golden（TS `JSON.stringify` と byte 一致）。state.ts 実測差分は `kb-presentation.md` §8
- **P-C（S2 API）— 済（自動検証 2026-12-22）**: シェルの Server/Router/SSE/Static/QR + `--lt-serve`。
  `scripts/lt-check/check-api.sh` **176 項目緑**（QR byte 一致 1 項目は `check-qr-decode.swift`（Vision 復号）へ差し替え済み）。
  この際の実測はまり所（配列 pattern・Network API 改版等）は `kb-swift64.md`。
  **残実測（実機）**: 初回 listen のアプリファイアウォール/ローカルネットワーク許可を
  正式署名ビルドで実測し、結果と手順を README へ（`--lt-serve` があれば GUI で叩ける）
- **P-D（S3 ライフサイクル）— 済（自動検証 2026-12-22）**: base 解決（自動 LAN IP + サブネットマスク表示）・
  funnel（`tailscale` subprocess・失敗しても落とさない・終了時 reset）・電源警告（pmset）・
  autosave 60s / resume（base をその回へ差し替え・share=off に戻す）・**終了 1 経路**
  （SIGINT/SIGTERM → save → funnel reset → exit、トグル OFF も同じ経路）・`--open/--no-open/--resume`。
  `check-start.ts` は **49 項目緑**（`--lt-serve` 対象へ書き換え。bun 専用の `.env` 節は env 変数版へ。
  plan 記載の「50 項目」は実測 49 に更新）。新 `check-interop.sh` **29 項目緑**
  （TS autosave→Swift resume・Swift autosave→TS resume の往復 + export form + 201 契約）。
  **ターミナル QR 描画は撤退**（ユーザー決定 2026-12-22 → D-19。QR の実体は qr.svg で Vision 検査が担保）。
  **残実測（実機）**: 実 funnel 越し 30 分無音 SSE 生存と App Nap 30 分 heartbeat
- **P-E（S4 統合 UI）— 済（自動検証 2026-12-22）**: メニュー「プレゼンツール…」サブメニュー
  （起動/停止・参加者 URL コピー・司会を localhost で開く・funnel 開閉・続きを再開・いま保存・
  `PresentationRuntime` がスリープ防止をトグル ON 期間のみ保持）・設定タブ「プレゼンツール」
  （ポート・base URL・autosave・自動 open。**次回起動反映**）・`Resources/THIRD-PARTY-NOTICES.md`
  を .app に同梱（pbxproj 登録・**ビルド成果物への同梱を確認済み**）。
  自動検証: build 緑・`swift test` 113/0・check-start 49/0・check-api 176/0・interop 29/0・
  GUI 起動スモーク（クラッシュなし）。
  **残実測（実機）**: メニュー操作の GUI 確認（トグル開始→司会自動 open→停止で保存）と
  `check-browser.ts`（Swift サーバ対象へ移植済み）の**Terminal.app 実行**
  （headless Chrome はエージェント用シェルでは CDP が立たないことを再実測）
- **P-E 実機フィードバック第 1 巡（2026-12-22・5 件対応済）**: ①base URL 入力拡大 +
  編集メニューでコピペ可能化 ②funnel を非同期化（freeze 解消）+ tailscale タイムアウト +
  `applicationWillTerminate` に保存・funnel 閉じ + kill -9 対策の証跡フラグ（実証 1/0）
  ③GUI の autosave 撤退（D-20）④「いま保存する」→「保存」⑤メニューは短文操作のみ・
  状態/警告は起動ダイアログへ。詳細 `kb-presentation.md` §10。**再実機確認待ち**
- **P-F（S5 実働・切替）**: 当日相当 1 座談会を KonpeTools で通す（load.ts・30 分共有・字幕込み・
  SSE drift ±300ms）→ LT-System の TS サーバ退役・**LT-System リポジトリアーカイブ**。
  知見の写し残しを `kb-presentation.md` に最終反映

✅ はユーザー実機確認 OK を受けてから（progress-flow）。

## リスク

- **会場 Mac と deployment target**: konpetools は **macOS 15.0 固定**。ユーザー確認済み（2026-12-22
  「15.0 でよい」）→ **リスク解消**。P23 の「会場 Mac は全部 14」想定は起用側が 15+ なので問題ない
- **ポート 8787 競合**: bun 版 `lts` や他アプリとの衝突。トグルはバインド失敗を赤で出す
  （HotKeyCenter の failedIDs と同じ発想）。設定タブでポート変更可
- **クラッシュ時 funnel 取り残し**: 唯一の公共安全側。終了 1 経路を通らない死亡経路は
  「開いた試行」の永続フラグ + 次回起動時赤警告 + `tailscale funnel --reset` 手順表示で受ける
- **初回ファイアウォール/ローカルネットワーク許可**: 正式署名 + 安定 bundle ID で 1 回許可は
  永続する見込み（D-16 の利点）。実測して手順を README に書く（S0-4 相当）
- **Core 境界（D-7）**: NWListener/CoreImage はシェル側のみ。Core は行列と SVG 文字列しか知らない。
  「LTServer を Core に入れたい」欲が出たら却下して記録する
- **XCTest 移植の取りこぼし**: P23 §6 の interop（同一 fixture で TS/Swift 同出力）で受ける。
  `bun test` は TS サーバ退役まで併走
- **表記漏れ**: react 系 MIT を THIRD-PARTY-NOTICES.md に入れないまま zip 配布しない
  （P-E の完了条件に明記済み）

## P-E 追加: 実環境 tailscale テストと検査台本の修正（2026-12-22）

**目的**: serve 設定が空 + tailscale GUI（1.106.7）が入った実環境で funnel 全循環を実測し、
そこで出た検査台本のズレと banner 表示の不正確を直す。

**実測済みの結果**（詳細 `kb-presentation.md` §12）: 実 funnel 全循環 green。
失敗 2 件はアプリ本体でなく (1) 検査がユーザー設定（UserDefaults）を隔離していない
(2) 検査が P22 のマイク行追加でズレた行 index を見ている、の 2 つ。

**手順**:
1. `scripts/lt-check/check-browser.ts`: モーダルの行を **index でなくラベルで特定**し、
   行数期待を 3 → 4（参加者/上映/マイク/司会）へ。トグル後 3 行期待も 4 へ
2. `scripts/lt-check/check-start.ts`: `boot()` が **UserDefaults の argument domain**
   （`-presentationBaseURL ""`）で設定タブの値を空上書きし、機械非依存にする。
   ※当初計画の HOME 一時ディレクトリ隔離は **cfprefsd が UID+bundle ID で cache するため
   効かないことを実測で確認**し、argument domain 方式へ差し替え（`kb-presentation.md` §12）。
   check-browser の起動手順ヘッダにも同じ隔離を明記
3. `Sources/PresentationServe.swift`: `resolveBase` に由来（origin）を渡す。設定値に
   フォールバックしたとき banner が「環境変数 の PUBLIC_BASE_URL」と嘘を表示する
   （トラブル時のにせ原因になる）。GUI 呼び出し 2 箇所も「設定タブの base URL」に
4. （実施中に出た追加）check-browser のコピー検査を **CDP trusted クリック**化。
   synthetic な `el.click()` は user activation を作らず clipboard が黙って失敗した（§12）

**完了条件**: build-check 緑。build-check 品で check-start 49/0・check-browser 完走（クラッシュ無し）、
check-api 176/0 維持。由来表示が実環境 repro で「設定タブの base URL」になる。
✅ はユーザー実機確認待ち。→ **自動検証はすべて達成**（check-start 49/0・check-browser 24/0・
check-api 176/0・repro で「設定タブの base URL」確認済・2026-12-22）

**リスク**: check-browser の clipboard 検査は headless Chrome の挙動依存だった（trusted クリックで解消、実測）。
check-browser の行数変更はフロント変更を伴わない（台本側の追随のみ）。

## 参照

- LT-System `doc/plan-swift-menubar.md`（P23）= サーバ仕様の正
- LT-System `doc/kb-auth-url-token.md` / `kb-start-script.md` / `kb-tailscale-funnel.md`（P23 §11 のとおり Swift 版でもそのまま効く。フェーズ A で `doc/kb-presentation.md` に写す）
- `doc/plan-lt-port.md`（フェーズ A・同居）/ D-16 / D-17 / D-18
