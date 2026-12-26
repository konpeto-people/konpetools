# kb: Swift 正 ⇔ Kotlin/Native 再実装 対比差分表（F4）

目的: 同じアプリの 2 実装（`Sources/`+`Core/` の Swift 正 ⇔ `Kmp/` の K/N 再実装）で
「書き方が違う箇所」を洗い出し、**理由がある差（据置可）** と **理由がない差（是正候補）** を分ける。
`doc/plan-kmp-visual-parity.md` F4 の成果物。コードは変更しない（読み取りのみ）。

- 基準: **HEAD `9b3bb10` + 作業ツリー（未コミット 4 ファイル: TilingModule.kt / Accessibility.kt /
  SettingsFormWindow.kt / DemoDelegate.kt）**、2026-12-26 21:5x 実測。F2（ホットキー滞留）/F1（設定窓）
  の修正は「作業ツリー込み」で評価した（タイルの収束連鎖は F2 修正で正と同構造になっている）。
- 引用はすべて現在の作業ツリーに対する `file:行` の実測 grep。コードが動くと行番号は壊れる。

## ① 区分の定義（3 種のみ）

| 区分 | 条件 |
|---|---|
| **基盤強制** | Kotlin/Native 2.4.21 の klib/cinterop の穴による制約で書きようがない差。`doc/kb-kotlin-native.md`（§7 cinterop 陷阱・§9 fork-exec・§10 stdout）/ `doc/kb-kotlin-native-appkit.md` / `Kmp/bind/P2-REPORT.md` / `Kmp/ui/P1-REPORT.md` の**実測・番号付き根拠**があるものだけ |
| **意図的改善** | 利得とリスク（または等価性・回避策）がコードコメント・報告書に**明記されている**ものだけ。推測でこの区分にはしない |
| **理由なし** | 上記の根拠引用が無い差は全部ここに正直に振る。**是正候補 D-n 番号**を付与し ③ に集める |

推奨は **据置** / **次回寄せる=D-n** / **要議論**。
注: 本md の **D-n（是正候補）** は本md 固有の番号。本文中の引用（例「D-7 境界」「D-12 を踏襲」）は
`doc/DESIGN.md` の決定番号なので別物。
コメントに「送り」と明記された**延期・負債**（P2-R2 送り等）は根拠が存在する差だが、
機能は正に及ばないため ③ に「移植」として載せ、根拠欄に延期先を書く（放置の可視化が目的）。

---

## ② 本体表

### A. クリップボード / 履歴保存

| # | 正（file:関数） | K/N（file:関数） | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| A-1 | Core `HistoryStore.swift`（Codable/JSONEncoder） | core `HistoryStore.kt`（ISO8601・キー sorted 順の手書き JSON） | 日時保持は Swift `Date` ⇔ epoch ミリ秒。保存 JSON は byte レベル互換を契約化 | 基盤強制 | HistoryItem.kt:9-12「既存ファイルが読めること byte レベルの契約」。→据置 |
| A-2 | PasteEngine.swift:46-48 `scheduleCmdV`（**0.06s**） | ClipboardModule.kt `sendCmdV` | ⌘V 送出遅延が 60ms ⇔ 150ms。K/N コメントは「Swift PasteEngine と同じ小遅延」と主張するが実値は 2.5 倍。150ms の実測根拠なし | **理由なし** | ~~D-2~~ **是正済 2026-12-27**（60ms 化+コメント実値化） |
| A-3 | ClipboardHistoryModule.swift:40-44（`RunLoop.main.add(…, .common)`） | ClipboardModule.kt（timerWithTimeInterval + `NSRunLoop.addTimer(…, NSRunLoopCommonModes)`） | 記録ポーリングタイマーが Swift は common モード（「メニューを開いている間も計時が止まらないよう」とコメント明記）。K/N は旧 default mode でメニュー開閉中ストップする回帰疑い | **理由なし**（回帰疑い） | ~~D-1~~ **是正済 2026-12-27**（common モード明示登録） |
| A-4 | PasteEngine.swift:51-52（アクセシビリティ権限の初回誘導ダイアログ・1 セッション 1 回） | ClipboardModule.kt:111（「未許可: 送出しない…初回誘導ダイアログの結線は AX タイル結線ラウンドでまとめる」） | 権限なしユーザーへの初回誘導が K/N 未結線。コメントに明記された**延期負債** | 理由なし（延期明記） | →**D-8**（移植） |
| A-5 | MacPasteboard.swift:36-40 `writeForPaste`（`setString(text,.string)` + 目印 type に**テキストそのもの**を値として載せる） | MacPasteboardBridge.kt:40-44（`writeObjects(listOf(text))` + 目印 type に定数 `"konpetools"` を載せる） | 自目印 type 名（`app.konpeto.konpetools.self`）は一致。載せる**値**（text ⇔ 定数）と本文の書き口（setString ⇔ writeObjects）が違う。K/N コメントは「値も正直に」と書くが正との差の説明なし。記録スキップ判定は type 実在基準で同挙動のはず（未実測） | **理由なし**（軽微） | →**D-22** |
| A-6 | Core `HistoryStore.swift`（trim は `CharacterSet.whitespacesAndNewlines`） | core HistoryStore.kt:91-97（`SWIFT_WHITESPACES_AND_NEWLINES` 字母明示） | Kotlin `trim()`（ISWSPACE 全集）だと NBSP・全角空格まで落ちて 1:1 で崩れるため、Swift の字母集合を明示して吸収 | 意図的改善 | 「1:1 のための差分吸収」と明記。→据置 |
| A-7 | Core `HistoryStore.swift`（`Data.write(.atomic)`） | core Platform.macosArm64.kt:91-113（tmp+rename・tmpSalt は CSPRNG） | atomic 書き込みを fopen/rename で自作。中間ファイル名は乱数サルト付き | 基盤強制 | Foundation の klib 穴（P2-REPORT）。rename 失敗時に tmp を remove する後片付けは正以上。→据置 |
| A-8 | ClipboardHistoryModule（changeCount 差分・間隔は `settings.pollInterval`） | ClipboardModule.kt:52-90（同款。間隔・件数上限とも core AppSettings 読み） | changeCount 基準・起動時に既存クリップを取らない挙動まで一致。件数上限のその場反映（poll に乗せる）は K/N 追加の少ない結線 | 一致（軽微改善付き） | ClipboardModule.kt:50-51,78-82。→据置 |

### B. ホットキー

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| B-1 | HotKeyCenter.swift:142（`EventHandlerUPP = { … }` クロージャ + クラス内状態） | bind HotKeys.kt:52-67（`object` + ファイルスコープの entries/failedIds/suspended） | C コールバックから Kotlin のインスタンスを参照できないため、状態をファイルスコープテーブルに置き `staticCFunction` トランポリンで引く | 基盤強制 | kb-kotlin-native §7（staticCFunction キャプチャ不可）。→据置 |
| B-2 | HotKeyCenter.swift:110-113（register は Bool、衝突は failedIDs に id のみ） | HotKeys.kt:78-86,140（`Failed(id, status, reason)`。`carbonStatusReason` で -9873/-9878 を人間可読化） | 失敗に Carbon OSStatus と理由を添える。衝突原因がメニュー/ログで追える | 意図的改善 | HotKeys.kt:22「失敗は握らず Failed」。→据置 |
| B-3 | HotKeyCenter.swift register（同一 id でも先に unregister しない＝純粋な追加） | HotKeys.kt:115-116（同一 id なら**先に unregister してから**登録） | ショートカット変更の置換が冪等（取りこぼし・二重登録防止） | 意図的改善 | HotKeys.kt:115「置換を冪等にするため」。→据置 |
| B-4 | ShortcutRecorder.swift:54-56,90-93（録音開始/終了で `HotKeyCenter.suspendAll()/resumeAll()`） | KeyRecorder.kt:11-12（呼び出しなし）⇔ bind 側に `suspendAll/resumeAll` は**現存**（HotKeys.kt:172-195・「Swift 版と同仕様」） | 録音中にグローバルホットキーを退避させる仕組みが K/N は未結線。元の根拠「B に facade が無い」（Kmp/ui/P1-REPORT §17-5）は**facade 実装済みで失効**。facade があるのに結線しない差になった | **理由なし**（旧根拠失効） | →**D-3**（**是正済 2026-12-27・C**：KeyRecorder が正同様 start で suspendAll・スロット実解除時に resumeAll、SettingsModule が bind facade を backoff 登録。退避の対は selftest r3 d3 で決定的検査） |
| B-5 | HotKeyCenter suspendAll/resumeAll（二重実行防止・復帰時失敗 id を返す） | HotKeys.kt:62,172-195（同仕様とコメント明記） | facade 同士の仕様は一致（結線だけ未達 = B-4） | 一致 | HotKeys.kt:62 / Kmp/bind/P1-REPORT.md:554-555。→据置 |

### C. ウィンドウタイル（作業ツリーの F2 修正込み）

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| C-1 | TilingCenter.swift:509-523 `setFrame`（一発 set → `asyncAfter 0.05` ×≤3 の収束連鎖。開始時 gen 引継ぎ・新 gen で連鎖放棄（M18）） | TilingModule.kt:162-171 + 251-265（一発 `writeFrameOnce` → 一度限り NSTimer（**.common**）0.05s の検証連鎖・gen ゲート） | F2 修正後の作業ツリーでは構造は同型（正の asyncAfter 連鎖 ⇔ K/N の一度限り NSTimer 連鎖）。K/N は asyncAfter の block API が使えないため NSTimer で同位置に置く | 基盤強制（構造一致は F2 で達成） | TilingModule.kt:204-211「正 TilingCenter.setFrame の asyncAfter 連鎖の K/N 対応」と正引用明記。→据置 |
| C-2 | TilingCenter.swift:509-535（収束判定はコールバック内に埋め込み） | TilingModule.kt:231-249 `frameVerifyDecision`（純関数）+ golden C1〜C5 | 判定を AX なしの純関数に切り出し、偽枠注入の golden テストで決定的検証 | 意図的改善 | TilingModule.kt:207-211,231「golden（C1〜C5）で決定的に検証」。→据置 |
| C-3 | —（正に同期 usleep 版は無い） | Accessibility.kt:474-500 `setFrame`（50ms 読み戻し ×≤3 の同期版）は selftest/診断専用として残置。発火ハンドラでは `writeFrameOnce`（:459-472）を使えと明記 | 同期 usleep 版が Carbon 発火ハンドラを詰まらせるのが F2 の真因と特定し、用途を限定残置 | 意図的改善（教訓の焼き込み） | Accessibility.kt writeFrameOnce/setFrame の F2 コメント（作業ツリー）。→据置 |
| C-4 | TilingCenter.swift:22,61（`CFEqual` で追跡窓の同一性照合） | Accessibility.kt:431-433（`platform.CoreFoundation.CFEqual` は**直輸入不可**（2.4.21 で生成されず）→ プロキシのポインタ同一で照合） | 同一性判定の実装手段が違う。ポインタ同一が CFEqual と常に同値かは未立証（保持 app 要素からの属性読み前提の注記あり） | 基盤強制 | Accessibility.kt:431-433 + kb-kotlin-native.md:100（CFRelease/CFRetain/CFGetTypeID 生成されず）。→据置 |
| C-5 | TilingCenter.swift:39-51,146（TileRecord に `tileRect` と `prevFrame` を**実測値として保存**） | TilingModule.kt:76,510-513（TileRecord に tileRect 相当なし。`parkedAt` は `rectFor(unit, screenIndex)` で**再計算**。コメント「M18 対応・簡略」） | 実着地 frame を保存せず Tile.unit から再計算するため、サイズ制約でタイル枠に着地しなかった窓の「留まり」判定が正とズレる余地がある | **理由なし**（「簡略」の一言のみ・リスク記述なし） | →**D-19** |
| C-6 | TilingCenter.swift `watchDrag`（AX 読み・設定読み・状態遷移が混在した 1 メソッド） | TilingModule.kt:283-295,396-（`tickDragWatch` 純粋寄り状態機械 + 偽観測注入 golden W1〜W10。実行側 `dragWatchTick` と分離）。監視 Timer は司会側が所有（ShellApplication.kt:507-531・.common 登録） | 状態機械を純関数化してテスト可能にし、Timer 所有を司会へ移し（結線忘れ可視化）設定 OFF で針解除 | 意図的改善 | TilingModule.kt:63,283-295,394（閾値は正の実測なき既定値を同値踏承・companion 定数化）。→据置 |
| C-7 | AppDelegate.swift TilingShortcuts + HotKeyCenter 側で keyCode を散在管理 | TilingModule.kt:652-654（kVK_Left=123 等を companion で単一固定・境界理由コメント） | キーコードの置き場所が shell 内_single source_という約束は両者同じ。K/N は bind/core 境界の都合で数値直書きの位置が違う | 一致（配置差のみ） | TilingModule.kt:652「同じ数値を使うため、実値をここで固定」。→据置 |
| C-8 | 正 M19 で ⌘↑ 復元経路そのものを廃止 | TilingModule.kt:188-197 `restoreLast`（selftest/診断用に残置。「正は ⌘↑ 復元経路そのものを M19 で廃止済み — メニュー等の常時結線はしないこと」と明記） | 診断用の残骸だが、正の廃止判断を引用して結線禁止を明文化 | 意図的改善（自覚ある残置） | TilingModule.kt restoreLast コメント（作業ツリー）。→据置 |

### D. 自己アップデート（行番号は衝突回避のため U-n）

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| U-1 | Updater.swift:13,61（「ネットワークと展開・検証は Task.detached の背景でやり、結果だけメインへ戻す」と明文化） | UpdateModule.kt:67-98 `checkOnce` + ShellApplication.kt startUpdateChecks（**メインタイマーのハンドラ内で同期**。`BindUpdate.fetchRelease` は curl popen・`--max-time 30`（bind Update.kt:87-91）） | fetch〜検証までメインスレッドで同期実行。通信の遅延/ハングは最大 30s メニューごと固まる。現行 dev 版数では fetch 前 guard で no-op なため隠れている（ShellApplication.kt:86-87「本番版数での実行は当面 Swift Updater 続投・21ed1fd の設計決定」）。presentation funnel では同じ K/N で GCD バックグラウンド化の実装済み（PresentationRuntime.kt:263）なので技術的には可能 | **理由なし**（続投境界はあるが同期の理由記述なし） | ~~D-4~~ **是正済 2026-12-27**（`checkOnceAsync/autoCheckAsync/manualCheckAsync` 追加=GCD バックグラウンド→メイン復帰・funnel と同一型。構造検査: 遅延 1s サーバーで発火直後 main 復帰 0ms/callback 1200ms・demo-update 組み込み。同期版は selftest/診断専用と KDoc 明記。**司会結線移乗（startUpdateChecks/runManualUpdateCheck → async 版）は R3 司会**・結線例 P2-REPORT R3） |
| U-2 | Updater.swift:58-64,130（`isBusy` を**確認〜ダイアログ表示中〜適用/terminate まで握る**） | UpdateModule.kt:187-191（「正との差分（正直）: K/N は同期 return のためダイアログ開期中の busy は握らない（applyUpdate 側に個別 busy gate あり）」と明記） | ダブルダイアログ防止の握りが一呼吸緩い。U-1（同期 return）の帰結で、緩和（個別 busy gate）も正直記録もある | 意図的改善（記録・緩和あり。根本は D-4 と同源） | **是正済（非同期経路）2026-12-27**: `manualCheckAsync` は確認〜ダイアログ開期中〜適用/terminate まで busy を握る span に（callback 開期中マーク→`applyUpdate` の handoff gate で継承・正 U-2 と同区間）。再トリガーは正 `guard !isBusy` と同一の**無視**（callback なし・可視挙動一致）。同期版は診断用のまま正直記録 |
| U-3 | Updater.swift:194-199（過去の中断残骸を接頭辞で掃く**実装あり**） | UpdateModule.kt:125-127（コメント「過去の中断残骸を掃く（Swift と同じ…）」の直後に**掃引コードが無い**。`ensureDir` → そのまま download 開始） | **コメントと実装の乖離**。コメントが正相当の実装を主張している | **理由なし**（乖離） | ~~D-5~~ **是正済 2026-12-27**（実装側へ寄せる: 残骸掃引 `listDirNames`+`removeUpdateDebris`（facade・接頭辞ガード二重）と正のクォート拒否ガードを `applyUpdate` に移植。golden PASS=残骸消去/keeper 不触/ガード発火。掃引範囲の差は下記 U-10 に正直追記） |
| U-4 | Updater（本番バンドルを実際に差し替える。検証は TeamID + codesign） | UpdateModule.kt:20-22 + bind Update.kt（`installSwap` が本番バンドル名 `KonpeTools.app` を**常に拒否**。`applyUpdate` dryRun 既定 true。実適用は使い捨てフェイク dir のみ） | 開発ツリーが本番インストールを触れない安全装置。本番適用は Swift Updater 続投 | 意図的改善 | UpdateModule.kt:20-22（制約明記）+ 21ed1fd。→据置 |
| U-5 | URLSession（正）/ Process | curl・ditto・codesign・PlistBuddy を `runToolImpl`（popen）で叩く | URLSession/NSTask 系が klib で薄く使えないため CLI ツール direct。ヘッダ・`-w '%{http_code}'`・失敗分類（Transport/HttpStatus）まで Swift 同形に寄せてある | 基盤強制 | bind Update.kt:20-22,84-101「Swift は URLSession。K/N の Foundation klib は…」。→据置 |
| U-6 | —（JSONDecoder は欠損を型で弾く） | MiniJson（`releaseFromJson`）は parse 失敗を null で返し呼び出し側が Failed に落とす | 壊れた API 応答で落ちない fail-safe をコメントで正直記録 | 意図的改善 | UpdateModule.kt:73-74（「parse できない」→ Failed）。→据置 |
| U-7 | AppIdentity.swift:8-16（bundleID / releaseRepo / signingTeamID の**単一データ源**） | UpdateModule.kt:211-218（RELEASES_LATEST_URL・SIGNING_TEAM_ID を shell 側 const に暫定置） | 「いずれ core の既定値へ集約するのが本筋（AGENTS『既定値は Core』）だが…暫定」と自認した散在リテラル | **理由なし**（自認付き技術負債） | →**D-20** |
| U-8 | Updater.swift:43-129（最新・失敗もメッセージで答える／「今アップデート」「あとで」／Busy は出さない／declined メモリ保持） | UpdateModule.kt:163-205 + AlertCopy（ManualCheckResult の表でボタン→動作を 1:1 写し。文案 golden 一致） | NSAlert 生成/runModal を司会へ渡し、文案と分岐表を pure に。文言は正と一致の照合記録あり | 意図的改善（境界）+ 一致（文案） | UpdateModule.kt:180-190（正 checkFromMenu/confirmUpdate 引用）。→据置 |
| U-9 | Updater（起動 10s 後初回・以後 1 日） | ShellApplication startUpdateChecks + UpdateModule.kt:220-223（STARTUP_DELAY_SEC=10・CHECK_INTERVAL_SEC=1 日・「Swift と同じ周期」明記） | 周期一致 | 一致 | UpdateModule.kt:220-223。→据置 |
| U-10 | Updater.swift:194-199（apply 時に **bundle 親 dir** の `.konpetools-update-*` を掃く＝本番 dir の残骸も消える） | UpdateModule applyUpdate（`workDir` 明示指定時のみ work 親 dir を掃く。既定＝本番パスでは掃かない） | 掃引範囲が違う: K/N は本番親 dir に**一切触れない**（U-4 安全装置の継続・dryRun 既定でも残骸削除という副作用を本番 dir に広げない）。本番実運用の残骸掃除は Swift Updater 続投のうちは正が毎回行うので**系としての正味効果は同等** | 意図的改善（安全装置延長。D-5 是正時に実装裁定） | UpdateModule applyUpdate KDoc 明記+golden（keeper 不触）。→据置（本番 Updater 移管時に再評価） |

### E. バッテリー

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| E-1 | BatteryCenter.swift:74-79（`IOPSNotificationCreateRunLoopSource(C関数, context=Unmanaged.passUnretained(self))`） | bind PowerNotifications.kt:17-23,72-83（`staticCFunction` トランポリン + ファイルスコープ 1 スロット。context 復号に使えない） | コールバック→self 復_delivery の仕組みが違う。この K/N 2.4.21 では `StableRef` が解決できず、「staticCFunction + ファイルスコープ」教訓（HotKeys と同型）で回避 | 基盤強制 | PowerNotifications.kt:17-23（実測理由明記）。→据置 |
| E-2 | BatteryCenter.swift:90-97,137-140（`system_profiler` で「最大容量」表示値を長間隔（core 既定 600s・AppSettings.swift:238）非同期取得し、Apple 内部平滑値を表示優先） | BatteryModule.kt:21-22（「`system_profiler` の最大容量取得は **P2-R2 で非同期キャッシュとして足す**（メインで叩かないこと・Swift 版と同じ教訓）」）＋ core AppSettings.kt:208 に間隔定数だけ先行実装。取得実装なし | 「最大容量」表示行が K/N で未実装（生 raw のみ）。コメントに明記された**延期負債**。core の間隔定数は移植済みで受け皿あり | 理由なし（延期明記） | →**D-7**（移植） |
| E-3 | BatteryCenter.swift:82-86（フォールバックポーリング = `AppSettings.defaultBatteryPollInterval`。**core 既定 1s**。5s→0.5s→1s と実機運用で決められた歴史コメントあり（AppSettings.swift:228-233・M14/M15）） | ShellApplication.kt:241-245（`scheduledTimerWithTimeInterval(5.0, …)` と**直書き**。コメント「5s フォールバック（B 報告 §P2-V の推奨）」） | 60s ではなく正既定 1s に対し 5 倍の間隔。core K/N 側に `DEFAULT_BATTERY_POLL_INTERVAL = 1.0`（AppSettings.kt:206）が既にあるのに結線で使っていない。根拠が「報告書の推奨」で実測値でなく、散在リテラル禁止（AGENTS）にも触れる | **理由なし** | ~~D-6~~ **是正済（B 側）2026-12-27**: 正値は 1s（core 定数 `DEFAULT_BATTERY_POLL_INTERVAL=1.0` 受け皿済み・追加不要）。B 領域側の誤記（「正の 5s Timer」「60s フォールバック」＝自前推奨の実測根拠なし）を実態へ是正。**司会結線の 5.0 直書き→core 定数化（ShellApplication.kt:241）は R3 司会**・結線例 P2-REPORT R3 |
| E-4 | BatteryCenter（`systemFont(ofSize:weight:.bold)`・`.sourceOver` 等の素の列挙子） | BatteryIcon.kt:97-101（`boldSystemFontOfSize`）・:127-135（`NSCompositingOperation.NSCompositingOperationSourceOver` 形） | klib の導出形制約（ofSize:weight: 系が不出る/NS_OPTIONS は型名.定数名形）に合わせた等価外観。微差は実機確認送りとして正直記録 | 基盤強制 | BatteryIcon.kt:98-101,127-133 / Kmp/ui/P1-REPORT.md:859-866（§17-3）。→据置（微差は実機目視で最終確認） |
| E-5 | BatteryCenter.swift:140-144（info 再評価 → 前回と違えば書き換え。healthLine は nil で非表示） | ShellApplication.kt:248-270（changeKey ガードで無変化時なにもしない・healthLine 行の hidden） | 「無変化時に再描画しない」ガードの置き場所（center 内 ⇔ 結線側）が違うだけ | 一致（境界移動） | BatteryModule.kt:17-19（ガードは結線側と明記）。→据置 |
| E-6 | BatteryCenter（メニューバーに独立 status item） | ShellApplication.kt:216-246（独立 StatusItemHost で再現。「メニュー内のライブ行は廃止」明記） | 一时期メニュー内ライブ行にしたのを正と同型へ修正済み（V2） | 一致（修正履歴明記） | doc/plan-kmp-visual-parity.md V2 / 3e8be64。→据置 |

### F. 自動起動（LaunchAgent）

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| F-1 | LaunchAgent.swift:27-…（plist 書込 → bootout（失敗無視）→ bootstrap。RunAtLoad=true/KeepAlive なし） | KonpeAutostart.kt:21-22（「Swift と同じ順序: 書く → bootout（失敗無視）→ bootstrap」。plist 生成は bind facade） | 順序・RunAtLoad/KeepAlive の思想まで一致 | 一致 | KonpeAutostart.kt:17-22。→据置 |
| F-2 | LaunchAgent.swift:8（`/bin/launchctl` を Process で叩く） | KonpeAutostart.kt（popen で launchctl bootstrap/bootout） | 子プロセス起動手段が違う（K/N は popen/fork-exec 系のみ） | 基盤強制 | kb-kotlin-native §9 + bind RunTool 系コメント。→据置 |
| F-3 | 設定トグルが直接 LaunchAgent.install()/uninstall()（AppDelegate.swift:526-538） | bind LaunchAgent.kt:21-28（validate は一覧を返すだけ・install は既定 dry-run・**本番 label は常に拒否**）＋ KonpeAutostart が .app 実行時のみ実体化＋設定に意図フラグ（loginLaunchEnabled）を明示保存 | ① facade が本番 plist をコードとして書かない安全ガード、② kexe 直実行では意図フラグだけ残す二段構え（AppSettings は冻结のためキー定数は uimods に集約と明記） | 意図的改善 + 基盤強制（②の冻结理由 §10-3） | LaunchAgent.kt:25-28（ガード指令明記）/ SettingsModule.kt:29-31。→据置 |

### G. プレゼンツール

（プレゼン突合体の表を基に司会が現物再検証して統合。`基盤強制*` = 実測由来の制約だが根拠が
コードコメントのみで kb-kotlin-native に条目がないもの → **kb 追記要**。パス短縮:
`S/`=Sources/・`C/`=Core/Sources/KonpeToolsCore/・`k-core/`・`k-mac/`=Kmp/core の commonMain/macosArm64Main・
`k-shell/`=Kmp/shell の presentation/・`kb-pres`=doc/kb-presentation.md）

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| G-1 | S/PresentationServer.swift:8-10,193-219（単一 serial DispatchQueue + NWConnection 非同期 send） | k-mac/HttpServerEngine.kt:12-16,277-379 + k-shell/PresentationServer.kt:16-19,104-125（サーバスレッド 1 本 + blocking I/O + SO_RCVTIMEO/SNDTIMEO・他スレッドは post キュー 100ms drain） | 非同期完了ベース vs 単一スレッド有界ブロッキング。「Swift の単一シリアルキュー相当」「書き込み詰まりでループが固まらない」明記 | 意図的改善 | HttpServerEngine.kt:12-16 + PresentationServer.kt:104-118（post の意味論まで正直明記）。→据置 |
| G-2 | S/PresentationServer.swift:97-138（NWListener は throw しない → semaphore 2s 有界待機 → rollback+throw。kb-pres §14） | HttpServerEngine.kt:8,122-172（BSD socket の bind 失敗を `HttpListenException` 同期 throw・fd rollback） | K/N は同期エラーで R8 契約を構造で満たす。セマフォ待ちは不要に | 意図的改善 | kb-pres:307-309 + HttpServerEngine.kt:8。→据置 |
| G-3 | S/PresentationServer.swift:82,119 + Runtime.swift:52 + Module.swift:29（onListenFailure→onAbnormalStop→アラート） | **無**（k-shell/PresentationRuntime.kt:58-60「K/N engine は同期 throw…非同期経路が存在しない」と既知の差として記録） | 同期 throw 契約のため非同期死の経路が無く回収口ごと未移植 | 意図的改善（帰結を正直記録） | PresentationRuntime.kt:58-60。→据置 |
| G-4 | S/PresentationServer.swift:469-475（stateUpdateHandler で failed/cancelled/waiting を**能動除去**） | k-mac/HttpServerEngine.kt:230（sendAll 失敗時のみ除去） | 接続状態購読が無いので死んだ SSE 購読者が次の書き込み失敗まで残る。省略理由の記述なし | **是正済**（2026-12-27 R3・意図移植） | →**D-25 是正**: 正の状態購読は結線不能 — fd→NWConnection attach API が klib に 0 件（実測・kb-kotlin-native §11）。代わりに recv(MSG_PEEK\|MSG_DONTWAIT) で 100ms tick ごとの FIN/RST 即除去を実装（HttpServerEngine.sweepDeadSse・決定的検査 3 本 HttpServerEngineSocketTests。check-api 180/check-start 52 回帰緑） |
| G-5 | S/PresentationServer.swift:338,345-346（close 後 EOF を待ち 2s 保険） | HttpServerEngine.kt:348-349（sendAll 完了後即 close。SNDTIMEO 付きで流出なし） | EOF 往復待ち vs 書き切り即閉 | 意図的改善（根拠は弱めと正直） | HttpServerEngine.kt:349。→据置 |
| G-6 | （記述なし。NWConnection が吸収と推測・裏付け未確認） | HttpServerEngine.kt:132,276（各 fd へ SO_NOSIGPIPE） | BSD socket ゆえ切断先 send で SIGPIPE 死。K/N のみ必須 | 基盤強制 | kb-kotlin-native.md §7 + HttpServerEngine.kt:16。→据置 |
| G-7 | S/PresentationServe.swift:92-115（SIG_IGN + DispatchSource.makeSignalSource→queue 上で保存→funnel→exit） | k-shell/PresentationServe.kt:46-51,112-136（signal+staticCFunction→ファイルスコープ AtomicInt→200ms 輪番起床→保存→funnel→exit） | K/N に DispatchSource 無し。C signal+共有セル+輪番起床で等価実現 | 基盤強制 | kb-kn §7（staticCFunction キャプチャ不可）+ Serve.kt:46,112。→据置 |
| G-8 | S/PresentationServer.swift:216（サイズ上限のみ） | HttpServerEngine.kt:279,435-436（CONNECTION_BUDGET_MS=10s 追加） | slow-loris が join を無限に延ばせない時間予算を K/N が追加 | 意図的改善 | HttpServerEngine.kt:435「保険」と明記。→据置 |
| G-9 | S/PresentationServe.swift:428-430（FileHandle 直書き） | k-shell/PresentationServe.kt:271-281 + PresentationSupport.kt:122-126（print+fflush(null)、stderr は write(2)） | C stdio の pipe 時 full buffering 対策で毎行 flush | 基盤強制 | kb-kn §10（stdout 行バッファ実測）+ Serve.kt:271。→据置 |
| G-10 | （無し） | k-shell/PresentationServe.kt:118-119（stdout に `BASE=http://localhost:$port` 行） | K/N の --lt-serve のみ検査の入口行を出す | 意図的改善 | Serve.kt:118「検査の入口」。→据置 |
| G-11 | S/PresentationAPI.swift（1 ファイル・env 直読み・Bundle 直参照） | k-core/PresentationAPI.kt + PresentationHTTP.kt:3-9（純関数層）+ k-shell/PresentationServe.kt:287-344（静的ファイル/env の注入） | 純ロジック/OS 穴/結線の 3 層分離で kotlin.test 口を作る | 意図的改善 | PresentationHTTP.kt:4-5 + API.kt:10「FS を触る層をここに置かない」。→据置 |
| G-12 | S/PresentationAPI.swift:27（healthz `ok konpetools (swift)`） | k-core/PresentationAPI.kt:34-36（`ok konpetools (kotlin)`） | 実装区別を正直に出す（検査契約は内包のみ） | 意図的改善 | API.kt:34「Kotlin は意図的に (kotlin)」。→据置 |
| G-13 | C/PresentationValidate.swift:32,86（unicodeScalars.count・CharacterSet） | k-core/PresentationValidate.kt:44-47,129-131（UTF-16 サロゲート手计数・BMP 自前集合） | 同一契約を Kotlin の UTF-16 実体に合わせ別機構で。同値性の論証あり | 意図的改善 | PresentationValidate.kt:44-47,130。→据置 |
| G-14 | S/PresentationAPI.swift:115-128（switch+配列 pattern） | k-core/PresentationAPI.kt:162 以降（if 等値の直行チェーン） | ルート集合・順序は同型。分岐構文の選択理由の記述なし | **基盤強制**（言語事実） | →**D-29 明文化**: Kotlin の subject 付き when は配列 pattern×method の複合条件を表現不可（route() KDoc に明記。subject 無し when{} は if と意味/コンパイル等値で混在に挙動差なし）。正自身 Swift 6.4.4 で可変セグメントは先行 if 化（kb-swift64.md）。→据置 |
| G-15 | S/PresentationServer.swift:282（removingPercentEncoding） | k-core/PresentationHTTP.kt:303-327（自前 percent デコーダ） | 自前実装の理由（commonMain API 欠如?）の記述なし | **基盤強制** | →**D-26 裁定**: 現物 commonMain 在籍を確認（Foundation は macosArm64Main 専用・stdlib に percent デコード無し・kotlinx は外部依存禁止 D-1）→ 基盤強制へ昇格。nil 方針も正 `?? path` と一致。kb-kotlin-native §11 + PresentationHTTP.kt コメント。macosArm64 移設は commonTest byte 契約（G-11）を殺すので据置 |
| G-16 | C/PresentationServe/Models（export 名スタンプを DateFormatter） | k-core/PresentationAPI.kt:638-655（civil_from_days・床除算の自前暦計算） | 同形式を自前暦計算で。自前化の理由記述なし（形式一致のみ） | **基盤強制** | →**D-27 裁定**: 現物 commonMain 在籍を確認（DateFormatter/NSTimeZone は macos 専用・kotlinx-datetime は D-1 禁止）。正が UTC 形式ゆえ TZ 依存が消え pure 整数演算で byte 契約が閉じる。kb-kotlin-native §11 + exportStamp コメント。→据置 |
| G-17 | S/PresentationRuntime.swift:77-89（queue.sync snapshotSync で同期状態読み） | k-shell/PresentationRuntime.kt:53,82-87,133-140,235-249（start 前トークンコピー+@Volatile currentBase+saveNow は post→onMain） | 同期読みを起動前スナップショット+不変ミラー+post に置換 | 意図的改善 | Runtime.kt:53,82 + kb-pres:298。→据置 |
| G-18 | S/PresentationRuntime.swift:157-161（**srv.stop() 前**に snapshotSync で読み保存） | k-shell/PresentationRuntime.kt:64,204-213（**join 後**に呼び出しスレッドで読み保存） | 保存の読み順が逆。join 済み=単独所有の engine 契約への帰着と「既知の差 3」として正直記録 | 基盤強制*（kb 条目なし→追記推奨） | Runtime.kt:58-60 + HttpServerEngine.kt:184。→据置 |
| G-19 | S/PresentationServe.swift:70（start() 後に makeTimerSource） | k-shell/PresentationServer.kt:99-100 + HttpServerEngine.kt:215（addTimer は **start() 前専用**を check で強制） | 実走スモークで確認したクラッシュ再発防止の構造化と明記 | 基盤強制*（追記推奨） | Serve.kt:95-96 + HttpServerEngine.kt:215。→据置 |
| G-20 | S/PresentationServe.swift:122-126（CLI の FileManager/.atomic static を GUI も共用） | k-shell/PresentationSupport.kt:59,84-113（shell に fopen/rename/errno 自前ヘルパ） | core internal を跨げないモジュール境界で自前化 | 基盤強制*（言語事実） | PresentationSupport.kt:59 + Serve.kt:269。→据置 |
| G-21 | S/PresentationServe.swift:124（mkdir mode 指定なし） | PresentationSupport.kt:102-113（mode 0700 明示） | 司会トークン保存 dir を他ユーザーから見せない利得明記 | 意図的改善 | PresentationSupport.kt:102。→据置 |
| G-22 | S/PresentationRuntime.swift:288-289（IOPMAssertion×2 + ProcessInfo.beginActivity） | k-shell/PresentationRuntime.kt:61-62,344（IOPMAssertion×2 のみ。beginActivityWithOptions は klib unresolved 2026-12-26 実測と正直記録） | 防止トークン 1 個欠落 | 基盤強制*（追記推奨） | PresentationRuntime.kt:61-62。→据置 |
| G-23 | S/PresentationServe.swift:42-52（env>設定タブ>既定） | k-shell/PresentationServe.kt:38,79-81（env>既定のみ・「残る差分は設定タブフォールバックのみ」と明記） | kexe に設定 UI が無く 1 段落ちる（env PUBLIC_BASE_URL で等価） | 基盤強制*（追記推奨） | Serve.kt:38。→据置 |
| G-24 | S/PresentationServe.swift:234-255（getifaddrs+getnameinfo・IFF_* シンボル） | PresentationSupport.kt:131-169（sin_addr byte 手書き・IFF_UP/IFF_LOOPBACK を ABI 直書き） | klib に定数/generated 関数が無い（:167 明記）。優先順は同一 | 基盤強制*（追記推奨） | PresentationSupport.kt:167。→据置 |
| G-25 | （無し・ポートは env/設定のみ） | k-shell/PresentationServe.kt:143-150（`--port` 追加） | K/N のみ CLI ポート指定口。理由記述なし | **理由なし** | →**D-31**（用途コメントか YAGNI 削除） |
| G-26 | S/PresentationServe.swift:259-364（which/openFunnel/closeFunnel が CLI 型に居る） | k-core/PresentationProcess.kt:39-134（core 純関数+run 注入。偽 tailscale を直接差し込める） | 判定の純関数化+実行穴注入 | 意図的改善 | PresentationProcess.kt:4-7。→据置 |
| G-27 | S/PresentationRuntime.swift:193（証跡 plist は UserDefaults.standard） | PresentationSupport.kt:174-184（suiteName="app.konpeto.konpetools" 直指定） | kexe から Swift 版と同一 plist を読む | 意図的改善 | PresentationSupport.kt:174。→据置 |
| G-28 | S/PresentationRuntime.swift:243（clearFunnelAttempt の閉じ損ない DiagLog のみ） | PresentationToolModule.kt:215 + PresentationRuntime.kt:316-323（未閉じなら report をその場のアラートで再通知） | reset 操作で閉じ損ねたら人へ報告。正以上 | 意図的改善 | ToolModule.kt:215。→据置 |
| G-29 | S/PresentationRuntime.swift:17-21,200-206（専有直列 opQueue + funnelBusy Bool・レビュー#4） | k-shell/PresentationRuntime.kt:98-102,263,387-389（グローバル並行キュー + AtomicInt CAS。「Swift の funnelLock と同じ形で守る」注あり） | メインで待たない教訓は同一だが、直列専有キューをやめた選択の理由記述なし | **意図的改善**（正の実挙動差を正直記録） | →**D-28 明文化**: 実理由 3 個を funnelBusy コメントに記述（①状態変更は server.post で直列化済み=専有キューは 2 層目 ②CAS は正の「操作中は無視」意図に一致 ③K/N の dispatch_queue_create serial attr は「cast can never succeed」警告つき forced cast 必要・実測）。**正直記録**: 正は連打が直列キューで後実行になる（guard がタスク内で発火しない）のに対し K/N は捨てる（Runtime 既知の差 4）。完全一致の是正見積 ~10-15 行・意図/挙動どちらに寄せるか司会裁定待ち |
| G-30 | S/PresentationServe.swift:279-302（Foundation Process。終了後に readDataToEndOfFile・ハング回避コメント） | k-mac/Process.macosArm64.kt:6-14,73-146（fork/exec・生存中 poll 並行ドレイン・孫 +1s 打ち切り） | 「終了後に読む」回避 vs 並行ドレインでデッドロック余地を構造的に消す。tailscale exit 0 失敗等の不文律は 1:1 移植 | 意図的改善（+基盤 §9） | Process.macosArm64.kt:146 + kb-kn §9。→据置 |
| G-31 | （Foundation Process 側事情で記述なし） | HttpServerEngine.kt:405-408（listen/accepted へ ioctl(FIOCLEX)。accept4/SOCK_CLOEXEC は klib に無し） | 自前 fork/exec で listen socket が子に継承され「終了したのにポートが塞がる」事故の実測対策 | 基盤強制 | kb-kn §9 + HttpServerEngine.kt:405。→据置 |
| G-32 | Foundation 終了コード（マクロ不要） | k-mac/Process.macosArm64.kt:172-177（wait status ビット直デコード。WIFEXITED 系マクロ未生成） | マクロ不在の実測制約 | 基盤強制*（追記推奨） | Process.macosArm64.kt:172。→据置 |
| G-33 | S/PresentationQR.swift:15-17（`CIFilter.qrCodeGenerator()`+KVC） | k-mac/QR.macosArm64.kt:7-37（filterWithName+withInputParameters 一括・行列処理 1:1） | KVC が klib に無い（kb §7 実測）。生成器・癖・検査方針（Vision 復号が正・byte 一致契約しない）は両側同一 | 基盤強制 | kb-kn §7 + QR.macosArm64.kt:7-10。→据置 |
| G-34 | S/PresentationQR.swift:14-18（空 text でも生成試行） | QR.macosArm64.kt:33（`text.isEmpty()` で即 null） | K/N のみ先行ガード。理由コメント無し | **理由なし** | →**D-30** |
| G-35 | S/PresentationServer.swift:374-401（Apple Compression raw deflate + gzip コンテナ/CRC32 自前被せ） | k-mac/Gzip.macosArm64.kt:4,31-33 + k-core/Gzip.kt:5-7（platform.zlib deflateInit2_ windowBits=31 で一発） | byte 一致を契約しない方針は両側明記。Apple Compression の import 可否自体の記載はない | 意図的改善 | Gzip.kt:5-7。→据置 |
| G-36 | C/PresentationModels.swift:438,495-496（**JSONDecoder**。JSONSerialization ではない — 突合中の訂正済み） | k-core/PresentationModels.kt:333-499（自前再帰下降・MAX_DEPTH 256） | 外部依存ゼロ方針＋スタックオーバーフロー防御。byte 契約（キー順・エスケープ・pretty 2 空格）は両側明記 | 意図的改善 | PresentationModels.kt:333,337 + JSONEncode.kt:7-8。→据置 |
| G-37 | C/PresentationJSONEncode.swift:162-169 | k-core/PresentationJSONEncode.kt:148-172（`swiftDoubleString` 自前整形） | Kotlin `Double.toString` が TS/Swift 契約（1e+300 形）と違うための整形関数 | 基盤強制*（kb 実測条目なし→追記推奨） | PresentationJSONEncode.kt:148 + kb-kn:51（方針）。→据置 |
| G-38 | C/PresentationModels.swift:459,478（Int=64bit・intSafeBound） | k-core/PresentationModels.kt:317-322（Long? へ明示読替・司会承認済み記録） | Kotlin Int 32bit の契約読替 | 基盤強制*（追記推奨） | PresentationModels.kt:322。→据置 |
| G-39 | S/PresentationModule.swift:20,36-55（モジュールが submenu 所有・refresh() 命令的組替） | PresentationToolModule.kt:18-20,87-102（menuItems() 素データ）+ ShellApplication.kt:335-346（司会が MenuNode へ写し開く直前に再取得）＋ MenuKit.kt:259-262（F3 陷阱対策で main メニューのときだけ発火） | 装配責任を司会へ移す宣言型。F3 ガードは実測陷阱由来。項目・文言・「保存実在時だけ再開」は正と一致（「正文言 byte 一致」明記） | 意図的改善（+一致） | ToolModule.kt:18-20,135 / plan F3。→据置 |
| G-40 | S/PresentationModule.swift:74-88,118-132（モジュールが NSAlert runModal 直叩き） | PresentationToolModule.kt:47,55-61,208-221（onNotice/onStartDialog/callback・既定 println）+ ShellApplication.kt:94-111,478（司会が NSAlert 化） | 描画を callback 化し無 UI コンテキストでも動作。起動しおり lines は byte 一致維持 | 意図的改善 | ToolModule.kt:47,135。→据置 |
| G-41 | S/PresentationModule.swift:149-151（NSWorkspace.shared.open） | PresentationToolModule.kt:170-173（`open` コマンドへ） | サブプロセス化で偽 open 検査から可視化できると明記 | 意図的改善 | ToolModule.kt:170。→据置 |
| G-42 | S/PresentationModule.swift:139-141（.string 型定数） | PresentationToolModule.kt:22-23,154-161（UTI 直書き "public.utf8-plain-text"） | klib 定数依存を作らない予防的選択+.app 実機のみ結線の既知制約明記 | 基盤強制*（予防的） | ToolModule.kt:22 + kb-kn:119。→据置 |
| G-43 | S/PresentationRuntime.swift:140-175（DiagLog.log で diag.log へ） | k-shell/PresentationRuntime.kt:378-382（println("konpe-shell lt …")+fflush 代替） | DiagLog 相当を移植せず println 代替。置き換え理由なし（I-4 のログ戦略と同源） | **理由なし** | →**D-21** |

**突合済み・実質差なし**（プレゼン突合体が全引用を実測確認・代表のみ）: 404 同型の唯一出所・
認可順序（Cookie→x-rt-token→?t=→path・定時間比較・不一致 404 同型）・x-robots-tag 全応答・
resolveBase 解決順+警告文・funnel 契約一式（--bg/reset→--reset フォールバック/成功=exit0+URL 実在/
閉じ確認後に証跡消去/終了 5s 有界）・tailscale 番頭ポリシー（本物実行禁止・偽バイナリのみ）・
autosave 契約（保存先/CLI 60s/GUI 定期なし/終了前同期 1 個の文言まで）・Content-Length スライス前検証・
gzip 膨らんだら生データ・SSE 圧縮除外/hb/seq 0 に id: 無し/delivers・JSON エンコーダ byte 契約・
既定値集約（port 8787 等）・メニュー項目構成/起動しおり lines/終了 shutdown 契約・
heartbeat 20s/拍手 1s/共有 5s の周期・QR 生成器と癖。
→ いずれも**据置**。

### H. UI（設定窓・録音部品・履歴窓・メニュー）

（この領域は UI 突合体の表を基に、司会が現物再検証して区分を確定した。№は同表の番号）

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| H-1 | SettingsWindow.swift:64-72 `show()`（「開き済みなら前面に出すだけ」） | SettingsFormWindow.kt:199-202 `toggle()`（表示中なら orderOut で**閉じる**） | メニュー「設定…」の再選択で窓が閉じる。正の show 意味論（再選択=前面化）との差の説明なし | **理由なし**（№1） | →**D-9**（**是正済 2026-12-27・C**：`show()` 追加（開き済みは前面化のみ・正 1:1）。メニュー結線は司会へ結線例報告。gui-selftest r3 D-9 で決定的検査） |
| H-2 | SettingsWindow.swift:424-430 `controlTextDidChange`（件数のみ打鍵即反映） | SettingsFormWindow.kt:425-435（delegate 未設定・Enter/FO 発火のみとコメント明記） | 入力中即時反映の経路なし。意図の記載も見当たらない | **理由なし**（№2） | →**D-10**（**是正済 2026-12-27・C**：件数欄のみ delegate 結線 + `controlTextDidChange`（下限未満無視・欄を書き換えない・正 1:1）。gui-selftest r3 D-10 countLive で検査） |
| H-3 | ShortcutRecorder.swift:74（`!key.isWhitespace` — Tab・改行等も不採） | KeyRecorder.kt:72（`keyChar == ' '` のみ除外） | スペース以外の空白系を採ってしまう。差の認知・意図の記載なし | **理由なし**（№5） | →**D-11**（**是正済 2026-12-27・C**：`isWhitespace()` 採用（Tab/改行/空白系 不採・イベントは消費）。selftest r3 d11 で検査） |
| H-4 | ShortcutRecorder.swift:126-139（キー表に ⌦(U+F728)・␣(U+20) あり） | KeySymbols.kt:49-58（⌦ と ␣ が**無い**） | F7xx→グリフ化対策（実測教訓）は共通だが 2 エントリ欠落。理由記載なし | **理由なし**（№6） | →**D-12**（**是正済 2026-12-27・C**：KeySymbols に 0xF728→⌦(U+2326)・0x20→␣(U+2423) 追加（正の表と一字一致・`\u` エスケープ）。selftest r3 d12 で UTF-8 一致検査） |
| H-5 | AppDelegate.swift:464-480 `syncMenuShortcutDisplay`（ホットキー変更後、保存表示からメニュー表記を再同期） | ShellApplication.kt:318-321（「履歴を表示…」は ⌥⌘V 固定。rebuild でも常に同一） | ホットキーを変更してもメニュー表記が追随しない。記載なし | **理由なし**（№8） | →**D-13** |
| H-6 | HistoryPanel.swift:144（ヘッダ「履歴」のみ・件数注記なし） | HistoryPanel.kt:122-124 + ShellApplication.kt:158-162,408（「貼付履歴」+「（上限 200）」を連結） | §11 に「件数注記付き見出しを Swift 構成から移植」とあるが**正に件数注記は無い**（根拠記載が正と矛盾）。F4＝視覚一致タスクでは visible な差 | **理由なし**（№相当・根拠崩れにつき意図的改善から格上げ） | →**D-14**（**是正済 2026-12-27・C**：`historyTitleSuffix()` を `""` に（注記廃止・正「履歴」のみ）。デモ窓は「履歴」表示済。`windowTitle` の「貼付履歴」→「履歴」は司会結線（結線例報告）） |
| H-7 | HistoryPanel.swift:330（reuse ID `"HistoryRowView"`） | HistoryPanel.kt:706（`"HistoryRowCell"`。コメント :705 は「同じ文字列」と誤記） | 実値が違うのにコメントが同一と主張 | **理由なし**（№7・コメント誤記） | →**D-15** |
| H-8 | AppDelegate.swift:113（`NSStatusItem.squareLength`） | MenuKit StatusItemHost:282-284（`NSVariableStatusItemLength`。ShellApplication.kt:347-350「title="" で画像のみに寄せる」は埋め合わせ注記） | squareLength を使わない理由の記載がない | **理由なし**（№9） | →**D-16** |
| H-9 | ShortcutRecorder.swift:9（NSButton サブクラス）+ :26-32（`static recording` で同時 1 本） | KeyRecorder.kt:22-28（ボタンを外から受けるラッパー。継承→合成の理由なし）+ SettingsFormWindow.kt:183-184,322-337（同時 1 本の管理を窓側 `activeRecorder` に。static 相当を窓側にした理由なし・相当関係の記載のみ） | 挙動は同等だが構造の選び方の根拠記載がない 2 点 | **理由なし**（№3・№4・軽微） | →**D-18**（コメント 1 行追記で解消可） |
| H-10 | SettingsWindow.swift:124-141（tabView を NSStackView+Auto Layout で制約） | SettingsFormWindow.kt:382-390（frame 直計算+springs&struts。「NSTabView isFlipped と非 flipped 親の制約合成で解がズレる実測」明記） | Auto Layout 回避。節番号参照の誤り（コメントの「§14」は実内容 §9）が 1 箇所あり | 基盤強制 | SettingsFormWindow.kt:382-390 / Kmp/ui/P1-REPORT.md:284-291（§9）。→据置 |
| H-11 | SettingsWindow.swift:273-294,541-545（`FlippedDocumentView` の `isFlipped` override） | SettingsFormWindow.kt:600-603,642-655（非 flipped + 開くたび `scrollToPoint` で上詰め） | 「K/N は NSView.flipped が final で override 不能（実測）」と明記。操作で同等実現 | 基盤強制 | SettingsFormWindow.kt:952-954 / Kmp/ui/P1-REPORT.md:894-897（§17-4）。→据置 |
| H-12 | SettingsWindow / ShortcutRecorder 等（`#selector`+`@objc` の素の target-action） | TargetAction.kt:44-74（`class_addMethod` で runtime にメソッドを生やし selector 名キーのハンドラ表へ。encoding は `@@:@` 固定） | 「`v@:@` は performSelector 側 ARC で SIGSEGV 実測」を API 形状に焼き込み | 基盤強制 | doc/kb-kotlin-native-appkit.md §1 / Kmp/ui/P1-REPORT.md:124-132（§5-1,5-3）。→据置 |
| H-13 | AppDelegate:253-254（生成後に `item.target/action` 代入） | MenuKit.kt:226-241（`NSMenuItem(title, action=sel, …)` **生成時引数**で統一注入） | klib で `NSMenuItem.action` が読み取り専用 val（NSControl.action は var）の不揃い実測のため | 基盤強制 | MenuKit.kt:226-228 / Kmp/ui/P1-REPORT.md:136-139（§5-5）。→据置 |
| H-14 | HistoryPanel.swift:322-324（`override var canBecomeKey { true }`） | HistoryPanel.kt:86-98（`canBecomeKeyWindow()` override + `class_addMethod("-canBecomeKey→YES")` の二重がけ） | 対応 selector が klib に無く Kotlin override が実呼び出しに届かない（isKey=false 実測） | 基盤強制 | HistoryPanel.kt:62-98 / Kmp/ui/P1-REPORT.md:387-406（§11）。→据置 |
| H-15 | HistoryPanel.swift:354-358（`backgroundStyle` didSet） | HistoryPanel.kt:637-698（`class_addMethod("setBackgroundStyle:")` runtime IMP。**super 非転送**は「可視挙動なし・異常が出れば objc_msgSendSuper 版を足す」と明示的意図省略） | klib で final のため runtime ごし。super 非転送は根拠つき省略 | 基盤強制 | HistoryPanel.kt:653-674 / Kmp/ui/P1-REPORT.md:579-595（§14）。→据置 |
| H-16 | HistoryPanel.swift:90（`localizedCaseInsensitiveContains`） | HistoryPanel.kt:625-632（`contains(ignoreCase=true)` 近似） | 「klib に rangeOfString:options: が導出されない（実測）」明記。日本語+ASCII では差なしの正直注記あり | 基盤強制 | HistoryPanel.kt:625-632 / Kmp/ui/P1-REPORT.md:516（§13）。→据置 |
| H-17 | HistoryPanel.swift:53-64,80,214-218（open/close でキー監視を張り替え・windowWillClose で解除。resignKey block 観察者） | HistoryPanel.kt:487-497,499-505,515-524（構築時 1 回張り**常設**+keyWindow ガード。resignKey は token strong 保持（GC 教訓明記）。windowWillClose 未配線） | 「挙動等価・再入源そのものが無い」と明記の意図的簡素化。GC で黙って死ぬ教訓も焼き込み | 意図的改善（根拠明記） | HistoryPanel.kt:487-497,153-158 / Kmp/ui/P1-REPORT.md:644-653（§15）。→据置 |
| H-18 | HistoryPanel.swift:225-229 `choose`（engine.selectAndSend 直呼び） | HistoryPanel.kt:160-175（`onSelect` コールバックへ渡し、部品は送出しない） | 「⌘V 送出・貼り出しは結線側の責務」の境界再設計を明記 | 意図的改善 | HistoryPanel.kt:160-175 / Kmp/ui/P1-REPORT.md:444-457（§12）。→据置 |
| H-19 | ShortcutRecorder.swift:6-7,106-113（UI が Carbon 生値へ変換して返す） | KeyRecorder.kt:14-16（NSEvent modifierFlags 生値を返し、Carbon 換算は SettingsModule.kt:194-201） | 「UI 部品も core もビットの意味を知らない」境界への再設計。保存値同一系（⌥⌘=0x900 検証） | 意図的改善 | KeyRecorder.kt:14-16 / Kmp/ui/P1-REPORT.md:333（§10-3）。→据置 |
| H-20 | AppDelegate.swift:10 / SettingsWindow.swift 各所（「⌥⌘V」等をソースにリテラル直接） | KeySymbols.kt:5-29（⌃⌥⇧⌘ を `\uXXXX` 定数化し全経路从这里参照+strcheck 恒久検査） | 実機 mojibake 事故（「⌥⌘U」→「で発U」）実測を受け表示文字列をソース符号化チェーンから切り離す恒久対策 | 基盤強制（実測事故由来） | KeySymbols.kt:5-9 / doc/kb-kotlin-native-appkit.md §5 / Kmp/ui/P1-REPORT.md:209-229（§8.1(2)）。→据置 |
| H-21 | AppDelegate:125-160（メニューは起動時 1 度命令的構築。menuNeedsUpdate は貼付権 title と presentation.refresh のみ） | MenuKit MenuController（MenuNode 宣言→rebuild）+ ShellApplication.kt:345（開く直前に全再構築）。submenu 開放時に rebuild すると壊れる実機陷阱（F3）に「main メニューのときだけ発火」ガード（MenuKit.kt:262） | 宣言的 rebuild への置換。陷阱への対策も明記 | 意図的改善 | MenuKit.kt:251-263 / doc/plan-kmp-visual-parity.md:100（F3）。→据置 |
| H-22 | AppDelegate:256-261（`if #available(macOS 27.0)` で `.visible` 宣言的設定） | MenuImageVisibility.kt:35-87（NSInvocation で `setPreferredImageVisibility:` 発火+KVC read-back。成否は read-back で正直判定） | klib 未導出のため runtime ごし。「結線不能」の旧診断が import 漏れ誤診だった訂正記録あり | 基盤強制 | MenuImageVisibility.kt:22-33,61-66 / Kmp/ui/P1-REPORT.md:702-735（§16）,815-832（§17-1）。→据置 |
| H-23 | AppDelegate:180-199（編集メニュー `#selector`/`Selector(("undo:"))`） | ShellApplication.kt:442-462（`sel_registerName` 文字列+コンストラクタ積） | 「K/N 生成名の揺れ（addItemWithTitle）を避け…」明記 | 基盤強制 | ShellApplication.kt:456。→据置 |
| H-24 | （正は ⚙ を OS 自動注入に依存） | ShellApplication.kt:322-326（SF `gearshape` 明示で再現） | 「正 ⚙ は OS 自動注入。K/N では明示して再現」と計画に記載 | 意図的改善 | doc/plan-kmp-visual-parity.md V 系 / ShellApplication.kt:322。→据置 |
| H-25 | SettingsWindow.swift:401-408（`integerValue = n` の素の整数表示・件数幅指定なし） | SettingsFormWindow.kt:427-430,825-831（`stringValue = n.toString()` plain 直書き・件数幅 56・initialFirstResponder=録音ボタン） | 実機 `8,787` 桁区切りと「青い全選択リング伸長」の実測対策と明記（F1 ラウンド） | 意図的改善 | SettingsFormWindow.kt:825-828 / doc/plan-kmp-visual-parity.md:98（F1）。→据置 |
| H-26 | SettingsWindow.swift:287（documentView 幅を scroll 可視幅へ制約結合） | SettingsFormWindow.kt:612-614,633-636（同じ制約結合。旧 514 固定は F1 で廃止） | 作業ツリーで一致化済み | 一致（F1 修正後） | SettingsFormWindow.kt:612-614。→据置 |
| H-27 | SettingsWindow.swift:526-538 `autostartToggled`（失敗文言で押し戻し・表示は isInstalled 実態） | SettingsModule.kt:57-60 + SettingsFormWindow.kt:940-949（facade が Unit を返すため**失敗押し戻し未実装**。意図フラグ保存→読み戻し表示。「§17 正直記録」明記） | 失敗時にスイッチが戻らない機能差。原因（facade が結果を返さない）は明記済み | 理由なし（延期明記） | SettingsFormWindow.kt:943-944 / Kmp/ui/P1-REPORT.md:934（§17-7 #5）。→**D-23** |
| H-28 | AppDelegate.swift:484-492 `helpLines`（バージョン/モジュール数/履歴件数/ホットキーの実態） | SettingsModule.kt:172-184 `helpLines()`（設定値由来の暫定文言・「司会差し替え前提」と明記） | ヘルプ tab の実態表示が未達（司会領域待ちの既知負債） | 理由なし（延期明記） | Kmp/ui/P1-REPORT.md:931（§17-7 #3）。→**D-24** |
| H-29 | HistoryPanel.swift:113-219（オーバーレイ形状・520×380・rowHeight 26・検索欄・選択配列・番号キー/↑↓・^J^K・IME ガード） | HistoryPanel.kt:381-404,515-577,708-714（同一構成。styleMask=128/level=3/material=13 生値照合済み） | 一致（一時期 titled 不透明だったのを正へ修正した履歴まで記録） | 一致 | Kmp/ui/P1-REPORT.md:361-385（§11）,519-520（§13）。→据置 |

### I. 共通基盤（設定保存・ID・ログ・入口）

| # | 正 | K/N | 書き方の差 | 区分 | 根拠・推奨 |
|---|---|---|---|---|---|
| I-1 | Core AppSettings.swift:27-30（`UserDefaults.standard` に直接读写） | core `AppSettings(store: KeyValueStore)` + shell PreferencesStore.kt:19-21（`NSUserDefaults(suiteName="app.konpeto.konpetools")` を注入） | suiteName を本番 bundle ID に固定し**Swift 版と同一 plist に一致**させる移行設計。メモリ実装注入でテストが実設定を汚さない | 意図的改善（移行の要と明記） | PreferencesStore.kt:9-15 / Kmp/ui/P1-REPORT.md:331（§10-3）。→据置 |
| I-2 | AppIdentity.swift:7-16（bundleID/releaseRepo/signingTeamID の単一データ源） | 定数散在: PreferencesStore.kt（SUITE_NAME 等×2）・bind LaunchAgent.kt・PresentationSupport.kt・MacPasteboardBridge.kt（.self）・UpdateModule.kt:211-218（URL/TeamID。「暫定」自認） | K/N 側に AppIdentity 相当の集約箇所がない。AGENTS「散在リテラルにせず Core の既定値に集める」に抵触（2 箇所が自認） | **理由なし**（自認付き負債） | →**D-20** |
| I-3 | （Swift `defaults.set(Integer)` 直接） | PreferencesStore.kt:27-41（`setObject` の id 引数自動ブリッジ。NSNumber 経由 64bit。「numberWithLongLong は klib で compile 不可（実測）」「setInteger: は 32bit なので通さない」明記） | 装箱の避け方が実測由来 | 基盤強制 | PreferencesStore.kt:28-30 / Kmp/ui/P1-REPORT.md:332（§10-3 陷阱）。→据置 |
| I-4 | DiagLog.swift:10-33（`diag.log` へ**debugLogEnabled ON の間だけ**追記。NSLog は診断路として信用ならなかった実測教訓（2026-12-20 kb-window-tiling）） | Main.kt redirectStdoutToLogFileUnlessTty（tty でないとき stdout 全体を konpeShell.log へ無条件。stdout 行バッファ化は kb §10 実測対策） | K/N に debugLogEnabled のゲート結線なし（Kmp ソースに debugLogEnabled の使用なし）。全量常時書きと ON の間だけ書く、は診断戦略として意味が違う | **理由なし**（戦略差の議論なし） | →**D-21**（要議論） |
| I-5 | main.swift:5-7（`--lt-serve` ヘッドレス入口） | Main.kt（`--lt-serve` で PresentationServe.run。NSApplication delegate はトップレベル保持で GC 対策と実測教訓明記） | 入口様式一致。delegate 保持は K/N 固有の必要な記述 | 一致（+基盤教訓明記） | Main.kt:17-19。→据置 |
| I-6 | Core AppSettings（clamp・フォールバック・「常駐アプリは起動が最優先」） | core AppSettings.kt（契約写し。壊れた値は store 側 null→clamp で救う。64bit 保持） | 壊れ値救済の意味論まで一致 | 一致 | AppSettings.kt:4-13。→据置 |
| I-7 | （UserDefaults は synchronize 不要運用） | PreferencesStore.kt（各 set 時に `defaults.synchronize()`） | 現行 macOS で不要な明示同期を毎回呼ぶ。理由の記載はない | **理由なし**（軽微・№10） | →**D-17** |
| I-8 | HistoryItem.swift（`Date` 保持） | HistoryItem.kt:14-19（epoch ミリ秒 + `nowEpochMillis()` 注入口。「テストでは固定値」） | 時間表現を platform 依存から守る設計を明記 | 意図的改善（D-7 境界） | HistoryItem.kt:9-12,21-22。→据置 |

---

## ③ 是正候補まとめ（D-1〜D-31・優先度順）

優先度: **高**=挙動が正より劣る/回帰の疑い・**中**=機能差またはユーザー知覚差・**低**=整理・コメント・軽微。

| D-n | 領域 | 内容 | 行 | 優先 | 推奨 |
|---|---|---|---|---|---|
| D-1 |  clipboard | 記録ポーリングタイマーを `.common` モード登録へ（正は「メニューを開いている間も計時が止まらないよう」と明記して common。K/N は default mode でメニュー開閉中ストップ。K/N は .common 実装済み） | A-3 | 高 | **是正済 2026-12-27** |
| D-2 | clipboard | ⌘V 送出遅延 150ms → 正と同じ 60ms（または 150ms の実測根拠を計って明記）。コメント「Swift PasteEngine と同じ小遅延」を実値に合わせ修正 | A-2 | 高 | **是正済 2026-12-27** |
| D-3 | ホットキー | 録音開始/終了で `BindHotKeys.suspendAll()/resumeAll()` を結線（facade は現存・HotKeys.kt:172-195。旧根拠「facade が無い」は失効。未結線だと録音中に登録済みホットキーが recorder に届かない） | B-4 | 高 | **是正済 2026-12-27（R3・C+司会）** |
| D-4 | 更新 | checkOnce/manualCheck をバックグラウンド化（curl `--max-time 30` の同期実行がメインを固める。presentation funnel の GCD バックグラウンド化を流用可）。併せて正同様「ダイアログ開期中も busy を握る」 span に | U-1, U-2 | 高 | **是正済 2026-12-27（R3・B+司会結線）**。再トリガー=正 `guard !isBusy` と同一の無視 |
| D-5 | 更新 | 中断残骸掃引: UpdateModule.kt:126 のコメント（「Swift と同じ」）に対する実装が無い。実装するかコメントを「未実装」に改める | U-3 | 中 | **是正済 2026-12-27（R3・B）** 実装側で解消（範囲差は U-10 に正直記録） |
| D-6 | バッテリー | フォールバックポーリング 5.0s 直書き → core `DEFAULT_BATTERY_POLL_INTERVAL`（1.0s・正の実機運用で決まった値）を結線で使う。5s 推奨の実測根拠も無記載 | E-3 | 中 | **是正済 2026-12-27（R3・B+司会結線）**。実測ログ fallback=1.0s |
| D-7 | バッテリー | `system_profiler` 最大容量の非同期キャッシュ移植（P2-R2 送りの既知負債。core 間隔定数 600s は移植済み。メインで叩かないこと） | E-2 | 中 | 移植（P2-R2） |
| D-8 | clipboard | アクセシビリティ権限なしの初回誘導ダイアログ結線（「AX タイル結線ラウンドでまとめる」送り） | A-4 | 中 | 移植 |
| D-9 | UI-設定窓 | 「設定…」メニューを toggle ではなく show 意味論（開き済みなら前面化のみ）へ | H-1 | 中 | **是正済 2026-12-27（R3・C+司会結線）**。ホットキー開閉は toggle 維持（正と同型） |
| D-10 | UI-設定窓 | 件数フィールドの `controlTextDidChange` 相当（入力中即時反映）を追加 | H-2 | 中 | **是正済 2026-12-27（R3・C）**。下限未満無視・欄書換なしも正と同条件 |
| D-11 | UI-録音 | 採否条件を `isWhitespace` 相当（Tab・改行等も不採）へ | H-3 | 中 | **是正済 2026-12-27（R3・C）** |
| D-12 | UI-録音 | KeySymbols に ⌦(U+F728)・␣(U+20) を追加 | H-4 | 中 | **是正済 2026-12-27（R3・C）**。U+2326/U+2423 hexdump 一致 |
| D-13 | UI-メニュー | ホットキー変更後のメニュー表記追従（正 syncMenuShortcutDisplay 相当）を追加。現行は ⌥⌘V 固定 | H-5 | 中 | 次回寄せる（R3 外・R4 候補） |
| D-14 | UI-履歴窓 | ヘッダ文言を正に合わせる（正「履歴」のみ ⇔ K/N「貼付履歴（上限 200）」）。根拠だった §11 記載が正と矛盾していたため意図的改善から格上げ | H-6 | 中 | **是正済 2026-12-27（R3・C+司会結線）**。「履歴」一字一致 |
| D-15 | UI-履歴窓 | reuse ID を正 `"HistoryRowView"` かコメントのいずれかで一致させる（コメント :705 の「同じ文字列」が誤記） | H-7 | 低 | コメント/値どちらでも可 |
| D-16 | UI-メニュー | 独立 status item を `squareLength` に寄せるか、可否を実測して記録（現行 variableLength・埋め合わせ注記のみ） | H-8 | 低 | 実測→判断 |
| D-17 | 共通 | PreferencesStore の `synchronize()` 毎回呼びを削除（挙動差なしの見込み・要確認） | I-7 | 低 | 削除可 |
| D-18 | UI-録音 | 部品を継承→合成にした理由・「同時 1 本」を窓側スロットにした理由をコメント 1 行ずつ追記（挙動は同等） | H-9 | 低 | コメント追記 |
| D-19 | タイル | TileRecord に実着地 tileRect を保存（現行は `parkedAt` で Tile.unit から再計算。「簡略」の一言のみ・サイズ制約でズレ着地した窓の留まり判定が正と違う余地） | C-5 | 低 | 次回寄せる |
| D-20 | 共通 | bundleID / releaseRepo / signingTeamID / 目印 UTI の定数を core に集約（正 AppIdentity.swift 相当。AGENTS「散在リテラル禁止」。UpdateModule.kt:213-218 と PreferencesStore.kt:11-14 が「暫定」と自認） | U-7, I-2 | 低 | 次回寄せる |
| D-21 | 共通 | 診断ログ戦略の收束: 正 DiagLog（`debugLogEnabled` ON の間だけ diag.log）⇔ K/N konpeShell.log 無条件全量＋プレゼン/タイル runtimeLog が stdout のみ（diag.log・debugLogEnabled への対応なし）。どちらが正か議論して寄せる | I-4 | 低 | 要議論 |
| D-22 | clipboard | writeForPaste の自目印の値（text ⇔ 定数 "konpetools"）と本文書込口（setString ⇔ writeObjects）の等価性を実測検証し、問題なければ理由コメントを追記 | A-5 | 低 | 検証→コメント |
| D-23 | UI-設定窓 | autostart 失敗時の押し戻し（facade が成否を返さないため未実装。「§17 正直記録」の送り） | H-27 | 低 | 移植 |
| D-24 | UI-設定窓 | ヘルプ tab の実態表示（バージョン/モジュール数/履歴件数）を司会差し替えで確定（暫定文言の送り） | H-28 | 低 | 移植 |
| D-25 | プレゼン | 死んだ SSE 接続の能動検知（正は stateUpdateHandler で failed/cancelled を即時除去。K/N は sendAll 失敗時まで幽霊購読者が残る）。「次 heartbeat で落ちるだけなので実害なし」の裁定記録でも可 | G-4 | 中 | **是正済 2026-12-27（R3・A）** 正の NWConnection 購読は fd attach API が klib に 0 件で移植不能（kb §11）→ recv(MSG_PEEK\|MSG_DONTWAIT) の 100ms sweep で意図移植。検査 3 本 |
| D-26 | プレゼン | percent デコーダ自前（k-core/PresentationHTTP.kt）の理由未記述。commonMain API 欠如なら kb-kotlin-native 追記で基盤強制へ昇格、否则 正 API 準拠の根拠をコメント化 | G-15 | 低 | **裁定済 2026-12-27（R3・A）→基盤強制**（commonMain 在籍実確認・kb §11）。据置 |
| D-27 | プレゼン | export 名スタンプの暦計算自前（civil_from_days・床除算）の理由未記述。同上 | G-16 | 低 | **裁定済 2026-12-27（R3・A）→基盤強制**。据置 |
| D-28 | プレゼン | funnel 操作を直列専有 opQueue（正・レビュー#4 由来）→ グローバル並行キュー+CAS にした理由の記述なし。意図あるならコメント化、なければ正に寄せる | G-29 | 中 | **明文化済 2026-12-27（R3・A）→意図的改善**。司会裁定=**据置**: A の新事実（正は busy guard がタスク内で実質発火せず連打が後でキュー実行される＝正のコメントと実挙動の不一致）に対し、K/N の CAS 破棄は**正の意図「操作中は無視」に一致**するため意図優先。正の実挙動完全一致（~10-15 行）はユーザー希望時のみ |
| D-29 | プレゼン | ルート分岐 style（switch+配列 pattern → if 直列）の裁定記録なし（等価性高・コメント 1 行で可） | G-14 | 低 | **明文化済 2026-12-27（R3・A）→基盤強制（言語事実）**。据置 |
| D-30 | プレゼン | QR 空 text 先行 null ガード（K/N のみ）の理由コメントなし。CIQRCodeGenerator の空入力挙動対策なら 1 行で解消 | G-34 | 低 | コメント追記 |
| D-31 | プレゼン | CLI `--port` 追加（K/N のみ・正は env/設定のみ）の用途記述なし。検査台が使うならコメント、使わないなら削除候補 | G-25 | 低 | 用途コメント or YAGNI 削除 |
| D-32 | UI-設定窓 | （回帰レビュー R1）R3 の D-10 実装が `field !== count` ガードで **F5 と同型のブリッジラッパ罠**（controlTextDidChange の即時反映が実機で常に不発→サイレント死）。`!=`（isEqual: 写像）へ修正+自己検査に「Getter 読み戻し新ラッパ」ケース添加（実測 新ラッパ=true 適用=true） | H-2 | 高 | **是正済 2026-12-27（回帰レビュー後・司会）** |
| D-33 | UI-メニュー | （回帰レビュー S1）MenuController が rebuild ごとに新 selector を採番し**恒久蓄積**（メニュー 1 回開放で ~17 個・sel_registerName 解除不能）。インスタンス tag+rebuild 時 seq リセットで名前収束化。回帰検査 selectorReuse 追加 | — | 中 | **是正済 2026-12-27（回帰レビュー後・司会）** |
| D-34 | 更新 | （回帰レビュー S2）更新 first/daily タイマーが default mode（正 Updater.swift:31-38 は `.common`）。ClipboardModule（D-1）と同じ明示登録形へ。D-1 と同族の残存差分として発見 | U-1 系 | 低〜中 | **是正済 2026-12-27（回帰レビュー後・司会）** |
| D-35 | プレゼン | （回帰レビュー S3）stop 中に funnel 背景 op が後着すると「停止済みなのに funnel 開いたまま」セッションがあり得る（K/N・正どちらも直列 join 無し=同型リスク。証跡 plist が受け皿）。実機で出たら次 heartbeat 前に menu 停止→reset | G-29 系 | 低 | 据置（正同型・証跡回収） |
| D-36 | バッテリー | （回帰レビュー S5）PowerNotifications の IOPS 通知枠が単一スロット（2 番目の register を黙って true で弾く）。現状購読者 1 個で無害。**第 2 購読者を出すときは多スロット化が前提** | — | 低 | 記録（構造制約として KDoc 化済み） |

---

## ④ レビュー体の限界（この表の信頼域）

1. **読み取り専用の机上突合**。ビルド・実機動作確認はしていない（本タスク制約）。区分と行番号は
   コード・コメント・報告書の grep 実測だが、「挙動差が実際にユーザーへ出るか」は未実測。
   実機確認が必要な行（D-16 squareLength、A-5 目印等価性、E-4 アイコン微差など）は推奨に明記した。
2. **時間基準が動く**。基準は HEAD `9b3bb10` + 未コミット 4 ファイル（2026-12-26 21:5x）。
   タイル（F2）と設定窓（F1）はレビュー作業中に作業者が更新中で、引用行番号は数時間以内に
   ずれる可能性がある。特に TilingModule.kt / Accessibility.kt / SettingsFormWindow.kt。
   F2 修正がコミットされると C-1〜C-3 は HEAD 基準でも成立する（そのときこの注は古くなる）。
3. **根拠の自己申告性**。「意図的改善」の多くは K/N 側コメント・P1/P2-REPORT の**自己申告**に
   依存する（司会が独立検証していない）。申告と実装の乖離は D-5（残骸掃引コメント）で実際に
   検出した。他の「意図的改善」行にも同種の乖離が残っている可能性がある。
4. **突合体 2 体の表を取り込み・司会再検証済みだが網羅の保証はない**。UI 体（観点1〜9）と
   プレゼン体（21+32 行）は、司会が代表行を現物 grep で再検証したが全行の再実測はしていない。
   プレゼン体は `wakePill` 等の**実在しない識別子**を旧表に含んでおり（本リポジトリに 0 件と
   再検証で確定）、本表からは除外した。同種の幽霊行が取り込み漏れ/残存として混入している
   可能性はゼロではない。
5. **範囲外**: Swift 正の `Resources/PresentationWeb`（フロント JS/TS）⇔ K/N 共有成果物は
   同一アセット共有のため対象外。`scripts/lt-check` 検査台内部、`Kmp/*/build/` 生成物、
   `doc/` の過去 plan の記述正確性も対象外。Core の BatteryDisplay / SelfUpdate / PresentationState の
   common ロジック単体（240 テストで担保済みの契約層）も行にしていない（境界・結線側の差に集中）。
6. **判断を司会に委ねた行**: D-21（ログ戦略）は「どちらが正か」の設計判断が必要でレビュー体では
   裁定しない。E-4（アイコン微差）と H-22（imageVisibility）は実機目視の確認済みではない。
   G 領域の `基盤強制*`（kb 条目なし・コメント実測のみ）は、kb-kotlin-native への追記が済めば
   正式な基盤強制に昇格する（プレゼン突合体の推奨 follow-up）。
