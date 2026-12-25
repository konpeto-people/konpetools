# KonpeTools 設計

macOS 常駐の**自前ユーティリティ・スイーツアプリ**。これまで Rectangle / Maccy 等の
個別ツールでやっていたことを、メニューバーアイコン 1 個・権限 1 セット・
LaunchAgent 1 本の単一アプリにモジュールとして集約する。

**当面のモジュール: クリップボード履歴（⌘⌥V で履歴を辿って入力）と
ウィンドウタイル（M5・Rectangle 的）。以降「次も自作する」前提でモジュール登録制。**

**方針: 外部依存ゼロ・ネイティブ API だけで軽く安定に。履歴モデル等は
プラットフォーム非依存の共有コア（`Core/`）に置き、将来 iPad シェルを
乗せられる境界にする。**

## 選定記録（`D-*`。ハブは本節）

| # | 選定事項 | 採用 | 却下と理由 |
|---|---|---|---|
| D-1 | 実装言語 | **Swift** | Rust は objc2 経由のボイラープレートが多く cargo 未導入、Go は macOS UI バインドがニッチ。NSPasteboard / NSStatusItem / AXUIElement / CGEvent が第一級なのは Swift のみ。本マシン導入済み（Swift 6.4 / Xcode 27.2 実測） |
| D-2 | ビルド | **Xcode プロジェクト**（`KonpeTools.xcodeproj`）+ ローカルパッケージ `Core/` | SPM + スクリプトは ad-hoc 再署名のたびに TCC 権限が切れる落とし穴がある（権限は bundle ID + 署名 ID 紐付）。Xcode 主体で署名 ID を安定させる。Core だけ Package.swift で境界を作り、将来 iPad 側プロジェクトからも同じ Package を引けるようにする |
| D-3 | UI | **AppKit**（NSStatusItem + NSPanel/NSPopover） | SwiftUI `MenuBarExtra` はホットキー・フォーカス・NSPanel 制御が弱い。「安定」要件から AppKit 固定 |
| D-4 | 保存 | **JSON 1 ファイル**（`~/Library/Application Support/KonpeTools/history.json`） | SQLite はボイラープレート増。数百件の書き換えなら JSON 十分。実測で苦しくなるまで変えない |
| D-5 | 履歴検知 | **NSPasteboard.changeCount ポーリング**（0.5s） | プライベート API / dataProvider は不安定。Maccy 等実証済みの定石、アイドルコスト無視可 |
| D-6 | グローバルショートカット | **Carbon `RegisterEventHotKey`**（スイーツ全体で HotKeyCenter 1 個が管理） | NSEvent global monitor は要アクセシビリティ。Carbon は権限不要で安定。⌘V 送出（CGEvent）だけアクセシビリティ必須 |
| D-7 | コード構成 | **共有コア + プラットフォームシェル**（`Core/` は AppKit/UIKit を import しない静的ライブラリ。OS 差分は protocol で shells 側実装） | 単一 Target 全入れは iPad 乗せ時に物理分離のコスト。境界を import で機械的に担保する。iPadOS は裏監視・グローバルホットキー・他アプリ注入が全て不可のためキーボード拡張という別シェルになる |
| D-8 | ウィンドウタイル | **macOS のみ M5**。アクセシビリティ API（AX position/size）+ D-6 のホットキー。iPadOS は実装不可で非ゴール | 調査 `doc/feasibility-window-tiling.md`。macOS 15+ ネイティブタイルが半/4 分割を already covered → 自前の価値は 3 分割以上・ディスプレイ間・連打循環・統一ショートカット系に絞る。iPadOS はウィンドウ操作 API 非公開（iPadOS 26 でも）。権限が⌘V と同一 1 個で済むので同載コスト低 |
| D-9 | アプリ集約 | **1 アプリ・モジュール登録制**（`Utility` protocol）。アプリ名 **KonpeTools**、bundle ID `app.konpeto.konpetools`（初回権限許可前に確定） | ツールごとに別アプリは TCC 権限・LaunchAgent plist・常駐プロセス・メニューバーアイコンが倍数になり「軽量」要件に反する。欠点（1 クラッシュで全体）はモジュール間は純粋なデータ経由に抑えて緩和。名前を先に決めたのは bundle ID が TCC 紐付で後から安く改名できないため |
| D-10 | ⌘V 自動送出の時期 | **M4（正式署名後）に実施**。M2 は「⌘⌥V でパネル・選べば貼付板に戻る」まで（無権限で完結） | CGEvent ⌘V 送出はアクセシビリティ権限が要るが、AGENTS.md により ad-hoc 署名で権限を取らない（正式署名へ切替時に許可が消えるため）。M2 で先に取ると必ず 1 回やり直しになるので、M4 で正式署名→権限→送出の順にまとめる。M2 の UX「選んでから自分で ⌘V」は panel を nonactivating にすればフォーカスが元のアプリに残り成立する |
| D-11 | 設定の表現 | Core `AppSettings` は UserDefaults に**生整数**で保持（shortcutKeyCode / shortcutModifiers）。解釈（Carbon 等）はシェル責任 | Core に Carbon の型や定数を漏らすと D-7 の「OS 差分の唯一の穴」が増える。数値だけ持たせて意味はプラットフォーム側が決める形にすれば、iPad 側は別の解釈（キーボード拡張のショートカット案）を同じ枠に載せられる。clamp は Core がやる（壊れた値でも落ちない） |
| D-12 | LaunchAgent の形 | ラベル=bundle ID、`RunAtLoad=true`、**`KeepAlive=false`**。二重起動ガードは NSRunningApplication（同一 bundle ID が他にいれば終了） | KeepAlive を on にするとクラッシュループが無限再起動になる。甜品は「落ちてたら止まる」の方が被害が小さい。常駐の要否・スロートルは実測してから（M4 で常駐リソース実測）。ガードは完璧なロックではなくほぼ同時起動の競合は運任せだが、実害が出ない限りこれで足りない |
| D-13 | タイルのキー配線 | **⌘ 矢印のグローバル直取り**（⌘←/→ 半・⌘⌃←/→ 上1/4・⌘⇧←/→ 下1/4・⌘↑ 最大化）。ユーザー指定・自覚済 2026-12-19 | Carbon グローバル登録は前面アプリにキーを渡さないので、⌘←/→（行頭/行末カーソル）・⌘⇧←/→（行頭/行末まで選択）・⌘↑（Finder 親フォルダ）が全アプリで死ぬ。代替（⌃⌥ 系・Rectangle 方式）を提示したが「指定どおりで OK」の明言あり。設計上の穴だと残すため記録する。他アプリのグローバルキーとの衝突は HotKeyCenter の failedIDs で可視化される |
| D-14 | バージョン採番と公開順序 | PR ラベル（release-drafter・ブランチ名から自動）→ main マージで **Action が pbxproj の MARKETING_VERSION を sed bump** → ドラフト Release 更新 → 人が Publish（タグ確定）→ ローカル `./scripts/build.sh Release` → `gh release upload` で zip 添付 | 代替: タグを版本源に build.sh が `git describe` で刻印（pbxproj に機械を書かない利点はあるが、pbxproj の版数が飾りになり build.sh 改造も必要）。pbxproj を版本源にすれば現状のビルドがそのまま通るので採用。ビルド自体を Actions でできないのは署名が login 鍵束要のため（kb-signing-tcc）で、だからこそ「タグ先行・ビルド後追い」の順序を明文化する。手書き pbxproj だが MARKETING_VERSION は 2 箇所固定で sed 対象は安全側。GitHub 側システムは konpetomoide の実測済み構成をポート（pr-labels / release-drafter / bump+draft） |
| D-15 | タイル 1/3・2/3 とメニュー出稿 | 縦 1/3（左・中央・右）と 2/3（左・右）を追加。**既定ホットキーは未設定**（ユーザー指定 2026-12-19）で、メニューバーのグラフィカル出稿（配置ミニ図クリックで即適用）を一次導線にする。**1/3・2/3 の 5 項目はメニュー最上位に直置き**（既定キーなしでメニューが唯一の導線なので 1 クリックで行き着ける位置）、残りの既存タイル（半分・4 隅・最大化・画面間）は「その他…」サブメニューに収納 | LSUIElement のステータスメニューはフォーカスを奪わないので、クリック対象がそのまま作業中の frontmost ウィンドウになる = キーなしでもタイルが使える。既定キーを振らないのは⌘ 矢印直取り（D-13）のような全アプリからのキー奪取を増やさないため。キーが欲しい人だけ設定タブで録音する。ミニ図は `Tile.unit`（Core の純矩形）からプログラミック描画し、画像資産を持たない方針を維持 |
| D-16 | LT-System（座談会システム）の同居方式 | **ソース移植**。フロントソースは `Web/presentation/`（vite/bun はフロントを直すときだけの開発ツール）、**ビルド成果物 3 個をコミット**して `Resources/PresentationWeb/` として .app に同梱。TS サーバは移植せず **Swift で再実装**（API 契約は `packages/shared` が正）。Swift 版が機能パリティを取ったら **LT-System はアーカイブ**（単体版 `dist-bin/lts` 運用も終息させ Swift 版 1 本に寄せる・ユーザー明言 2026-12-21） | 却下: **submodule** — アプリのビルドは submodule の中身を消費しない（欲しいのはビルド成果物 3 個だけ）なので gitlink が死重で、`submodule update` 忘れと「どの成果物がどのコミット対応か」の地雷が残る。消費させるなら bun+vite を正式署名ビルド（GUI ターミナル `build.sh`）に取り込み自己完結ビルドを壊す（D-1 方針）。**Process で外部 bun バイナリ（`lts` 84MB）を起動** — 無署名バイナリはアプリファイアウォールの許可がバイナリ単位で再取得になりがち。署名済み .app 内の in-process HTTP サーバなら bundle ID + 署名 ID で 1 回許可が安定（D-2 の系譜）。**成果物をコミットする理由**: アプリのビルドを bun に依存させないため。vite の `STABLE_ASSET_NAMES=1` で成果物は `index.html`/`index.js`/`index.css` の 3 個に名前固定済み（LT-System 実測済み）なので diff ノイズは制御可能。フロントとサーバは HTTP+SSE のみで会話しており、Swift 側が同じ API を実装すればフロントは無修正で動く |
| D-17 | プレゼンツールの HTTP スタックと同梱表記 | **Network.framework + 自作 HTTP/1.1**（keep-alive なし・SSE のみ chunked 長続き）。仕様は LT-System `doc/plan-swift-menubar.md`（P23）。同梱する第三者表記は **React 系 MIT のみ** → `Resources/THIRD-PARTY-NOTICES.md` を .app に同梱（KonpeTools zip 配布は public・R1/R6 なので表記は必須） | 却下: **Hummingbird / SwiftNIO 素**（Apache-2.0 の LICENSE/NOTICE 同梱義務が増える。規模が ~30 エンドポイント + SSE + 静的 3 ファイルで自作が現実解・P23 決定記録）。**Bun 同梱 exe 継続**（JavaScriptCore の LGPL-2 同梱義務あり。Swift 化で構造的に消える）。bun/vite はビルドツールなので表記義務なし。システムフレームワーク（Network/Compression/CoreImage/Vision）は OS 同梱で表記不要。**フレームワーク乗換で表記消去も却下** — MIT/BSD/ISC/Apache 系は「コピーに表記を含めること」が配布条件で、Solid/Vue/Svelte/Preact 等も同系列なので表記の**対象が入れ替わるだけ**。真に消すにはサードパーティ実行コードゼロ（自前 JS で 3 画面書き直し）が必要で、表記 1 ファイル vs UI 書き直しの費用対効果が逆。0BSD/public domain 系のフレームワークは実用上ほぼ存在しない。bun/vite が表記不要なのはライセンス種別ではなく「配布物に入らない」から。**表記同梱は当ツールへの許諾ではない**（混同注意）— THIRD-PARTY-NOTICES.md は「react 側から受けた許諾の条件履行」の記録で、MIT に移転性はない。当ツール自体のコードを再利用・改変可能にするかは**自前コードに LICENSE を付与するかの別判断**。現状 konpetools は LICENSE ファイル無し = All rights reserved（LT-System P23 §8 と同じ決定。GitHub ToS で閲覧・fork 表示まで許容、再配布・使用は不許諾） |
| D-18 | プレゼンツールのメニューバー形 | 既存 NSStatusItem メニューへの**項目追加**（「プレゼンツール起動」トグル + 稼働時の参加者 URL コピー/司会を開く/funnel 開閉/続きを再開/保存）。**オプションは全部設定ウィンドウの新タブ**（ポート・base URL・autosave 等）。URL/QR の完全体は**司会画面モーダルが唯一の面**。スリープ防止（IOPMAssertion×2 + beginActivity）は**トグル ON 期間のみ** | 却下: **MenuBarExtra(.window) popover 移設**（P23 §5）— D-3 で AppKit 固定かつ D-9 単一アプリのスイーツに 1 モジュール専用 popover は構造を分裂させる。司会画面に URL/QR モーダル（★QR 拡大つき）が既にあり、メニューへ QR を重複実装すると P20 の「押したのに効いていない画面」病が戻る。メニューバーは**配管の操作盤**・司会画面は**運用**（P23 §5.3 の線引きは維持）。常駐アプリがプレゼン外会で DISPLAY/システムスリープをブロックする理由もないためアサーションはトグル連動 |
| D-19 | プレゼンツールの**ターミナル QR** | **描かない（撤退）**（ユーザー決定 2026-12-22）。`--lt-serve` の banner は 3 URL と警告文だけ。QR の実体は `api/d/qr.svg`・`api/h/qr.svg`（司会モーダルと上映画面が使う実機能）で、正しさは Vision 復号検査（`check-qr-decode.swift`）が担保 | 却下: P23 の lts（bun 単体 CLI）banner の ANSI QR の移植 — あれは GUI のない CLI 唯一の配付手段だから存在した。KonpeTools は GUI（司会モーダルに ★QR 拡大つき）が本体で、stdout に同じ QR を二重実装する意味がない。検査力も落ちない（banner 側は「ANSI ブロックを出さない」「司会トークン 1 回だけ」の漏れ検査へ置き換え、`check-start.ts` 49 項目に置き換え） |
| D-20 | プレゼンツールの **autosave**（GUI） | **撤退**（ユーザー決定 2026-12-22・実機フィードバック）。GUI からの 60 秒ごと自動保存と設定スイッチを削除。保存はメニュー「保存」と停止時（`applicationWillTerminate` / トグル停止）のみ。CLI `--lt-serve` の 60 秒 autosave は TS 互換の検査契約（check-start が自動保存ファイルの form を見る）なので維持 | 却下: 設定 ON/OFF 付きで維持 — 実機で「いらない」の明言。60 秒ごとに disk へ全書き換えする理由が GUI 運用にない（会場では区切りの手動保存 + 停止時保存で足りる、 crash 時の取りこぼしは許容範囲とユーザー判断）。D-18 の「設定タブに autosave」の項目はこの決定で削除 |

## 構成

```
Core/            ← 共有コア（Swift Package「KonpeToolsCore」。AppKit/UIKit を import しない）
Sources/         ← macOS シェル（AppKit。Xcode プロジェクトの同期グループ）
```

| モジュール | 置き | 役割 |
|---|---|---|
| `Utility` protocol | Core | スイーツ機能の登録単位（id・表示名）。AppDelegate（シェル）がリストに登録 |
| `HistoryItem` / `HistoryStore` | Core | 履歴の型・JSON 保存・件数頭打ち・**文面グローバル一意**（再選択・再コピーは重複せず先頭へ移動 = LRU。2026-12-17 ユーザー要望） |
| `AppSettings` | Core | 件数上限・ホットキー設定等の既定値（UserDefaults ベース。macOS/iPadOS 共通） |
| `PasteboardBridge` protocol | Core | ペーストボード読取／書込の抽象。**OS 差分の唯一の穴** |
| `AppDelegate` | シェル | NSStatusItem・モジュール登録・ライフサイクル |
| `HotKeyCenter` | シェル | Carbon ホットキー登録を全モジュール分一元管理（既定 ⌘⌥V。2026-12-17 ユーザー希望で ⌘⇧V から変更。ユーザー設定化は M3） |
| `MacPasteboard` | シェル | NSPasteboard + changeCount ポーリング（D-5） |
| `HistoryPanel` | シェル | 履歴一覧オーバーレイ（数字選択 / クリックで貼付板へ）。ベースレス nonactivating + `NSVisualEffectView(hudWindow)` の半透明ガラス。行は centerY 固定でマージン対称（2026-12-17 見た目改善） |
| `PasteEngine` | シェル | 選択履歴をペーストボードへ戻し CGEvent で ⌘V |
| `TilingCenter` | シェル | （M5）AX position/size でタイル（左右半分・4 隅・最大化↔復元・ディスプレイ間・ドラッグ中浮元復帰）。矩形表/照合は Core `Tiling`。AX 座標は左上原点（kb-window-tiling） |
| `LaunchAgent` | シェル | `~/Library/LaunchAgents/app.konpeto.konpetools.plist` の install/uninstall |

## iPadOS の現実（D-7/D-8 の前提。2026-12-17 調査）

| macOS 機能 | iPadOS |
|---|---|
| 裏ペーストボード監視 | ❌ バックグラウンド実行不可。キーボード拡張の**表示中に限って** UIPasteboard 読取可 |
| グローバルショートカット | ❌ ショートカットはアプリ前面時のみ |
| 他アプリへ ⌘V 送出 | ❌ API 無し。ただしキーボード拡張は自前入力で**フォーカス中のテキスト欄へ直接打てる** |
| ウィンドウタイル | ❌ ウィンドウ操作 API 非公開（iPadOS 26 でも）。ネイティブタイルが唯一の代替（`doc/feasibility-window-tiling.md`） |

→ クリップボードの中核体験（入力中に履歴を出して選んで入力）はキーボード拡張で
   ほぼ再現でき、「裏で常時取込み」だけ諦める。着手時に `doc/plan-ipad-keyboard.md` を書く。
   ウィンドウタイルは iPad では作らない（非ゴール）。

## 非ゴール

- リッチテキスト / ファイル / 画像の履歴（テキストから。拡張は別途計画）
- 検索・シンク・暗号化・iCloud 同期
- App Store 配布（ローカルビルド + LaunchAgent 運用のみ）
- iPad 版の実装（**今スコープ外**。D-7 の境界確保のみ）
- ウィンドウタイルの iPadOS 実装（D-8。API が無い）

## 権限

- **アクセシビリティ**（⌘V 送出 CGEvent ＋ M5 の AX ウィンドウ操作）。
  **2026-12-19 に正式署名ビルド（team `5VYPKFVQYU`）で許可を取得済み**（D-10 の約束どうり）。
  権限は bundle ID `app.konpeto.konpetools` + 署名 ID 紐付 → 署名 ID を変えないこと（D-2）。
  **ad-hoc ビルドで上書き運用しない**（権限が切れる）
