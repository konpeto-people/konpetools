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
