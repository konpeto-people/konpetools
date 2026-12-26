# P2-B ラウンド 2（2026-12-26・M22・refactor/kotlinMultiPlatform）— AX タイル（ウィンドウ整列）移植

所有領域: `Kmp/bind/` + `Kmp/shell/src/.../shell/system/`。git 操作なし・`--no-daemon`・
外部依存なし・`:ui` 非依存・日本語 /// は継続。仕様正: `Sources/TilingCenter.swift`（読み取り専用）。
前ラウンド（R1 facade・結線例）は `P1-REPORT.md` 末尾「P2 ラウンド 1」節。

新規/変更:
- `bind/.../facade/Accessibility.kt` に**書き込み口**追加（下記 §A）
- `bind/.../tilingdemo/TilingWriteDemo.kt`（コントローラ）+ `TilingTarget.kt`（的アプリ）新規
- `bind/build.gradle.kts`: executable `bindTilingTarget` 追加（`bindTilingDemo` は R2 新設）
- `bind/scripts/demo-tile.sh` + `bind/scripts/bundle-tilingdemo.sh` 新規
- `shell/system/TilingModule.kt` 新規（core.Tiling 結線・selftest 付き）

---

## A. facade 追加 API（`bind.facade`・書き込み対応）

```kotlin
// BindAccessibility に追加
BindAccessibility.windowHandles(pid): List<AxWindowHandle>     // 読み書き可ハンドル列挙
BindAccessibility.focusedWindowHandle(pid): AxWindowHandle?    // シートフォーカスは windows 先頭へ代用（Swift と同じ）
BindAccessibility.lastReadStatus(): Int?                       // 直近 AX 読み取り失敗コード

// 新類型
sealed interface AxWriteResult { Ok | PermissionDenied(status) | Error(status, reason) }
data class AxFrameApply(result, attempts, landed)              // 読み戻し実枠付き（M18 対応）
class AxWindowHandle internal (…) {
    fun frame(): AxRect?               // position+size（AX 空間・左上原点）
    fun isFullScreen(): Boolean        // "AXFullScreen"（klib に定数生成なし・文字列直叩き）
    fun setPosition(x, y): AxWriteResult
    fun setSize(w, h): AxWriteResult
    fun setFrame(target, maxAttempts=3, retryDelayMs=50): AxFrameApply
}
```
- **AXValue 生成は `AXValueCreate(kAXValueTypeCGPoint/kAXValueTypeCGSize, &CGPoint/CGSize)`**
  （Swift と同一経路）。解放は K/N 自動 RC（`CFRelease` 生成されず）。
- `setFrame` は **位置→サイズの順**（Swift setFrame の教訓: サイズ先だと clamp バグ）。
  50ms 読み戻しで ≤1pt 収束まで再適用（既定 3 回）。同期版（非同期連鎖化は R3 検討）。
- 内部に `axWriteDebug`（internal・既定 false）— 書込経路 step ログの切り分けスイッチ。

## B. shell/system `TilingModule : Utility`（id `window-tiling`）

責務分担は Swift TilingCenter と同じ（D-7/D-11）: bind=AX 読み書き / core.Tiling=純ロジック /
**ここ=触发+座標系+prevFrame 保持**。座標系は AX 空間（左上原点）統一で、Cocoa NSScreen からの
反転は `flippedY` の **1 箇所のみ**（kb-window-tiling の上下反転バグ踏承）。

- `registerShortcuts(settingsEnabled)`: Swift `AppDelegate.TilingShortcuts` と**同じ既定キー**
  （⌘← 左半 / ⌘→ 右半 / ⌘↑ 最大化 / 4 隅 ⌘⌃←→・⌘⇧←→）を `BindHotKeys` に登録。
  **設定 OFF 時はハンドラ内 no-op**（`settingsEnabled: () -> Boolean` ゲート）。
  設定の userShortcut 反映は設定結線後（司会/C と絡む・既定キーのみ）。
- `applyTile(tile, targetPid=null)`: frontmost（or 指定 pid）のフォーカス窓を
  read → `Tiling.nextHalfCycleStep`（半分巡回・M18 anchored 付き）→ `rectFor(unit, visible)`
  → `setFrame` → `ApplyReport(tile/target/landed/write/attempts/note)`。
  フルスクリーン窓・権限なし・窓なしは**静かな no-op（note に理由）**。
  prevFrame は 1 枠だけ保持（タイル中の貼り直しで元枠を守る・Swift と同じ割り切り）。
- `restoreLast()` / `lastTileFrame()`: 元枠戻し（selftest とドラッグ復帰 R3 実装で再利用）。
- **ドラッグ復帰（tilingDragRestoreEnabled）は R3 持ち越し**（Timer/RunLoop 監視が必要・
  常駐 RunLoop 結線が司会/C の枠と絡むため）。ドラッグ判定は「静止基準からの実変位」の
  教訓（kb-window-tiling）は R3 実装時に踏承予定。
- NSMenu 未結線（BatteryModule と同様・司会/C 待ち）。main 引数分岐用に `TilingModule.selftestExit()` あり。

### 計算一致 golden（Swift と同じ入力→同じ目標 frame・実画面で実測）

実画面 1920×1080（メニューバー 30px）: `axVisible(0) = ax(0, 30, 1920×1050)`
- **`RIGHT_HALF.unit(0.5,0,0.5,1)` → `ax(960, 30, 960×1050)`**（expectX=960.0 と ≤1pt 一致）OK
- 巡回: 左半の窓で ⌘→（+1）→ `RIGHT_HALF#0`（1 画面周回・core halfCycle と一致）OK
- `nextHalfCycleStep` の screenCount/anchored/direction の意味は core `Tiling.kt` と同一呼び出し。

## C. 書き込み実検証 — **自己照射 trap を実測し、二プロセス設計に切った**（重要・kb 行き）

実測の罠（27.3・非許可状態）:
1. **own pid への `AXUIElementSetAttributeValue` はライブラリ内で SIGTRAP クラッシュ**
   （exit 133。ワーカー・メイン両スレッドで再現。crash log 出ず・`lldb` は開発シェルから attach 不可）。
   → AX の「自分の窓を動かす」自己照射はサポート外と結論。**self-write 禁止**を設計に落とす。
2. own pid の AX read すら非許可では不安定（成功/-25205/-25208 が混在）→ 判定に使わない。
3. K/N 側の付随陷阱: `kotlin.concurrent.thread` は native 非対応（→ pthread+staticCFunction で
   実装したが、対別プロセス化によりメインスレッド同期形状へ戻した）。`String.format`・
   `System.currentTimeMillis` もこの構成では使えない（自前ログ/tick カウンタに置換）。

**二プロセス構成**（「自分のデモ窓を操作するのが安全」の要求満たし＋他アプリ実窓非接触）:
- `bindTilingTarget.kexe`（的）: NSApp(.accessory)+NSWindow 1 枚・ttl 秒表示。
  **AX は一切呼ばず**、自窓の Cocoa frame を AppKit 直接読み（権限不要）で `MOVED` ログ =
  「窓が実際に動いた」の**独立証拠経路**。
- `bindTilingDemo.kexe`（操る側・`--pid=<的>`）: `focusedWindowHandle(的pid)` → read →
  RIGHT_HALF 計算（core と同式・bind は :core 非依存なので 1 行展開コメント付き）→
  `setFrame(target)` → 読戻し ≤2pt 照合 → `setFrame(before)` 復元 → **write を同一枠に
  200 loop して resident 増分 <4MB のリーク検査**（AXValue/AXValueRef 解放の実測・対別プロセスなので安全）。
- `demo-tile.sh`: 的起動 → controller 実行 → 的ログ照合 → 判定。許可後は
  **バンドル内バイナリ（`KonpeTilingDemo.app`）を自動優先**（TCC はバンドル ID 基準）。
- `bundle-tilingdemo.sh`: `KonpeTilingDemo.app`（ID `app.konpeto.konpetools.tilingdemo`・
  **本番 ID 不使用**）ad-hoc 署名。許可するのは**コントローラのみ**（AX を呼ぶのが操る側だけなので）。

**HEADLESS 到達点（現状・権限なし）**: `demo-tile: PERMISSION-PENDING（正常経路 exit 0）`
— 的窓表示 + AX 試行 status=-25211（permissionDenied）まで。書き込み成功の緑は許可後。

## D. 検証結果（2026-12-26 時点・全部この順で緑）

| 検証 | 結果 |
|---|---|
| `:bind:build`（書き込み口+的アプリ含む） | **緑** |
| `:shell:build`（core WIP 着地後） | **緑** |
| `demo-tile.sh` 1) controller | PERMISSION-PENDING（正常・exit 0。的ログに窓表示確認） |
| `demo-tile.sh` 3) TilingModule.selftest | **GREEN**（golden+巡回一致+read リーク 200 diff<4MB。tileselfmain rc=0） |
| `demo-facade.sh`（R1 回帰） | **GREEN**（pass=4 fail=0 + plist 往復） |
| `demo-hotkey.sh wait:3` | **HEADLESS-GREEN** |
| `demo-ps.sh` / `demo-http.sh` | **GREEN** / **GREEN** |
| `demo-ax.sh` | PERMISSION-PENDING（従来どおり正常） |
| `bundle-tilingdemo.sh` | bundling+codesign verify OK（`build/bundle/KonpeTilingDemo.app`） |

## E. 実機待ちリスト（ユーザー操作が必要なもの）

1. **KonpeTilingDemo.app のオーバーライド許可** → `bash Kmp/bind/scripts/demo-tile.sh` 再実行で
   `tiling-demo: GREEN`（read→compute→write→restore + 的ログ MOVED + write リーク 200）を狙う。
   手順: `bundle-tilingdemo.sh` → 「システムとアプリ保護のオーバーライド」に .app 追加
   （demo-ax の grant-help と同じ 27.3 ペイン）。**許可後は再ビルド不要**（バンドル内バイナリ優先）。
2. KonpeTools 実アプリ（KonpeAxDemo 含む従来分）の許可・ホットキー発火投递 — 従来どおり継続項目。

## F. 司会への結線例（konpeShell main・NSApp(.accessory) 起動後）

```kotlin
// タイル既定キー登録（Swift TilingShortcuts と同じキー・設定 OFF はゲートで no-op）
val tiling = TilingModule()
val hkResults = tiling.registerShortcuts(settingsEnabled = { settings.tilingEnabled })
hkResults.filterIsInstance<HotKeyRegisterResult.Failed>()
    .forEach { statusMenu.markConflict(it.id, it.status) }  // 衝突 -9878 実測あり（R1）

// メニューからの直接適用（C のメニュー枠から）
val rep = tiling.applyTile(Tile.LEFT_HALF)   // frontmost に適用。ApplyReport.note に撤退理由
if (args.contains("--tile-selftest")) TilingModule.selftestExit()
```
注意: `BindHotKeys` と同じく **NSApplication 起動（GUI セッション接続）が前提**。
ドラッグ復帰・メニュー項目・3rd 系タイル（1/3・2/3）は R3/司会領域。

---

# P2-B ラウンド 3（2026-12-26 続・M22・refactor/kotlinMultiPlatform）— 自己アップデート移植

対象: `Sources/Updater.swift`（読み取り専用の本番仕様・314 行）→ bind facade 実行口 +
`shell/system/UpdateModule`。検証は **フェイクローカルサーバー + /tmp 使い捨てアプリ**で
download→検証→展開→（フェイク的への）スワップまで乾いた緑。**本番バンドルには一切触らない**。

## A. bind facade 追加（`app.konpeto.konpetools.bind.facade`）

| ファイル | 内容 |
|---|---|
| `Tools.kt` | `runToolImpl(exe, args): ToolRun`（**popen/pclose**。stdout+stderr 統合・`2>&1`。終了ステータス復号: 通常 exit / 信号死は負値）。`Process`（NSTask）が K/N の Foundation klib で使えないため、本番 Swift と同じ **macOS ネイティブ CLI を shell 経由で叩く**同型実行口。引数は `'…'\''…'` クォート（Swift の「パスに `'` 含むと拒否」より強い escapes 版） |
| `MiniJson.kt` | 外部依存禁止のため自前 JSON パーサ（RFC 8259 相当・`\uXXXX` 対応・**parse 失敗は例外でなく null**＝「更新しない」側へ倒れるフェイルセーフ）。`Json` sealed + `string()/array()` shortcut |
| `Update.kt` | **`BindUpdate` object**（実行口のみ・判定は shell/core）。下記 API |

`BindUpdate` API（対応する Swift 実体の対応物を括弧）:
- `fetchRelease(url, currentVersion, timeoutSec=30)`（URLSession GET→**curl** `-H Accept/User-Agent` 同形・`-w %{http_code}` で `FetchResult.Ok/HttpStatus/Transport` を型で分岐）
- `releaseFromJson(text): Release?`（GitHub API 応答→`tag_name`/`assets[].name/browser_download_url`）
- `downloadTo(url, destPath)`（curl -L・exit0 でも 0 バイト/不在なら失敗）／`unzipZip`（**ditto -x -k**・Swift と同じ）
- `bundleVersion(appPath)`（**PlistBuddy** で CFBundleShortVersionString）／`codesignTeamId`（**codesign -dvv** の `TeamIdentifier=` 行頭一致）
- `verifyStaged(app, expectVersion, expectTeamId=null)` — **検証 3 段を同じ順で**: 版数一致 → `codesign --verify --strict` → TeamID 行頭一致（sha は無い＝本番方針「署名が信頼アンカー」踏承）。`expectTeamId=null` は **デモ/CI 専用スキップ**
- `renderSwapScript(staged, bundle, work, waitPid, relaunch)` — Swift spawnSwapScript の再現（旧 pid `kill -0` 最大60s → `rm -rf` 残骸 → **mv 二段** → 退避成功時だけ復元 → quarantine 除去 → `open` 再起動 → `.konpetools-update.log`）。デモ差分: `waitPid<=0` で待ちスキップ、`relaunch=false` で open しない
- `installSwap(..., dryRun=true 既定)`（**安全装置**: 下記 C）

## B. shell/system `UpdateModule : Utility`（id `self-update`）

- **core `SelfUpdate.decide` を結線**（bind は :core 非依存なので判定は shell 側で使う設計・R3 方針どおり）。`ReleaseInfo` 変換は 5 行
- `checkOnce(auto)`: 現行版数 guard（parse 不能＝"development" は **更新しない**）→ fetch → decide。
  結果 sealed: `UpToDate / WaitingAsset / UpdateAvailable / Failed / SkippedDeclined`
  （`markDeclined(version)` で「あとで」メモリ保持・自動チェックのみ再通知しない＝Swift 同仕様）
- `applyUpdate(target, targetBundlePath, workDir?, downloadUrlOverride?, waitPid, relaunch, dryRun=true)`:
  download → unzip → verifyStaged → installSwap。`busy` ガード（`kotlin.concurrent.AtomicInt`・**`.value`**）
- 既定 URL/TeamID は `Sources/AppIdentity.swift`と同値の companion 定数（`RELEASES_LATEST_URL`/`SIGNING_TEAM_ID`。
  いずれ core 既定値へ集約するのが本筋＝AGENTS「既定値は Core」だが core 側は他領域のため暫定注記付き）
- 周期設計値: `STARTUP_DELAY_SEC=10` / `CHECK_INTERVAL_SEC=86400`（Swift `Updater.start()` と `AppSettings.defaultUpdateCheckInterval` と同じ値）。**Timer 結線は司会**（F 節）

## C. 安全装置（デモで本番置き換えを絶対に実行しない・LaunchAgent と同じ流儀）

1. `installSwap` は **dryRun 既定 true**（true の間は apply.sh を**生成も実行もしない**。`Planned(script)` 返却のみ）
2. 対象 bundle が**本番名 `KonpeTools.app` なら dryRun でも実モードでも常に拒否**（末尾名で判定・場所を問わない）。
   **解放パラメータは存在しない**（`BindLaunchAgent` の本番 ID 拒否と同じ）。本番適用経路は当面 Swift Updater が担い、
   K/N 側が本番パスを書き換える日を設計上作らない
3. パスに `'` を含むと拒否（Swift と同じ。スクリプトクォート壊れ防止）／staged 不在拒否
4. 検証 3 段のどれか失敗＝**live bundle に触る前に中断**（staged は work dir に残る・旧 bundle 無傷）
5. デモのフェイク app は**名前を `KonpeFake.app`** にして guard を回避（名前の guard が効いていること自体を
   golden の先頭 4 項目にしている）。ad-hoc 署名 app は `TeamIdentifier=not set` になり
   **本番 TeamID を渡すとフェイルセーフで弾かれる**ことを実測 golden にした

## D. 検証結果（2026-12-26 時点）

`bash Kmp/bind/scripts/demo-update.sh`（新規・HEADLESS 到達点）: フェイク API 3 種（Update/UpToDate/zip 谷間）+
配布 zip（`KonpeFake.app` 0.9.1・ad-hoc・`ditto -c -k --keepParent`＝本番と同じ形状）を
`python3 -m http.server 127.0.0.1` で配信、的は /tmp の `KonpeFake.app` 0.9.0。

| 検証 | 結果 |
|---|---|
| `:bind:build`（Tools/MiniJson/Update/bindUpdateDemo） | **緑** |
| `:shell:build`（UpdateModule 置き込み後） | **緑**（着地時。着地後に :ui＝C 枠 WIP が再破損・本ラウンド無関係。 standalone コンパイルで継続担保、下記） |
| `demo-update.sh` 1) `bindUpdateDemo` | **GREEN pass=21 fail=0**（安全装置 4 + fetch/parse/MiniJson 金型 + download/unzip + verify 3 段合否両面 + dry-run 未生成 + **実スワップ 0.9.0→0.9.1 + log "swap ok"** + リーク 200 loop diff<4MB） |
| `demo-update.sh` 2) `UpdateModule.selftest` | **GREEN pass=12 fail=0**（core decide 3 分岐 + dev guard + assetName 一貫 + 本番拒否 + dry-run Planned + fake checkOnce/UpToDate/WaitingAsset + dry→Planned・apply.sh 未生成 + 実適用版数差替+swap ok）。:ui 破損中は kotlinc-native + core/bind klib の standalone コンパイルで実行（スクリプト内蔵） |
| 回帰: `demo-facade` / `demo-hotkey` / `demo-ps` / `demo-http` / `demo-tile` | GREEN / HEADLESS-GREEN / GREEN / GREEN / PERMISSION-PENDING（正常）+ tiling-module-selftest GREEN |

K/N 陷阱追記（kb 行き候補）:
- Foundation klib は **NSTask（launchPath/launch 未生成）・NSString.create・NSURLSession 生成面が薄く**不可/不安定 →
  ツール実行は `popen/pclose`、JSON は自前（外部依存禁止方針とも整合）
- posix **`stat` は型/関数名衝突で K/N バインディングが読みにくい** → ファイルサイズは fopen+fseek/ftell
- `kotlin.concurrent.AtomicInt` は **`.value`**（`get()/set()` は別拡張に解決され「MatchGroup? と比較不可」等の変なエラーになる）
- Kotlin ソース `\\\\u0041`（4 backslash）はパーサに `\\u0041`（エスケープ不能）として渡る。JSON の `\u0041` を渡すには **2 backslash**。demo の MiniJson golden で実測踏んだ
- ad-hoc 署名の TeamIdentifier は `not set`（`codesign -dvv` の stderr 側。popen の `2>&1` 統合で拾える）

## E. 実機待ち（R3 追加分）

1. **更新確認の実 GitHub 応答への fetch**（`bindUpdateDemo` に `--base=https://api.github.com/repos/konpeto-people/konpetools/releases` 系を
   直接渡す運用は未実施・rate limit 403 の分岐確認程度はフェイクで済ませ済み。実ネットワーク確認は司会/GUI 枠）
2. **本番適用そのものは実機待ちにしない**（C-2 のとおり K/N 側に本番書き換え経路を作らない設計決定。
   将来 K/N シェルが本番になる日に司会+設計決定（DESIGN.md に D-* 追加）で初めて開く話）
3. R2 からの継続: KonpeTilingDemo/AX 許可・ホットキー発火投递（変更なし）

## F. 司会への結線例（konpeShell main・NSApp(.accessory) 起動後）

```kotlin
// 現行版数は本番で NSBundle（CFBundleShortVersionString）。読めず "development" なら checkOnce が自壊 guard で止まる
val updater = UpdateModule(currentVersionProvider = { currentBundleVersion() }) // NSBundle.infoDictionary 読みは司会/C 枠

// Swift Updater.start() と同じ周期: 起動 10s 後に 1 回、以後 1 日ごと（NSTimer・.common mode）
NSTimer.scheduledTimerWithTimeInterval(UpdateModule.STARTUP_DELAY_SEC.toDouble(), repeats = false) {
    checkAndAsk(auto = true)
    scheduleDaily(repeats = true) { checkAndAsk(auto = true) } // UpdateModule.CHECK_INTERVAL_SEC
}

fun checkAndAsk(auto: Boolean) {
    when (val r = updater.checkOnce(auto)) {
        is UpdateModule.CheckResult.UpdateAvailable ->
            // NSAlert「今アップデート / あとで」は司会/C 枠（モーダル中の busy 解除に注意）
            //   今アップデート → updater.applyUpdate(r.target, currentBundlePath, waitPid=getpid(), relaunch=true, dryRun=false)
        is UpdateModule.CheckResult.SkippedDeclined -> if (!auto) {/* 手動チェックなら無視して再確認してよい */}
        else -> if (!auto) statusPanel.show(describe(r)) // UpToDate/WaitingAsset/Failed は手動時のみ可視化
    }
}
```
- 「あとで」→ `updater.markDeclined(version)`（メモリのみ・Swift 同仕様）
- **上記 `applyUpdate` の実モード呼び出しは本番バンドル名では常に Rejected**（安全装置 C-2）。
  当面の**本番適用は Swift Updater が続投**し、K/N モジュールは確認・判定・通知・dry-run 準備までを持つ
  （K/N シェル本番化の日に結線仕様ごと DESIGN.md へ更新する前提・司会判断）
- メニュー項目（「更新を確認…」）・NSAlert 文案は司会/C 枠。UI なし headless では `checkOnce` だけで完結

## G. TilingModule R3 引き継ぎ — ドラッグ復帰の RunLoop 監視【設計メモのみ・実装送り】

Swift `WindowTiling` の「タイル後ユーザーがドラッグで動かしたら復元対象から外す/復帰」相当の載せ所:

- **載せ所は常駐 NSApp(.accessory) のメイン RunLoop**。新規スレッドも新規 CFRunLoop も作らない
  （HotKeyCenter がメイン RunLoop で Carbon イベントを回しているのと同じ土俵に寄せる）
- 方式: `NSTimer(.common mode)` 200–500ms tick の**純ステートマシン照会**を推奨。
  `TilingModule.tickDragWatch(nowMs: Long)` を追加し、内部は「前回 tick の frame 記録（`AxWindowHandle.frame` read のみ・write しない）」と
  「タイル適用直後の猶予ウィンドウ（適用後 ~1s は自分の write をドラッグと誤認しない）」だけ持つ
- ドラッグ判定は 2 条件 AND: ① frame がタイル frame から 1pt 以上ずれた ② その tick でマウスボタンが離れている
  （`NSEvent.pressedMouseButtons` bit 0。AX 読みと違い AppKit 呼び出しなので GUI セッション前提）
- 復帰（元 frame 戻し）はしない方針を推奨: Swift 版も「ドラッグされたら追跡解除」が主で、
  自動戻しは操作との競合が起きやすい。**追跡解除 + lastRestore からの復元対象除外**までを tick の責務にする
- 実装送りの理由: 監視の常駐枠（司会 main の Timer 所有かモジュール内所有か）が C/司会の shell 骨格と絡むため、
  F 節の Timer 結線と同時設計が安全。AX write 実測（E-1・R2 からの実機待ち）より先の話ではない点に注意

## H. 追加ファイル一覧（B 領域・コミット対象）

- `Kmp/bind/src/.../facade/Tools.kt` / `facade/MiniJson.kt` / `facade/Update.kt`（新規）
- `Kmp/bind/src/.../updatedemo/UpdateDemo.kt`（新規 kexe `bindUpdateDemo`・`bind/build.gradle.kts` に executable 追記）
- `Kmp/shell/src/.../shell/system/UpdateModule.kt`（新規）
- `Kmp/bind/scripts/demo-update.sh`（新規・HEADLESS 到達点）
