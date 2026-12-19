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
