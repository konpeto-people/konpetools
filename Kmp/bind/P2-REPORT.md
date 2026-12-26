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

---

# P2-B ラウンド 4（2026-12-26 続・M22・refactor/kotlinMultiPlatform）— タイルのドラッグ復帰（tilingDragRestoreEnabled）

対象: Swift `TilingCenter` dragRestore 系（「即時復帰版」ユーザー要望 2026-12-19）→ `shell/system/TilingModule`。
**R3 §G の設計メモは推測だった部分があったので正ソースへ再照合して差し替えた**（差分は §A）。

## A. 正の再読で確定した方式（R3 §G メモとの差分・重要）

| 観点 | 正（Sources/TilingCenter.swift） | R3 §G のメモ | 対応 |
|---|---|---|---|
| マウス監視 | **全局監視もボタン状態読みも存在しない**。0.1s Timer で焦点窓の **AX frame を毎ティック再取得**し、**静止基準からの実変位**でドラッグ検出（クリック誤発火系譜の結論・kb-window-tiling） | 「ボタン離灯 AND 判定」を提案 | ボタン観測は**作らない**で正へ寄せた（お題の `mouseState` 引数も不要だった=正直報告） |
| 復帰 | **自動戻しあり**: 確定（変位>24pt）で**サイズだけ浮元へ即 set**（位置はドラッグ側に譲る・無視するアプリに再試行≤3）→ 位置が据わる（4 tick 静止≈ドロップ）で**位置+サイズ一括フル復元**→追跡解除 | 「自動戻しせず追跡解除推奨」 | 正へ差し替え |
| 判定の基準 | **実着地基準**（目標矩形とは照合しない・12pt ズレ着地が普通）。初回/猶予窓（0.3s・自己 setFrame 収束の誤認防止）で基準受け。未確定中は静止で位置基準・サイズ毎ティック受け直し | — | 同仕様で実装 |
| 保持情報 | TileRecord(pid, **appElement 保持**, tileRect, prevFrame, appliedTile, appliedScreenIndex) + 監視 8 状態（lastWatchedOrigin/anchorOrigin/landingSize/dragConfirmed/identitySkipLogs=3/dragSettleTicks/liveResizeTries/graceUntil）。**appElement を持ち回らないと焦点窓再取得の CFEqual が安定しない**（実測教訓） | — | `watchedApp: AxAppHandle` として保持 |
| 手放し | 設定 off→停止（lastTile 保持）/アプリ終了・追跡窓クローズ→forget/浮元サイズ確認→完了/着地サイズから >4pt 乖離（手動リ・ネイティブドラッグタイル）→対象外 | — | 全分岐実装+golden |

閾値は正の実測なき既定値を同値踏承し TilingModule companion の命名定数化（GRACE_NS=0.3s・MOVE_EPS=2pt・CONFIRM_DISPLACEMENT=24pt・SIZE_EPS=4pt・IDENTITY_CONTINUITY=4pt・SETTLE_TICKS=4・LIVE_RESIZE_TRIES=3・IDENTITY_SKIP_LOGS=3・DRAG_WATCH_TICK_SEC=0.1）。

## B. bind facade 追加（`facade/Accessibility.kt`・3 口）

- `AxAppHandle`（`BindAccessibility.appHandle(pid)`）— **appElement 保持**（正 TileRecord.appElement 相当）。`focusedWindowHandle()` は focused→windows 先頭代用（正 `focusedWindow(of:)` 同形）
- `AxWindowHandle.sameWindowAs(other)` — 同一性ゲート。**K/N 実測: `platform.CoreFoundation.CFEqual` は import 不可**（deprecated: Unable to import this declaration・2.4.21）→ **プロキシのポインタ同一**で代替し、荒く壊れた方向は正と同じ「枠連続 ≤4pt で乗り換え」ゲートが拾う構造（identitySkipLogs の逃げ道と同じ）
- `BindAccessibility.isApplicationRunning(pid)` — NSRunningApplication + `isTerminated()`（K/N はプロパティでなく関数呼び・実測）。正の終了判定と同意味

K/N 実測（klib strings に無くプローブで確定）: `NSTimer.timerWithTimeInterval(t, repeats=true, block={})` + `NSRunLoop.currentRunLoop.addTimer(timer, NSRunLoopCommonModes)` は**効く**（司会結線が Swift と同型に書ける）。`String.format` 陷阱は R3 と同じなので再現しないよう `${d.toInt()}` で回避。

## C. TilingModule API（Timer 生成は呼び出し側・モジュールは状態機械）

- `TilingModule(dragRestoreEnabled = { settings.tilingDragRestoreEnabled })` — **core AppSettings `KEY_TILING_DRAG_RESTORE`**（default ON=Swift 同値）への結線 lambda。OFF は arm せず・走行中なら次回ティック内で停止（lastTile は保持=次 apply の prevFrame 守り）
- `applyTile` 末尾で `armDragWatch()` 自動（正 apply 末尾 startDragWatchIfNeeded と同じ・write 失敗時も arm 試行）
- `isDragWatchArmed()` — 司会 Timer の「回す/止める」ゲート
- `tickDragWatch(obs, settingsEnabled, targetAlive, nowNanos): DragWatchEvent` — **純粋寄り状態機械**（AX/設定呼びなし）。`DragObservation.{FocusUnavailable, Tracked(frame,handle), DifferentWindow(frame,handle)}` を注入 → 遷移イベント（`StoppedBySetting/TargetReleased/SkippedFocusRead/SkippedIdentity/BaselineSet/Awaiting/LiveSizeSet/RestoreComplete/OutOfScope/FullRestore`）
- `dragWatchTick(nowNanos)` — 実環境の薄い外側: gate 読み→保持 app で焦点窓再取得→同一性観測→tick→set 系イベントの AX 実行（LiveSizeSet→`setSize` のみ／FullRestore→`setFrame`）。権限なしは `SkippedFocusRead` が続き状態が進まない（正の静かな no-op 同様）
- `stopDragWatch()/lastTileFrame()`（既存）: 監視だけ止める/記録参照

### 遷移表（golden W1〜W10 と 1:1・偽観測注入で決定的検証済み）

| # | 状態→入力 | イベント | 副作用 |
|---|---|---|---|
| W1 | 設定OFF: arm / any tick | `DisabledBySetting` / `StoppedBySetting` | アームしない/監視停止（lastTile 保持） |
| W2b | アーム直後 0.3s 猶予窓: frame | `BaselineSet(猶予窓)` | 基準受けのみ・**書き込みなし** |
| W3a/b/c | 焦点窓読めず / 窓明け / 初回 | `SkippedFocusRead` / `Awaiting` / `BaselineSet(初回)` | 初回=実着地を基準化（目標矩形と照合しない） |
| W4 | クリック揺れ ≤10pt | `Awaiting` ×n | サイズ無触（不発） |
| W5a | 静止基準から変位 >24pt | `LiveSizeSet(1, justConfirmed)` | **サイズだけ浮元へ即 set**（位置無触） |
| W5b | 据まったがサイズ未反映 ×2 | `LiveSizeSet(2/3, settle 1/2)` | 再試行（据わりカウント同時進行・正と同順） |
| W5c | 試行尽きた後 4 tick 静止 | `Awaiting`(3/4)→`FullRestore(現在位置+浮元サイズ)` | 一括フル復元→**追跡解除**（lastTile 消す） |
| W6 | 次ティック枠サイズ=浮元 ±4pt | `RestoreComplete` | 追跡解除 |
| W7 | 着地サイズから >4pt 乖離 | `OutOfScope` | 手動リサイズ/ネイティブタイル=対象外・解除 |
| W8 | 焦点窓が別: 枠連続 ≤4pt / 幽霊枠 | `Awaiting`(乗り換え続行) / `SkippedIdentity(残り3→0)` | 幽霊枠は判定に入れない |
| W9/W10 | アプリ終了 / 追跡窓読めず | `TargetReleased` | forget（lastTile も消す） |

## D. 検証結果（2026-12-26）

| 検証 | 結果 |
|---|---|
| `:bind:build`（facade 3 口追加込み） | **緑** |
| `:shell:build` | **:shell 直下 Main.kt:41 のみの赤**（Main.kt は working tree 未コミットの他エージェント WIP。`0uL.convert()` に `import kotlinx.cinterop.convert` 不足と見られる 1 行・**B 領域外なので触っていない**）。**system/ 配下（自分の全ファイル）は同一 compile でエラー 0** + standalone kotlinc-native（core+bind klib）で単体緑 |
| `demo-tile.sh` 1) controller | PERMISSION-PENDING（従来どおり正常） |
| `demo-tile.sh` 3) TilingModule.selftest | **GREEN**（golden+巡回+リーク+**ドラッグ遷移 W1〜W10 全 OK**・headless 完走） |
| `demo-tile.sh` 4) drag-live（新規節） | PERMISSION-PENDING（権限なし正常経路・exit 0。applyTile note=取得失败 status=-25211 → NSApp(.accessory)+**NSRunLoopCommonModes Timer 結線**の到達点まで実演） |
| 回帰: facade / hotkey / ps / http / ax | GREEN / HEADLESS-GREEN / GREEN / GREEN / PERMISSION-PENDING（正常） |

## E. 司会への結線例（ShellApplication・1 行ずつ）

```kotlin
// 0) applicationDidFinishLaunching（NSApp(.accessory) 起動後）。settings は core AppSettings 実体
val tiling = TilingModule(dragRestoreEnabled = { settings.tilingDragRestoreEnabled }) // KEY_TILING_DRAG_RESTORE（default ON）
// 1) ショートカット登録（既存・applyTile 末尾で armDragWatch 自動）
tiling.registerShortcuts(settingsEnabled = { settings.tilingEnabled })

// 2) Timer は司会所有。記録がある間だけ張る（正「タイル記録が無い間は動かない=常駐コスト 0」と同形）
private var dragTimer: NSTimer? = null
private fun syncDragTimer() {
    if (tiling.isDragWatchArmed() && dragTimer == null) {
        val t = NSTimer.timerWithTimeInterval(TilingModule.DRAG_WATCH_TICK_SEC, repeats = true, block = {
            val ev = tiling.dragWatchTick() // 純呼び。set 系イベントは内部で AX 実行済み
            when (ev) {                     // 終了系イベントで張り直し判定
                is TilingModule.DragWatchEvent.TargetReleased,
                is TilingModule.DragWatchEvent.RestoreComplete,
                is TilingModule.DragWatchEvent.FullRestore,
                is TilingModule.DragWatchEvent.OutOfScope,
                is TilingModule.DragWatchEvent.StoppedBySetting -> { syncDragTimer(); Unit }
                else -> Unit                // Awaiting/BaselineSet 等は毎ティックの正常（ログは遷移系のみ推奨）
            }
        })
        NSRunLoop.currentRunLoop.addTimer(t, NSRunLoopCommonModes) // 正 RunLoop.main.add(.common) と同 mode（K/N 実測効く）
        dragTimer = t
    } else if (!tiling.isDragWatchArmed() && dragTimer != null) {
        dragTimer?.invalidate(); dragTimer = null
    }
}
// 3) ショートカットハンドラ／メニュー項目は applyTile の直後に syncDragTimer() を呼ぶ
//    （設定 ON→OFF の切替直後は次回ティックで StoppedBySetting → 同じ syncDragTimer で止まる）
```
簡略代替: 0.1s の常時 Timer を張り `dragWatchTick()`（未 arm なら即 `NotArmed`）に済ませる手もあるが、
正の「記録がある間だけ」構造に寄せるなら上の sync 形を推奨。設定 UI（チェックボックス）は C/司会枠。

## F. 実機待ち（R4 追加分）

1. **ドラッグ復帰の実マウス E2E**: `drag-live` は HEADLESS 到達点（PENDING）まで。実測は
   **KonpeTilingDemo.app と同一 bundle ID のバイナリ**として draglive kexe を差し替えて実行
   （オーバーライド許可は bundle ID 紐付・R2 教訓）。的窓をドラッグ →
   「LiveSizeSet（サイズだけ戻る）→ FullRestore」の実体感 + 的ログ MOVED 照合。
2. 本番 ShellApplication 結線（§E）後の実機確認 — 司会/C 枠。
3. R2 からの継続: KonpeTilingDemo オーバーライド許可・AX 系ほか（変更なし）。

## G. 司会への障害報告（B 領域外・触っていません）

- `Kmp/shell/.../shell/Main.kt:41` — `0uL.convert()` が `Unresolved reference 'convert'`。**Main.kt は working tree に
  未コミットの変更あり＝他エージェント/司会の WIP 中**（コミット 47004c3 由来とは限らない）。
  `import kotlinx.cinterop.convert` 追加か `0L` 化で直る 1 行。**shell 直下は司会結線領域**なので未修正。
  これにより `:shell:build` は HEAD の時点で赤（自分の領域の赤ではないことは同一 compile のエラー一覧と standalone 緑で切り分け済み）。

## H. 追加/変更ファイル（B 領域）

- `Kmp/bind/src/.../facade/Accessibility.kt` — AxAppHandle/appHandle・sameWindowAs・isApplicationRunning（3 口追加）
- `Kmp/shell/src/.../shell/system/TilingModule.kt` — dragRestoreEnabled 結線口・ドラッグ監視一式・閾値定数・golden W1〜W10
- `Kmp/shell/src/.../shell/system/DragLiveMain.kt` — 新規（司会結線実演ホスト・standalone main）
- `Kmp/bind/scripts/demo-tile.sh` — 4) drag-live 節追加

---

# P2-V（見た目完全一致）B ラウンド（2026-12-26・refactor/kotlinMultiPlatform）— 司会結線用 3 口

計画: `doc/plan-kmp-visual-parity.md`。対象=V1 テーブルの「B: 状態 facade / B: 文案」3 項目。
**メニュー行の装配・NSAlert 生成・RunLoop/Timer 結線は司会**。正 Swift は読み取り照合のみ。

## A. 貼付権限 状態+誘導（`facade/Accessibility.kt` 追記）

正照合: `PasteEngine.swift:67 isTrustedForPaste = AXIsProcessTrusted()` ／ `AppDelegate.swift:505-509 openPastePermissionSettings`（guard !trusted → showPermissionPrompt → URL open）／ `AppDelegate.swift:210-212 pastePermissionTitle`。

| 口 | 正との対応 |
|---|---|
| `BindAccessibility.isGrantedForPaste(): Boolean` | `AXIsProcessTrusted()` 同一実体 |
| `BindAccessibility.pastePermissionMenuTitle(): String` | 「貼付権限: 許可済」/「貼付権限: 未許可（クリックで設定）」一字同一 |
| `BindAccessibility.PASTE_PERMISSION_SETTINGS_URL` | `x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility`（正 509 行と**一字同一**） |
| `BindAccessibility.openPastePermissionSettings(): Boolean` | 正と同じ一連: 許可済→false で何もしない → `requestAccess(prompt=true)`（showPermissionPrompt 相当・`AXIsProcessTrustedWithOptions`）→ `NSWorkspace.sharedWorkspace.openURL(NSURL)`（K/N で openURL 効くこと実測） |

**27.3 注意（正が同じ URL なので踏承・正直記録）**: この URL の到達ペインは 27.3 では旧「アクセシビリティ」から「システムとアプリ保護」配下へ再編済み（R2 実測）。正 Swift も同じ URL を開くので**挙動は正と一致したまま、両者とも 27.3 では意図した一覧に着地しない可能性**がある。実機での見た目確認は司会/C 枠（差し替えるなら正 Swift も同時に直す話）。

検証（dev・権限なしでの実値）:
```
bind-facade PASTE isGrantedForPaste=false（dev は false の実値をそのまま印字） title='貼付権限: 未許可（クリックで設定）' URL正同一=true
bind-facade PASTE: PASS（状態/文案/URL 正同一）
```
実 open は `--open-paste-settings` フラグ時のみ（設定窓を勝手に開かない）。

## B. バッテリー変更通知源（新規 `facade/PowerNotifications.kt` + `BatteryModule` 口）

正照合: `BatteryCenter.swift:75-79` = `IOPSNotificationCreateRunLoopSource({context in …Unmanaged.fromOpaque… center.refresh()}, Unmanaged.passUnretained(self))` + メイン RunLoop 追加。

**実測結果: K/N でも正と同型が効く**（代替ポーリングは不要だった）。プローブログ（2026-12-26）:
```
source created non-null=true typeID=46
CFRunLoopAddSource(main, defaultMode) ok
pump 1.5s result=3   # kCFRunLoopRunTimedOut=無イベント（この機はバッテリーなし=正常）
```
自己検証（C トランポリン→ハンドラ発火結線の実走）:
```
bind-facade IOPS register=true active=true testFire fired=1 unregistered=true
shell-system-battery: iops-source register=true testFire fired=1 unregistered=true（実イベントは実機抜差しで確認）
```

**K/N 実測陷阱（新規・再現勿れ）**:
- `kotlin.native.ref.StableRef` は **この K/N 2.4.21 で import 解決不可**（Unresolved reference）→ 正の「context で self を回す」は真似できず、**HotKeys と同じ「staticCFunction + ファイルスコープ変数保持」**に差し替え（スロット 1 個・context 未使用）。GC で閉じ Trap 対策は「トップレベル保持」で同じ教訓が効いた
- `staticCFunction { … }` の無名 lambdas が返す `Unit?` が C の `()->Unit` と型不一致 → 発火本体を別関数にして末尾 `Unit` 明示

口（`BatteryModule`）:
- `startPowerNotifications(onChange: () -> Unit): Boolean` — 購読開始。**追加先は正と同じメイン RunLoop defaultMode** なので onChange は**メインスレッドで直接**飛ぶ（正の `DispatchQueue.main.async { refresh() }` と同じ位置・K/N では追加ホップなし）。**前提: メインスレッドから呼ぶ／すでに RunLoop が回っている**（Swift の `battery.start()` が NSApplication 起動後なのと同前提）
- `stopPowerNotifications()` / `isPowerNotificationActive()`
- `BindPowerNotifications.testFire()` — pump 不要の結線検査口（本番では使わない）

**司会結線例**（ShellApplication・正 BatteryCenter.start 相当）:
```kotlin
// applicationDidFinishLaunching（NSApp 起動後）で:
battery.startPowerNotifications {                       // IOPS: プラグ抜差し/充電変化でメインに飛ぶ
    val st = battery.currentMenuState()                 // changeKey ガードで無変化時再描画しない（結線側）
    if (st.changeKey != lastKey) { lastKey = st.changeKey; /* メニュー書き換え */ }
}
// フォールバックポーリング（正の 5s Timer・defaultBatteryPollInterval）は司会所有:
val poll = NSTimer.timerWithTimeInterval(5.0, repeats = true, block = { /* 上の再評価と同じ */ })
NSRunLoop.currentRunLoop.addTimer(poll, NSRunLoopCommonModes) // .common ならメニュー開閉中も飛ぶ
```

## C. アップデート手動確認（`UpdateModule.manualCheck()` + `AlertCopy`）

正照合: `Updater.swift:44 checkFromMenu = check(auto:false)`（`guard !isBusy`）・105/111/124 presentNotice（単 OK）・133-138 confirm（2 ボタン）・174 適用失敗 notice。文案は `AlertCopy` に**一字コピー**（golden で一字比較検証済み）。**NSAlert 生成/runModal は司会**。

### 結果→NSAlert→ボタン動作 対応表（manualCheck の返り値）

| ManualCheckResult | NSAlert | ボタン→動作 |
|---|---|---|
| `Busy` | **出さない**（正 checkFromMenu guard） | — |
| `Notice(messageText)` | messageText のみ +「OK」 | OK→閉じるだけ |
| ↑ UpToDate 文案 | `KonpeTools v0.9.0 は最新です。` | |
| ↑ WaitingAsset 文案 | `新バージョン v9.9.9 が見つかりましたが、更新 zip のアップロードがまだ完了していません。少し後に再確認してください。` | |
| ↑ Failed 文案 | `アップデート確認に失敗しました。\n<理由>` | |
| `ConfirmUpdate(messageText, informativeText, target)` | `新しいバージョン v<ver> があります` / `現行 v<cur>。\nダウンロードして今アップデートしますか？` +「今アップデート」「あとで」 | 今アップデート→`applyUpdate(target,…)`（**dryRun 既定・本番名常時拒否の安全装置不変**）／あとで→`markDeclined(target.version)` |
| （適用失敗 notice・applyUpdate 経路） | `アップデートに失敗しました。\n<理由>\n現行版のまま継続します。`（正 174・check 失敗と**別文案**） | OK→閉じる |

**manualCheck は declined をスキップせず必ず結果を返す**（auto=true のみ declined で黙る=正と同仕様）。
正との差分（正直）: 正はダイアログ表示中も isBusy を握るが、K/N は同期 return のため**ダイアログ開期中の busy は握らない**（applyUpdate 側に個別 busy gate あり）。`DEFAULT_APP_NAME="KonpeTools"`（正 105 行の埋め込みリテラル同値）— 司会が demo で "KonpeShell" を渡すと文案もそちらになる（意図した引数化）。

検証: `demo-update.sh` 緑（AlertCopy 5 文案 golden + manualCheck 分岐 5 本込み pass=22 fail=0。ConfirmUpdate/UpToDate/WaitingAsset はフェイクマニフェスト実経路、Failed/busy は pure）。

## D. 検証サマリ（2026-12-26）

| 検証 | 結果 |
|---|---|
| `:bind:build` | **緑** |
| `demo-facade.sh` | **GREEN**（PASTE/IOPS-NOTIFY 新節込み pass=6 fail=0） |
| `demo-update.sh` | **GREEN**（bind 21 + module 22・AlertCopy/manualCheck 新規 golden 込み） |
| `demo-tile.sh`（回帰） | tiling-module GREEN（**drag W1〜W10 全 OK**）+ controller/drag-live PERMISSION-PENDING（正常） |
| `demo-ax.sh`（Accessibility.kt 変更の回帰） | PERMISSION-PENDING（正常） |
| BatteryModule selftest（standalone・新 iops 節） | GREEN（`iops-source register=true testFire fired=1 unregistered=true`） |
| system/ 4 ファイル combine standalone compile | **エラー 0**（BatteryModule+TilingModule+UpdateModule+DragLiveMain） |
| `:shell:build` | 現時点 **:ui の他エージェント WIP で赤**（`ui/components/ProbeTmp.kt:30 NSBitmapImageRep?` 型不一致）。:ui で停止するため :shell まで到達せず——**B 領域の赤ではない**（standalone combine 緑で切り分け）。先の Main.kt:41 `0uL.convert()` は working tree に残存（司会領・未接触） |

## E. 変更一覧（B 領域）

- `Kmp/bind/src/.../facade/Accessibility.kt` — 貼付権限 4 口（isGrantedForPaste/pastePermissionMenuTitle/PASTE_PERMISSION_SETTINGS_URL/openPastePermissionSettings）
- `Kmp/bind/src/.../facade/PowerNotifications.kt` — **新規**（BindPowerNotifications: IOPS source 購読/testFire/解除）
- `Kmp/bind/src/.../facade/FacadeSelfTest.kt` — PASTE/IOPS-NOTIFY 節追加
- `Kmp/shell/src/.../shell/system/BatteryModule.kt` — startPowerNotifications/stop/isActive + selftest iops 実走節
- `Kmp/shell/src/.../shell/system/UpdateModule.kt` — ManualCheckResult/manualCheck + `AlertCopy` 文面表 + golden

## F. 届かなかった点（正直記録）

1. **IOPS の実イベント発火**は結線（source+RunLoop+トランポリン）の実測まで。プラグ抜差しでの `FIRED` 実測はバッテリーのある実機待ち（この機は pump TimedOut=無イベントで正常）。
2. **正の context=self パターンは K/N で再現不能**（StableRef 解決不可）→ スロット 1 個のファイルスコープ保持に変換。複数購読者が必要になったら表方式（HotKeys の entries 型）へ広げる必要あり。
3. 27.3 の設定ペイン再編（§A 注記）は正も同じ URL のため**正と同等の欠点**として残る。実機見た目確認は司会/C。
4. `openPastePermissionSettings` の実 open は dev で**未実行**（無許可時に設定窓を勝手に開かないため。`--open-paste-settings` で司会環境実行可）。
5. `:shell:build` は他エージェントの :ui WIP で到達不可（§D）。

---

# P2-V 実機反馈ラウンド 2・F2（2026-12-26）— ⌘→/⌘← 連打後の適用滞留（B タスク）

症状: 連打後、入力をやめてもタイリング変更が暫く続く。報告順=指示どうり（正読解→時計打ち→対策→回帰）。

## A. 正の該当経路（読み取り実測）・結論から

- `HotKeyCenter.handle` → `entry.handler()` は**同期**（Carbon C コールバック＝メインのイベントディスパッチ内で完結）。`fireTiling` → `tiling.apply` も同期。**正にイベントの間引き・合流・破棄は存在しない**。
- 正が滞留を踏まない理由: `apply` 自体が**一発 set（pos+size 2 write ≈ ms レベル）で即戻る**設計。収束確認は `setFrame` の **asyncAfter(0.05s) 非同期連鎖（≤3 回）**が担い、連鎖は開始時の `setFrameGeneration` を引き継ぐ。途中で新しい apply（**gen++**）が入ると連鎖は「新しいセットで無効化 — 連鎖放棄」で自己消滅（**連打時のちらつき対策・正 M18**）。つまり「古い作業を後に書かない」機構は**正にある**。
- **K/N 移植漏れが真因**: R2 の `AxWindowHandle.setFrame` は「同期 usleep 版」（KDoc に『連打時の非同期連鎖化は R3 検討』と明記のまま未実施）。applyTile が発火ハンドラ内で **読み戻し不一致毎に 50ms sleep×最大3 + AX 往復 ≈150ms+ を同期ブロック** → Carbon イベントがキューに積み上がり、入力をやめた後も N×150ms 適用が続く＝実症状と一致。
- 対策は**正の機構（gen ゲート＋非同期検証連鎖）の移植**で解決。新しい破棄・間引きロジックは作っていないので**差分表行きの新設挙動なし**。非同期手段を asyncAfter → **一度限り NSTimer(.common)** に置き換えたのは基盤強制（K/N に dispatch block API なし）— F4 差分表の「基盤強制」区分でよい（新規の設計差ではない）。

## B. 時計打ち（実測ログ・開発シェル=権限なしの到達点）

計測器: `shell/system/TileTimingMain.kt`（新規・二プロセス。的=bindTilingTarget、applyTile と同一系列の AX 呼称を個別 wall-clock 計測）。`demo-tile.sh` 5) 節から実行。

```
shell-tile-timing op=appHandle ms=0.0
shell-tile-timing op=focusedWindowHandle ms=33.3   # 初回のみ（AX IPC 初期化の一時コスト・2~3 回目からは 0.0）
shell-tile-timing op=isFullScreen ms=0.0
shell-tile-timing op=frame(pos+size) ms=0.0
shell-tile-timing op=NSScreen.screens ms=0.1
shell-tile-timing op=applyTile[0 RIGHT_HALF] ms=0.1 # 権限なし no-op 路
shell-tile-timing op=pump0.35s(verify chain) ms=0.1 result=4 / 534.3 result=4 / 549.2 result=3（外れ値は下記）
shell-tile-timing op=GC.collect ms=0.0              # GC 仮説は否定（明示 collect は 0ms）
```

- **AX 通信自体は速い**（失敗 IPC は ~0ms、初回のみ ~30ms の一時初期化）。遅延の本体はコード側 sleep。
- **外れ値の正直記録**: 権限なし状態で pump（CFRunLoopRunInMode 0.35s）が約 2 回に 1 回 **~550ms**（result=4 HandledSource / 3 TimedOut が混在・3 回再現）。発火してくる source は当プロセス外（HIServices/TCC の未許可リトライ経路と推定されるが**当方領域で正体確定は不能**）。権限あり実機では発生経路が違うため、実機.timing で再確認項目として残す（実機ログに出れば司会へ）。
- **実 ms（収束・sleep・set）は実機のみで取れる**: 同一 bundle ID バイナリで `tiletiming.kexe` を実行すると ①全呼称の実 ms ②**旧同期 setFrame vs 新連鎖の比較 1 発**（`OLD-sync setFrame(比較)` attempts 付き）③`shell-system-tile: apply … set=…ms` / 連鎖ログ（再適用/連鎖放棄）が出る。

## C. 採用した対策（正へ寄せる・棄却との対比）

| 案 | 採否 | 理由 |
|---|---|---|
| 正の gen ゲート＋非同期検証連鎖の**移植**（applyTile=一発 set 即返回） | **採用** | 正に実在（M18）。「古い連鎖が後から窓へ書く」を gen ズレ→Abandoned で排除 = 実質「最新のみ反映」。新設挙動なし |
| 「適用実行中の新発火は最新 1 件だけ保持」等の**新設キュー/間引き** | 棄却 | apply が ms 級に戻れば滞留自体が消える（N×ms は体感なし）。破棄は正にない挙動で差分表行きになるため不要な限り作らない |
| Carbon `EnableEventCoalescing`/`SetEventCoalescingMatch` | **棄却（使用不能を実測）** | 27.3 SDK ヘッダに**存在せず**（HIToolbox CarbonEvents.h の coalescing は mouse moved/drag 用の `SetMouseCoalescingEnabled` のみ・ホットキー無関係）。bind の platform.carbon（Carbon/Carbon.h cinterop）にも出ない。カーネル側の発火合流に頼る設計は不可能 |
| dragWatch の同期 sleep 排除 | **併せて実施** | FullRestore が同期 setFrame（tick の .common 枠を塞ぐ）→ 正同様「一発 set＋検証連鎖」へ。LiveSizeSet は既に単発 `setSize`（正と同形・変更不要を確認） |

実装（`TilingModule.kt`）: `setFrameGeneration`（正と同義）/ `writeFrameOnce`（facade 追加・正 setFrame a0 セット本体相当）/ `frameVerifyDecision`（**純関数**・判定順も正コールバックと同順: gen ズレ→放棄、読み不可→静かな終止、≤1pt→収束、attempt 尽きた→諦め、他→再適用）/ `scheduleFrameVerify`+`frameVerifyTick`（一度限り NSTimer 0.05s・**.common mode**・メインスレッド直発火）。
正との差分（正直）: ①asyncAfter→NSTimer は基盤強制（上記）②`ApplyReport.landed/attempts` は applyTile で `null/1`（収束観測は連鎖側へ移った。**司会結線側は landed/attempts に依存しないこと**）③正の DiagLog 相当の実行ログを `shell-system-tile: apply … set=…ms` / 連鎖遷移で出す（実機の時間分解ログがこれになる）。

## D. 決定的検査と回帰（2026-12-26）

| 検証 | 結果 |
|---|---|
| 連鎖 golden C1〜C6（偽枠注入・headless。C3=gen ズレで古い連鎖が**書かない**、C6=連打後 古い連鎖 Abandoned×2＋最新のみ ReSet） | **全 OK**（tiling-module: GREEN に組み込み） |
| `demo-tile.sh`（3 selftest=W1〜W10+C1〜C6 / 4 drag-live / **5 tile-timing 新節**） | GREEN / PENDING 正常 / PENDING 正常（失敗 IPC 実測まで） |
| `:bind:build` / **`:shell:build`** | 緑 / **緑**（前回阻塞の ui WIP と Main.kt convert は着地済み） |
| demo-facade / demo-update / demo-ax | GREEN / GREEN / PENDING 正常 |
| shell/system 5 ファイル combine standalone compile | エラー 0 |

## E. 実機待ち

1. **連打症状の解消確認**（ユーザー）— apply が ms 級＋検証連鎖は非同期なので滞留は消えるはず。残れば実機の `shell-system-tile: apply … set=…ms` 連打ログを見る。
2. **実 ms 取得**: 同一 bundle ID バイナリで `tiletiming.kexe --pid=<的> --rounds=6`（demo-tile.sh 5) と同じ実行。`OLD-sync setFrame(比較)` と新連鎖ログの対比が「1 件あたり内訳 ms」の最終証拠になる）。
3. 権限なし pump の ~550ms 外れ値（§B）が権限あり実機でも出るか（出れば source の正体を別途追う）。

## F. 変更一覧（F2・B 領域）

- `Kmp/bind/src/.../facade/Accessibility.kt` — `writeFrameOnce`（非阻塞一発 set）追加・`setFrame` 同期版は selftest/デモ/診断専用と明記
- `Kmp/shell/src/.../shell/system/TilingModule.kt` — gen ゲート・検証連鎖（frameVerifyDecision 純関数+NSTimer 実行側）・applyTile/FullRestore を非阻塞化・実行ログ追加・golden C1〜C6
- `Kmp/shell/src/.../shell/system/TileTimingMain.kt` — 新規（時間分解計測ホスト・standalone main）
- `Kmp/bind/scripts/demo-tile.sh` — 5) tile-timing 節追加

---

# P2-V R3（2026-12-27・差分表是正ラウンド・B タスク）— D-4 / D-5 / D-6

基点 6a1e81e（司会の D-1/D-2 是正済み）。対象行: U-1/U-2（D-4）、U-3（D-5）、E-3（D-6）。
**司会領（ShellApplication/ui/presentation）は未接触**。まとめ表③は司会。

## 1. D-4（高）更新チェックのメイン同期 → バックグラウンド化:**是正（司会結線移乗待ち）**

### 方式（実績寄せ）
funnel 待ちと同じ **GCD グローバルキュー → メインキューへ戻す**（PresentationRuntime.kt:389-397 実測済み型。`dispatch_async`+lambda は bind デモで実証済）。正の「Task.detached 背景→結果だけ MainActor」（Updater.swift:13,61）と同型。新規 API（`UpdateModule`・**メインスレッドから呼ぶ**）:

- `checkOnceAsync(auto, onResult)` — 汎用。**実行中の再要求は callback を呼ばず silent return**（正 `check`/`checkFromMenu` の `guard !isBusy return` と**同一**。「排队/置換」は正にない挙動なので作らない→**挙動差なし=差分表 U 節の新規行不要**と判断）
- `autoCheckAsync(onResult={})` — 日次自動（startUpdateChecks 結線用）
- `manualCheckAsync(appName, onResult)` — メニュー手動確認。結果→ボタン対応は同期版と同一表
- 同期 `checkOnce/manualCheck` は**残す**（selftest/デモ/診断用。KDoc に「本番結線では使うな・curl max-time 30 がメインを固める」と明記=呼び出し契約不変）

### busy span（正 U-2 へ寄せた）
握り区間=**開始 guard → 背景 fetch/decide → メイン復帰 → callback（司会 runModal はメイン同期＝開期中そのまま握られる）→ handoff がなければ解放**。「今アップデート」は `applyUpdate` の handoff gate（`checkBusyHeldInCallback` マーク）で**握り継ぎ**（正の「適用失敗か terminate まで true」区間対応）。`declinedVersion`（メモリのみ・正は MainActor 属性）は背景で読まず**発火時に snapshot captured**（データ競合を作らない）。

### 構造検査（決定的・demo-update.sh 組み込み）
python3 **遅延サーバー**（1.0s sleep 後に same manifest）を新設し、`--async-base` で selftest が検査:
```
PASS D-4 構造: 発火直後にメインが戻る（遅延 1s の fetch を待たない・<150ms）（fire=0ms）
PASS D-4 ガード golden: 実行中の再要求で callback は呼ばれない（無視・排队/置換なし）（count=0）
PASS D-4 構造: callback は delay 経過後にメインで届く（背景→main 復帰・≥900ms）（count=1 elapsed=1200ms）
PASS D-4 構造: 再要求 포함 総 callback 回数は 1（二重 fetch/二重表示なし）（count=1）
PASS D-4 構造: 結果は同期版と同等（fake manifest→UpdateAvailable）
PASS D-4 構造: callback 復帰後 busy 解放（handoff なし区間）
PASS D-4 構造: manualCheckAsync も発火直後にメインが戻る / →ConfirmUpdate（正文案・メイン復帰後）
```
（ヘッドレス CLI で main queue を受け取る `CFRunLoopRunInMode` pump も gcd-probe で実測済み・selftest が同じ口を使用）

### 司会結線例（呼び出し契約は「同期戻り値→callback」へ移乗する 3 箇所・ShellApplication は触っていません）
```kotlin
// 1) startUpdateChecks のタイマー/初回ハンドラ（現 update.checkOnce(auto=true) を差し替え）
update.autoCheckAsync { r ->
    if (r is UpdateModule.CheckResult.Failed) println("$TAG update auto failed: ${r.reason}") // 正同様ほぼ無音
}
// 2) runManualUpdateCheck — 既存の when(r) 表をそのまま callback へ移すだけ
update.manualCheckAsync(appName = "KonpeShell") { r ->
    when (r) {
        is UpdateModule.ManualCheckResult.Notice -> { /* OK 表示→閉じる */ }
        is UpdateModule.ManualCheckResult.ConfirmUpdate ->
            if (confirm(r.messageText, r.informativeText)) { /* applyUpdate(r.target, …)・busy は握り継がれる */ }
            else update.markDeclined(r.target.version)
        UpdateModule.ManualCheckResult.Busy -> Unit // async では届かない（正 guard と同じ「無表示」）。branch 残留は无害
    }
}
// 3) ShellApplication.kt:86-88 の「dev で no-op なので同期で当面可」コメントは R3 で不要化（async 化で消す）
```

## 2. D-5（中）「コメントあり・実装なし」残骸掃引:**是正**（実地裁定）

| 残骸 | 裁定 | 内容 |
|---|---|---|
| U-3「過去の中断残骸を掃く（Swift と同じ…）」の直後に掃引コード無し | **実装**（コメント嘘のまま放置より正相当を実装） | `applyUpdate` に正 Updater.swift:194-199 の掃引（親 dir の `.konpetools-update-*` 削除）+ 正 190-192 の**クォート拒否ガード**を移植。facade 原語 `listDirNames`（opendir/readdir）+ `removeUpdateDebris`（接頭辞/絶対パス/ルート直下 の三重ガード）。接頭辞を `BindUpdate.DEBRIS_PREFIX` に集約（散在リテラル解消） |
| BatteryModule「IOPS 通知 + **60s** フォールバック」 | **コメント実態化** | 正は 1s（core 既定・実機運用由来）。D-6 と同時に実値へ修正 |
| BatteryModule「P2-R2 で非同期キャッシュとして**足す**」 | **コメント実態化** | P2-R2 は経過・未実装のまま→「**未実装**・差分表 E-2→**D-7** 移植送り（間隔定数受け皿済み）」と正直に |
| BatteryModule ヘッダ「メニューバー UI 結線は**まだやらない**・司会待ち」 | **コメント実態化** | 司会が V2 で StatusItemHost 結線済み（E-6）→実態反映 |

**A-5 型の自己申告乖離**: U-3 がまさにそれ（コメントが正相当の実装を主張）。実装側で解消。それ以外の system/ 内 grep 該当は実態と一致しているコメントのみ（追加の乖離なし）。
掃引範囲の正との差（**本番親 dir を掃かない**）は差分表 **U-10 に正直追記**（意図的改善=U-4 安全装置継続・系として正味効果同等）。

## 3. D-6（中）バッテリーフォールバック 5s 直書き → core 既定:**是正（B 側）・司会結線 1 行待ち**

- **core は触っていない**（`DEFAULT_BATTERY_POLL_INTERVAL = 1.0`（AppSettings.kt:206）が既に受け皿・正 `defaultBatteryPollInterval=1`（AppSettings.swift:233・5s→0.5s→1s の実機運用史）と同値）→ `:core:macosArm64Test` 240 は対象外（不変。現 core working tree は A の WIP で本タスクと無関係）
- **訂正（正直・自己申告）**: P2-V §P2-V-B で「正の 5s Timer」と書いたのは**誤り**（正=1s。5s は実測根拠のない当方推奨で、司会結線 ShellApplication.kt:241 の `5.0` 直書きに伝播した）。B 領域のコメントは実値へ修正済み
- 司会結線例（ShellApplication.kt:241 の差し替え 1 行）:
```kotlin
batteryFallbackTimer = NSTimer.scheduledTimerWithTimeInterval(
    app.konpeto.konpetools.core.api.AppSettings.DEFAULT_BATTERY_POLL_INTERVAL, // 1.0s（正既定・D-6 集約）
    this, sel, null, true)
```

## 4. 検証（2026-12-27）

| 検証 | 結果 |
|---|---|
| `:bind:build` / `:shell:build` | 緑 / 緑 |
| demo-update（**遅延サーバー新設**＋ module selftest pass=34: D-4 構造 8 + D-5 掃引/guard 4 新規、回帰 21+既存） | **GREEN** |
| demo-facade / BatteryModule selftest（standalone） | GREEN / GREEN |
| `:core` | 変更なし（D-6 は既存定数で足りた）→ 240 は司会合体で維持確認 |

## 5. 差分表の更新（自分の担当セルのみ）

U-1 → 是正済（司会結線移乗つき）/ U-2 → 是正済（非同期経路の span 寄せ）/ U-3 → 是正済（実装側）/ **U-10 新規**（掃引範囲差・意図的改善）/ E-3 → 是正済（B 側・司会 1 行待ち）。まとめ表③と D-n 表の状态は司会。

## 6. 変更一覧（B 領域）

- `Kmp/bind/src/.../facade/Update.kt` — listDirNames / removeUpdateDebris / DEBRIS_PREFIX（掃引原語・ガード）
- `Kmp/shell/src/.../shell/system/UpdateModule.kt` — async 3 口 + busy handoff + 掃引/クォートガード実装 + checkOnceInternal 分離 + selftest（D-4 構造 8 / D-5 4）
- `Kmp/shell/src/.../shell/system/BatteryModule.kt` — 実態と違うコメント 4 箇所を是正（60s/5s/まだやらない/足す）
- `Kmp/bind/scripts/demo-update.sh` — 遅延フェイクサーバー（D-4 構造検査）追加
- `doc/kb-swift-kotlin-divergence.md` — U-1/U-2/U-3/E-3 状态 + U-10 追記
