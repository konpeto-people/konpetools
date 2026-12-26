# P1-REPORT: エージェント C（ui）— K/N × AppKit UI デモ + バンドル化

担当: P1-C（plan-kotlin-native-migration「エージェント C『ui』」）
ブランチ: `refactor/kotlinMultiPlatform`（コミットは司会のみに従い、`git add`/`commit` していない）
環境: macOS 27.3 / Kotlin/Native 2.4.21 / Gradle wrapper 9.8.2（本実測）

## 0. 結論

- UI デモアプ（ステータスメニュー・ submenu・ target-action・ 設定窓（NSTabView+NSGridView）・
  履歴リスト（NSTableView+NSArrayDataSource）・ 録音部品（局所イベント監視））が
  **実機 GUI セッションで起動→窓表示→`terminate:` による終了までログで確認**
- `scripts/kn-bundle.sh` で ad-hoc 署名 .app 化 → `open` 起動 → zip 化 → 再解凍 → 再起動 → 終了、
  の Gatekeeper 相当運用ループが通る
- **K/N 2.4 では Kotlin のカスタムメソッドが ObjC runtime に一切露出しない** ため、
  target-action は `class_addMethod` + 静的 trampoline（`ObjCTargetAction.kt`）で接続した。
  これが本 P1 の最大の知見（§5-1、kb 行き推奨）

## 1. 実施内容（所有 path のみ変更）

| ファイル | 内容 |
|---|---|
| `Kmp/ui/src/macosArm64Main/.../DemoMain.kt` | main。NSApplication 保持・`NSApplicationActivationPolicyAccessory`・run()。モード: 既定 GUI / `--selftest`（ヘッドレス自己検証）/ `--gui-selftest`（GUI 実検証） |
| `.../DemoDelegate.kt` | AppDelegate 相当。NSStatusItem+NSMenu（submenu・ ライブ更新 `menuNeedsUpdate`・ representedObject dispatch）・ 単一インスタンスガード（Swift 側 D-12 倣い）・ 局所キー監視（⌥⌘M/S/H・ Esc・ 打鍵カウンタ）・ 自動検証用終了 sentinel |
| `.../DemoSettingsWindow.kt` | 設定窓。**NSTabView 2 タブ**（一般/情報）+ **NSGridView 行ぞろえフォーム**（NSTextField+NSStepper・ checkbox・ 録音ボタン・ 状態行）。「デモを終了」は `terminate:` 直結。`RESET_ID` 等の定数は topLevel（§5-6） |
| `.../DemoHistoryWindow.kt` | 履歴窓。NSTableView 1 列 + `NSTableViewDataSourceProtocol`（= NSArrayDataSource 系）で**ダミー 5 行**、view-based 描画 |
| `.../LocalKeyRecorder.kt` | 録音部品。**`NSEvent.addLocalMonitorForEvents`**（局所監視・ 権限不要）。kb-hotkey-recorder の教訓（同時 1 本・ Esc 中止は onCancel・ 修飾単体不可・ 0xF7xx 記号表）を移植。グローバルホットキー（Carbon）は :bind 領域なので不使用 |
| `.../ObjCTargetAction.kt` | **`installTargetAction`**: `class_addMethod`（platform.objc）で selector を実クラスに生やし、1 個の静的 trampoline → ハンドラ表 → Kotlin クロージャへ。§5-1〜4 の陷阱の実装回答 |
| `.../SelfTest.kt` | `--selftest`: メニュー全項目の target/respondsToSelector・ trampoline 往復（performSelector 実呼び出し）・ protocol selector 露出・ データソース 5 行・ clamp 全経路 |
| `.../DemoSettings.kt` `.../DemoLog.kt` | ダミー設定（:core 非依存）/ stdout+ファイルログ（`open` 起動でも読める） |
| `scripts/kn-bundle.sh`（新規） | kexe → .app（Info.plist 流用・ LSUIElement・ 署名 2 経路・ zip） |
| `Kmp/ui/build.gradle.kts` | **変更なし**（P0 の `konpeUiDemo` + entryPoint のまま通った） |

P1-C 完了条件との対応:

- メニュー表示→設定窓開閉→終了 のデモ操作: メニュー項目クリック（`demoMenuAction:`）+
  **局所イベント監視ショートカット**（⌥⌘M=メニュー popUp / ⌥⌘S=設定窓開閉 / ⌥⌘H=履歴窓開閉 / Esc=閉じる）で代替（グローバルは :bind 領域のため）
- 「終了」= `NSApplication.terminate:`（メニュー項目・ About 窓ボタン・ sentinel 共用）→ `applicationWillTerminate` ログ
- バンドル ID は **`app.konpeto.konpetools.ui.demo` 固定**（本番 ID・ 本番 Team 署名 ID 不採用。TCC 保護・ kn-bundle.sh 冒頭に绝对ルールとして明記）

## 2. 自己検証コマンドと結果（すべてこのマシンで実測）

```
cd Kmp && ./gradlew :ui:build --no-daemon                     # BUILD SUCCESSFUL（compile+Debug/Release link）
./ui/build/bin/macosArm64/konpeUiDemoDebugExecutable/konpeUiDemo.kexe --selftest
```
→ 全 selcheck `= true`、`trampoline ... roundTrip=true ([called:ping])`、`selftest: PASS`（exit 0）。
行サンプル:
```
selcheck item='終了' action=terminate: = true
selcheck trampoline respondsToSelector=true roundTrip=true ([called:ping])
selcheck applicationDidFinishLaunching: = true
datacheck history rows = 5 (期待 5)
```

GUI 実検証（`open` は GUI セッションへ起動する・ 開発シェルから有効）:
```
./scripts/kn-bundle.sh Debug adhoc
open ./Kmp/ui/build/bundle/KonpeUiDemo.app --args --gui-selftest
sleep 3; pgrep -f "MacOS/KonpeUiDemo"        # → ALIVE（pid 生存）
grep gui-selftest ~/Library/Logs/KonpeUiDemo/demo.log
# → gui-selftest: settingsVisible=true historyVisible=true（窓が window server 上で実際に表示）
touch /tmp/konpe-ui-demo-quit                 # 終了 sentinel
sleep 3; pgrep -f "MacOS/KonpeUiDemo"        # → GONE
tail ~/Library/Logs/KonpeUiDemo/demo.log
# → quit sentinel 検知 → terminate: 発火（メニュー終了と同経路）
# → applicationWillTerminate: good bye
```

Gatekeeper 相当（zip→解凍→起動→終了）:
```
./scripts/kn-bundle.sh Debug adhoc --zip
ditto -x -k Kmp/ui/build/bundle/KonpeUiDemo-Debug.zip <tempdir>
codesign --verify --strict <tempdir>/KonpeUiDemo.app   # OK
open <tempdir>/KonpeUiDemo.app                          # ALIVE → sentinel → GONE
```

単一インスタンスガード・ バンドルメタ: `codesign -dv` → `Identifier=app.konpeto.konpetools.ui.demo / Signature=adhoc / TeamIdentifier=not set`。`otool -L` の依存は全て `/usr/lib`・`/System/Library/Frameworks`（同梱 dylib 依存ゼロ）。

### 権限で弾かれた検証（正直記録・ 実機待ち）

| 手段 | 結果 |
|---|---|
| `osascript -e 'tell application "System Events" to tell process "KonpeUiDemo" to get name of menu bar items of menu bar 2'` | **AppleEvent タイムアウト (-1712)**（アクセシビリティ/自動化作業の TCC が開発シェルに出ない。プロンプトも出ずハング→120s 超） |
| `screencapture -x ...` | **could not create image from display**（画面収録権限なし。スクリーンショット提出不可） |

→ 「菜单栏に KD アイコンが出る・ メニュー項目が視認できる」は**ユーザー実機目視待ち**（§7）。
コード側の保証としては、§1 の target-action 全数 `respondsToSelector` + trampoline 実呼び出し +
`--gui-selftest` の窓可視化までを通している。

## 3. バンドル化手順（scripts/kn-bundle.sh）

```
./scripts/kn-bundle.sh                     # Debug + ad-hoc（開発シェルで可）
./scripts/kn-bundle.sh Release             # Release + ad-hoc
./scripts/kn-bundle.sh Debug adhoc --zip   # zip も（ditto -c -k --keepParent・ scripts/build.sh 準拠）
KN_SIGN_IDENTITY="Apple Development" ./scripts/kn-bundle.sh Release official
```

- kexe が無い場合は自動で `:ui:linkKonpeUiDemo<Config>ExecutableMacosArm64 --no-daemon` を実行
- 配置: `Kmp/ui/build/bundle/KonpeUiDemo.app`（**swift 側の `build/` には一切触らない**）
- Info.plist は `Resources/Info.plist` のキー構成を踏襲（LSUIElement=true・ NSPrincipalClass=NSApplication）。
  版数は `0.0.1-demo`（本番 MARKETING_VERSION と見間違えないため。D-14 の採番対象外）
- 署名 2 経路:
  - `adhoc`: `codesign --force --sign - --options runtime`。開発シェル可。ローカル検証専用
  - `official`: `KN_SIGN_IDENTITY`（既定 "Apple Development"）+ `--timestamp`。
    **GUI セッション（Terminal.app）でのみ成功**（kb-signing-tcc。開発シェルだと鍵束に鍵が無く失敗する）
- 検証出力: `plutil -lint` / `codesign --verify --strict` / 依存 otool -L

**実測**: 開発シェルでの official 経路は `codesign: "Apple Development": no identity found`
（`security find-identity -p codesigning` の一覧が空 = login 鍵束にアクセスできない）で失敗。
kb-signing-tcc の記述と完全に一致。正式署名・ notarize・ spctl 通用は GUI セッション＋配布時に司会/P3 の領分。

## 4. デモ設計上の注意（レビュー用）

- 依存方向: :ui は platform.* のみ。:core/:bind 非依存。外部依存ゼロ（AppKit interop は K/N 同梱の platform へ）
- **quit sentinel（`/tmp/konpe-ui-demo-quit`）はデモ専用の自動検証フック**。本番 shell には入れないこと（コード内コメント済み）
- 局所 monitor の順序（kb-hotkey-recorder 準守）: 後足し（録音）が先に受け、nil で吞むので
  アプリ全体ショートカット monitor と二重発火しない。打鍵カウンタは録音中のキーを数えない仕様
- `main` の delegate は strong 保持（NSApp.delegate は assign。解放防止）
- NSApp を触る非同期（sentinel スレッド）は `NSOperationQueue.mainQueue.addOperationWithBlock` でメインへ写してから `terminate:`

## 5. K/N × AppKit interop の陷阱（**kb 行き推奨**・ 実測で確定）

1. **カスタムメソッドが ObjC runtime に露出しない（最重要）**。`class X : NSObject()` の
   `fun demoMenuAction(sender: Any?)` は `respondsToSelector("demoMenuAction:") == false`。
   `class_copyMethodList` に出るのは init / override した protocol メソッド / K/N のメモリ管理 shim
   （`KUD_toKotlin:` 等）のみ。`@ObjCName` は露出に使えなかった（framework エクスポート用のためか効かず）。
   → **target-action は `class_addMethod` + trampoline が唯一の口**（`ObjCTargetAction.kt`）。
   旧サンプル集の「action = sel_registerName("onClicked:")」は 2.x ではそのまま刺さらない
2. `class_addMethod` / `object_getClass` / `class_copyMethodList` は **platform.darwin ではなく platform.objc**
3. IMP の型エンコーディング: `v@:@`（void）だと `performSelector:withObject:` 側が返り値を id として
   ARC 操作して **SIGSEGV（139）**。`@@:@`（id を返す・ nil 返却）で解決（handler は呼べていて return 経路で死んでいた）
4. `staticCFunction` の lambda が `return null` 一本だと返り値推論が `Nothing?` になり
   **バックエンド ICE**（`doesn't correspond to any C type: kotlin.Nothing?`）。
   `staticCFunction<Any?, COpaquePointer?, Any?, Any?> { ... }` と明示する
5. `SEL` 型は名前で import できない（正体は `CPointer<out CPointed>?`）。`sel_registerName` の返り値は
   そのまま `action` に渡せる。ただし `NSMenuItem.action` は**読み取り専用（val）**なので
   **構築時引数でしか入れられない**（後から `item.action = ...` は「val cannot be reassigned」）。
   一方 `NSControl.action`（NSTextField/NSStepper 等）は var で代入可。API が不揃い
6. **NSObject サブクラスの companion にフィールドを持てない**（`Fields are not supported for Companion of subclass of ObjC type`）→ topLevel const へ
7. ObjC enum 定数が型スコープに出るものがある: `NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory`
   （`NSControlStateValueOn`・ `NSWindowStyleMaskTitled` 等は従来どおりトップレベル。混在に注意）
8. `isXxx` スタイルのプロパティは関数として出る: `w.isVisible()`、設定側は `w.setReleasedWhenClosed(false)`
   （K/N の ObjC プロパティマッピングの癖。`isBezeled=` 等は代入形式で通らない）
9. protocol override の引数 null 許容は SDK アノテーション準拠: `applicationDidFinishLaunching(notification: NSNotification)` は**非 null**。`numberOfRowsInTableView(tableView: NSTableView)` も非 null（null 可で書くと overrides nothing）
10. ObjC クラス/メソッドの登録は**実行時動的**（Mach-O の `__objc_*` セクションに載らない）→ `strings`/`otool -oV` での静的調査は無意味。runtime API か自己検証コードで見る
11. platform klib（2.4.21 同梱）に **`NSMenuItem.preferredImageVisibility` は存在しない**（生成 SDK が新しい macOS 27 より古い）。
    副次効果: K/N バイナリは「macOS 27 SDK でビルドしたアプリ」の条件を満たさないので、
    kb-menu-icons の「メニュー項目画像が既定で全隠し」問題に**現状は当たらない見込み**（実機目視で確認待ち）。
    将来 P3 で SDK ポリシーが当たったら、cinterop（:bind 領分）で API を生やす必要がある
12. NSString* は Kotlin `String` として出る（`.length: ULong` 等は触れない）
13. この stdlib 構成では `kotlin.io.File`・ `kotlin.concurrent.thread` が使えない →
    ファイルは `NSFileManager`/`fopen・ fputs`、スレッドは `NSOperationQueue` で回した
14. `kotlinx.cinterop` API（`CGRectMake`・ `sel_registerName` 等）は file レベル `@OptIn(ExperimentalForeignApi::class)` が要る
15. `klib contents` は platform klib に対して不可（IR-less library）→ API 確認は**コンパイル・ プローブ**（型エラー表示で正体を見る）が最速

## 6. 残作業・ 司会への申請

- **PROGRESS.md**: タスク表への P1-C 行（✅ はユーザー実機確認後）と、新規 kb の関連ドキュメント登録を依頼
- **kb 分割案**: 上記 §5 を `doc/kb-kotlin-native-appkit.md` として起票し、`kb-kotlin-native.md` §6 相当の
  「ビルド競合」に追記（本 report をそのまま転用可）。doc/ は C の所有外なので起票は司会
- 本 P1 でルートファイル（`Kmp/settings.gradle.kts`・ `gradle.properties`・ `scripts/kn-build.sh`）や
  :core/:bind への変更は**不要だった**（要求変更・ 契約変更なし）
- P2 引き継ぎ: `DemoSelectors` 方式（固定 selector 文字列）は廃し `installTargetAction` に集約済み。
  shell 結線時は selector 名を呼び出し箇所に 1 回書く運用を守ること。`preferredImageVisibility` の件は P2/P3 で再評価
- Release link 済み（`:ui:build` 緑）。`./scripts/kn-bundle.sh Release` で Release バンドルも作れる

## 7. 実機待ち項目（ユーザー目視・ 1 分で終わる手順）

```
open Kmp/ui/build/bundle/KonpeUiDemo.app
# 1) メニューバーに「KD」（レンチアイコン併用）が出る → クリックでメニュー
#    （メニュー表示…/設定窓開閉…/履歴リスト開閉…/ダミー操作/表示モード…submenu/打鍵数…/終了）
# 2) 「設定窓を開閉…」→ タブ 2 枚。フォームが「一般」タブ枠内の 4 行ぞろえ
#    （件数+stepper / ショートカット+録音+既定に戻す / checkbox 全文 / 状態行）。
#    ⌥⌘S でも開閉。stepper/checkbox/録音ボタンが効く。起動時に青い全選択リングが出ない
# 3) 「履歴リストを開閉…」→ 5 行ダミー
# 4) 情報タブ「デモを終了」またはメニュー「終了」→ プロセスが消える
#    （菜单栏のアイコンが見えない場合: 本番 KonpeTools の KD と混同しないよう「KD」はデモ専用）
# 終了確認: pgrep -f MacOS/KonpeUiDemo → 何も出ないこと
```

## 8. 実機反馈ラウンド 2（2026-12-26 対処）

### 8.1 症状 → 原因 → 修正

**(1) 設定窓のレイアウト崩れ**（tab 見出しだけ上部に浮き、フォームが窓下部に散らばる・
「ログイン時に起動 (ダ…」が truncation・件数フィールドの青リングが伸びる）

- **根本原因は「グリッド列」と「タブ内配置」の両方**（推定ではなく構造確定）:
  1. **タブ内配置**: NSGridView を `addSubview` 後に frame 寸法を一度も与えていなかった。
     0 寸法の grid の子 view は配置座標の周りに置かれ、**AppKit は子 view を既定でクリップしない**
     ため tab view の枠から外れて窓下部へ零れた（症状の正体）
  2. **グリッド列**: 行の列数が 4,3,1,1 と不揃い。NSGridView の列幅は列内最長セルに
     引きずられ、col0（ラベル列 160px）に置かれた checkbox / 状態ラベルが truncation した
  3. 付随: 件数フィールドに intrinsic width が無く幅制約もなし（フォーカスリングが
     伸びて見えた）、initialFirstResponder 未設定で起動時にフィールド全選択の青リング
- **修正**（`DemoSettingsWindow.build()` 再建・手本 Sources/SettingsWindow.swift の
  タブ+NSGridView 構成を踏襲）:
  - 全行を**きっちり 4 列**に統一（空セルは NSView ス페이サ）
  - checkbox 行・状態行は `mergeCellsInHorizontalRange:verticalRange:` で全列マージ
    （→ truncation 解消・文言は短縮せず全文維持）
  - grid は **Auto Layout（leading/top アンカー）で tab 内左上に固定**。NSGridView は
    intrinsic size を持つので frame 直書き不要。tabView 自体も窓 contentView に対し
    四周アンカー一致（リサイズ追従）
  - 件数フィールドに `widthAnchor = 56` / `w.initialFirstResponder = 録音ボタン`
  - 情報タブのラベル・終了ボタンも同じく Auto Layout 化

**(2) ショートカット表示「で発U」（正: ⌥⌘U）**

- **調査**: 全ソースを grep したが表示経路にバイト変換（cstr / toKString /
  createWithCString / dataUsingEncoding 等）は**存在せず**（cstr はログ出力のみ）。
  ソースバイトも正常（`⌥⌘U` = `e2 8c a5 e2 8c 98 55` を hexdump 確認）
- **新規検査 `strcheck`**（`--selftest` に追加）で現行ビルドのパイプラインを全層実測:
  ```
  strcheck 定数埋め込み literal=[2325 2318 55] escaped=[2325 2318 55] 期待[2325 2318 55] = true
  strcheck 実定数 recordedShortcut=[2325 2318 55]=true symbols=[2303 2325 21e7 2318]=true
  strcheck NSString length=3 kotlinUtf8=[e2 8c a5 e2 8c 98 55] 期待[e2 8c a5 e2 8c 98 55] = true
  strcheck 部品往復 label=2325 2318 55=true button=2325 2318 55=true menuItem=2325 2318 55=true recorder=2325 2318 55=true
  ```
  → **ソースリテラル→定数埋め込み→NSString→NSTextField/NSButton/NSMenuItem/録音ボタン
  の全往復が不変**（Kotlin String→NSString は Unicode 保持、という見解どおり）
- **原因箇所の断定**: スクショ時点のバイナリは未 commit・再ビルドで上書き済みで
  鑑識不能。ただし上記 strcheck と、ラウンド 1 のログに `⌥⌘M` が正常出力されていた事実から、
  **現行ソースが同じ壊れを再生産する経路は実在しない**。最有力はラウンド 1 時点の
  ビルド成果物の汚染。確定的対策として **表示シンボル全量を `\u` エスケープ定数化**した
  （`SYMBOL_CONTROL/OPTION/SHIFT/COMMAND`・`DEFAULT_SHORTCUT_DISPLAY`・矢印/⌫/↩/⇥ 表。
  ソース→コンパイラ間の符号化チェーンから表示文字列を完全に切り離した）。
  加えて `strcheck` が恒久検査として、将来同じ壊れが出たら層別で即検出する。

### 8.2 検証結果（すべて実測・2026-12-26）

- `:ui:build` 緑（Debug/Release link）/ `--selftest` **PASS**（strcheck 含む・exit 0）
- `kn-bundle.sh Debug adhoc` → codesign 検証 OK → `open --args --gui-selftest`:
  ```
  gui-selftest layout: form 317x108 at(33,159) tabContent 434x290 at(13,-7) formInsideTab=true
                         録音ボタン='⌥⌘U' cps=[2325 2318 55] 表示不変=true
  ```
  フォーム（grid 317x108）が tab view コンテンツ領域内に収まり、録音ボタンの表示が
  codepoint レベルで ⌥⌘U 不変。sentinel → `terminate:` → 消滅まで確認

### 8.3 ラウンド 2 追加陷阱（§5 の続き・kb 行き推奨）

16. `NSGridView.mergeCellsInRow:fromColumnIndex:toColumnIndex:` は**この SDK に存在しない**
    （巷の Swift 記事頻出）。実 API は `mergeCellsInHorizontalRange:verticalRange:`
    （NSGridView.h 実測）。K/N では `cValue<NSRange> { location=…; length=… }` で渡す
17. K/N の platform klib（2.4.21）で **`NSString.dataUsingEncoding` は NSString レシーバに
    付いていない**（`length` は使える）。NSString 側のバイト検証は部品プロパティの
    読み戻しで担保するのが現実解
18. `NSTextField.labelWithString` 等は **パッケージスコープの拡張**として出るため、
    個別 import だと未解決。`import platform.AppKit.*` が安全
19. **AppKit は子 view をクリップしない** — 0 寸法 view に addSubview すると内容は
    枠外へ零れる（「tab からフォームが脱出」の見え方の正体）。NSGridView/NSStackView など
    intrinsic size を持つ部品は Auto Layout で載せる（frame 直書き禁止）
20. `CValue<CGRect>` の成分読み出しは `useContents`（**kotlinx.cinterop.useContents の
    import が必要**。無いと誤解解エラーの山になる）

### 8.4 ユーザー再確認手順（1 分）

```
open /Users/konpeto/github/konpetools/Kmp/ui/build/bundle/KonpeUiDemo.app
```
1. **設定窓**（メニュー「設定窓を開閉…」または ⌥⌘S）: 「一般」タブの枠内に
   フォームが収まること — 1 行目「履歴の件数上限: [50] ±」/ 2 行目「ショートカット:
   [⌥⌘U] [既定に戻す]」/ 3 行目チェックボックス全文「ログイン時に起動（ダミー・
   ファイルは書きません）」が省略なく表示 / 4 行目は状態行。青い全選択リングが出ないこと
2. **ショートカット表示**: 録音ボタンが「**⌥⌘U**」（「で発U」でないこと）。
   「既定に戻す」→ 状態行に「ショートカットを既定（⌥⌘U）に戻しました」。
   録音ボタン → ⌥⌘U を実際に押す → 「⌥⌘U」がそのまま表示されること
3. 「情報」タブ: 説明文と「デモを終了」ボタンがタブ枠内に収まる → 終了で消滅
   （`pgrep -f MacOS/KonpeUiDemo` が空）

## 9. 実機反馈ラウンド 3（2026-12-26・tab 見出しのタイトルバー切り出し）

**症状**: フォーム・checkbox・初期フォーカスは改善確認済み。tab 見出し（一般/情報）だけ
タイトルバーに半分切れる（tabView が窓の天辺へはみ出し）。

**原因（1 行）**: ラウンド 2 の tabView 四周アンカーの**符号取り違え**で
`top = content.top - 10`（= コンテンツ領域**上端より 10px 上**＝タイトルバーへ食い込み）・
`bottom = content.bottom + 10`（下 10px 下）となり、tabView 高 320 > コンテンツ 300
（証拠: ラウンド 2 ログの `tabContent … at(13,-7)` の **y=-7** が天辺はみ出しの実数値）。
分類は「**座標系取り違え**」（frame 式・原点左下の発想で Auto Layout 定数に負の inset を書いた）。

**深层（修正後も上 6px 残った理由・陷阱 21）**: 定数を +12/-12 に直しても実測は上 6px/下 2px。
制約ダンプで 4 本とも active・break ログ無しで解がズレることを確認 →
**`NSTabView` は `isFlipped=true`**（content=false。内部は tab strip `minY==-2`・
item view `minY==27` の flipped 構造）で、非 flipped 親に対する top/bottom 定数が
内部の NSAutoresizingMaskLayoutConstraint と合成されて意図と違う解になる。
手本 `Sources/SettingsWindow.swift` が tab を **flipped コンテナ**に入れていた理由もこれ。
→ **frame + springs & struts に回帰**（窓は non-resizable なので完全決定）:
`tabView.frame = (10, 12, 440, 276)`、窓 contentRect 300 = 276 + 12 + 12（上 12px 確定値）。

**tabClip 検査**（`selfTestReport()` 追加・判定 = `tabView.frame.maxY ≤ contentView.bounds.height`
かつ上余白 ≥ 8px）。`--gui-selftest` 実測:
```
gui-selftest layout: form 317x108 at(40,131) tabContent 420x230 at(20,25) formInsideTab=true
  tabClip=false tab上余白=12px tabViewFrame y=12 h=276 contentH=300 録音ボタン='⌥⌘U' cps=[2325 2318 55] 表示不変=true
```
検証連鎖: `:ui:build` 緑 → `--selftest` PASS(exit 0) → `kn-bundle.sh Debug adhoc` codesign OK →
`open --args --gui-selftest` で上記ログ → sentinel 終了 OK。
（ショートカット表示は strcheck 2325/2318/55 正常確定済みのため今ラウンド未変更）

**ユーザー再確認（1 行）**: `open Kmp/ui/build/bundle/KonpeUiDemo.app` → 設定窓を開いて
**「タブ見出し（一般/情報）がタイトルバーに切れず完全に visible」**なら OK。

## 10. P2 ラウンド 1（2026-12-26・components 抽出 + shell/uimods 結線）

### 10-1. `app.konpeto.konpetools.ui.components` public API 一覧

| ファイル | 公開シンボル | 役割 |
|---|---|---|
| `TargetAction.kt` | `installTargetAction(target, selectorName, handler): SelRef` / `typealias SelRef` / `TERMINATE_SEL` | K/N で AppKit target-action に Kotlin クロージャを結線する唯一の口（`class_addMethod` + trampoline・§5-1/§5-3 の教訓の実装体。demo から昇格） |
| `KeySymbols.kt` | `object KeySymbols`（`CONTROL/OPTION/SHIFT/COMMAND`・`modifierSymbols`・`acceptModifierMask`・`displayString`・`keySymbol`） | キー記号 ⇔ NSEvent ビットの単一データ源。`\u` エスケープ構築（§8 mojibake 対策） |
| `KeyRecorder.kt` | `class KeyRecorder(button, onChange, onCancel)`・`display`・`start/stop/isRecording` | 局所監視ショートカット録音（`LocalKeyRecorder` の一般化。出力 modifiers は **NSEvent 生値**＝換算は結線側） |
| `SettingsFormWindow.kt` | `class SettingsFormWindow(target, windowTitle, aboutText, quitButtonTitle, countRange, autostartTitle)`・`SettingsFormTarget` protocol | 設定窓部品（tab/grid レイアウトの約束は §8/§9 のまま・崩すな）。保存先は protocol 注入 |
| `HistoryPanel.kt` | `class HistoryPanel(source, windowTitle, titleSuffix, emptyText)`・`HistoryRowSource` protocol | 履歴窓部品。**ダミー 5 行 → protocol 注入データソース化**。0 件で「履歴はまだありません」ラベル表示・`refresh()` で再評価 |
| `MenuKit.kt` | `MenuEntry/MenuDivider/MenuGroup/MenuLiveEntry`（`MenuNode` sealed）・`MenuController`・`StatusItemHost` | メニュー宣言→NSMenu 組立→selector 結線まで肩代わり（Swift 版 Utility の「出稿」思想）。ライブ行は `menuNeedsUpdate` で再評価 |

`ui/demo` は薄い消費者（`DemoSettingsTarget`/`DummyHistorySource` 注入）に移行。demo 独自ファイルは `DemoMain/DemoDelegate/DemoLog/DemoSettings/DemoTargets/SelfTest` の 6 本のみに縮小。

### 10-2. 移行で動いた検査 / 新出の陷阱

- 動いた（= components 経由でも壊れずに緑）: `--selftest` 全項目（strcheck・trampoline performSelector 往復・protocol selector 露出・**データソース 5 行 + 空 0 行**）・`--gui-selftest` layout（`formInsideTab=true tabClip=false tab上余白=12px 録音ボタン='⌥⌘U' 表示不変=true`、§9 と同値を再現）
- 新出陷阱 ①: **ファイル先頭に `@file:OptIn(ExperimentalForeignApi::class)` を忘れたファイルを 1 つ移すと、移した先の行番号で大量 opt-in エラー**になる（demo では効いていた file 単位 opt-in は移譲しない）
- 新出陷阱 ②: `NSTextField(labelWithString = …)`（コンストラクタ風）は無く **`NSTextField.labelWithString(…)`（パッケージスコープ拡張）** のみ。KDoc の Swift 名を鵜呑みにすると別関数候補に解決されて分かりにくいエラーになる
- 新出陷阱 ③: `NSEventModifierFlag*` 定数はこの klib で既に **ULong**。demo 時代からの `.toULong()` は冗長警告（今回全除去）
- 新出陷阱 ④: `NSMenu.forEach` は無く **`item.menu?.itemArray?.forEach`**（Kotlin イテラブル拡張は `NSArray` に直接は効かない）

### 10-3. `shell/uimods`（SettingsModule・新規领域）

- `PreferencesStore.kt`: `PreferencesKeyValueStore`（**suiteName = 本番 bundle ID** → Swift 版 standard UserDefaults と同一 plist。設定引き継ぎが効く）+ `MemoryKeyValueStore`（検証用）。
  - **陷阱**: `NSNumber.numberWithLongLong/numberWithDouble/numberWithBool` はこの platform klib で**参照解決できない**（klib メタデータに名はあるが compile 不可）。→ **Kotlin 数値/Boolean を `setObject` の `id` 引数に直接渡して自動ブリッジ**（NSNumber/__NSCFBoolean）する方針に変更。読取は `objectForKey as? NSNumber` + `longLongValue()`（こちらは可）
- `SettingsModule.kt`: `AppSettings` ⇔ `SettingsFormTarget` 結線。件数上限は core の 1..2000 clamp・ショートカットは **NSEvent→Carbon 換算して生値保存**（⌥⌘=0x900・B の `RegisterEventHotKey` が読む形）・ログイン時起動は AppSettings にキーが無いので **意図フラグを `loginLaunchEnabled` でKeyValueStore に保存のみ**（実体=LaunchAgent は B。core 冻结のためキー定数は uimods に集約）
- `settingsModuleSelfTest()`（facade public・main 未結線）: メモリストアで **11 項目全 PASS(exit 0)** — 件数 123 往復・clamp 0→1/5000→2000・Carbon 0x900・keyCode 9・表示 ⌥⌘V・reset で消滅+既定フォールバック・autostart OFF→ON→OFF 往復

### 10-4. 司会への Main.kt 結線依頼（1 行級）

```kotlin
// 常駐本体（konpeShell）での生成例 — Preferences は本番 suite に直行
val prefs = PreferencesKeyValueStore()                       // suiteName=app.konpeto.konpetools
val module = SettingsModule(AppSettings(prefs), prefs)       // :ui 依存は既に通っている
val settingsWindow = SettingsFormWindow(target = module, aboutText = <版数・ID>)
val historyPanel = HistoryPanel(source = <B/A の実データ HistoryRowSource>,
                                titleSuffix = module.historyTitleSuffix())
// B 側ホットキー結線: module.settings.shortcutKeyCode/shortcutModifiers（Carbon 生値・null=既定 ⌥⌘V keyCode 9）
// B 側 LaunchAgent 結線: module.autostartEnabled（true=登録意図。読み取り専用で OK）
// 検証だけ走らせるなら: println(settingsModuleSelfTest())   // true + "uimods-selftest: PASS"
```

### 10-5. 検証連鎖とブロッカー

`:ui:build` 緑 → demo `--selftest` PASS(exit 0) → `kn-bundle.sh Debug adhoc` codesign OK →
`open --args --gui-selftest` 緑（§9 と同値）→ sentinel 終了 OK（pgrep 消滅）。

**:shell は緑確認できていない（司会報告）** — `:core` が他エージェント作業中の
`core/.../HttpServerEngine.kt`・`PresentationHTTP.kt`（untracked WIP）で赤く、
`shell:compileKotlinMacosArm64` がタスク依存で実行できない。uimods 単体は
**既存 core/ui klib に対する隔離コンパイル成功 + 往復自己検証の実行 PASS** で担保済み。
core が緑になり次第 `:shell:build` の再実行だけ残作業。

## 11. 実機反馈ラウンド 4 / P2-R2（2026-12-26・履歴窓が半透明オーバーレイでない）

### 症状 → Swift との差分 → 修正

ユーザー反馈「常駐結線 ①〜④ OK。**履歴ウインドウが移行前の半透明のウインドウになっていない**」。
本番 `Sources/HistoryPanel.swift`（D-3 オーバーレイ）が `borderless + nonactivatingPanel` の
`NSPanel` + `NSVisualEffectView(.hudWindow)` ガラスなのに対し、K/N 部品は
**titled 通常窓 + 不透明背景 + level normal** のままだった。

`components/HistoryPanel.kt` を Swift と同じ構成に修正（生値 before→after 実測）:

| 項目 | 修正前（K/N 旧） | Swift 正 / 修正後（実測） |
|---|---|---|
| クラス | NSWindow | **NSPanel**（`OverlayPanel` サブクラス）`isNSPanel=true` |
| styleMask | 7（titled+closable+miniaturizable） | **128**（borderless+nonactivatingPanel）`titled=false nonactivating=true` |
| isOpaque / backgroundColor | true / windowBackgroundColor(alpha 1.0) | **false / clear**（`opaque=false bgAlpha=0.0`） |
| level | 0（normal） | **3 = NSFloatingWindowLevel**（`一致=true`） |
| contentView | 素の NSView | **NSVisualEffectView** `material=13(hudWindow 一致=true)` `blendingMode=behindWindow` `state=active` 角丸 14（レイヤー切り抜き） |
| 寸法 / rowHeight | 520x240 / 24 | **520x380 / 26**（Swift と同じ） |
| table/scroll 背景 | デフォルト | **clear / drawsBackground=false**（ガラスを透過） |
| 開閉 | makeKey+activate 有り | **center→makeKeyAndOrderFront（activate 無し）/ 閉じ orderOut**（Swift と同じ。非活性オーバーレイの意味を維持） |

他に `hidesOnDeactivate=false`・`collectionBehavior=canJoinAllSpaces|fullScreenAuxiliary`・
ヘッダ見出し行（左: タイトル+件数注記、右: 操作ヒント）を Swift 構成から移植。
空状態ラベル「履歴はまだありません」は中央配置のまま維持。

### canBecomeKey override の可否（タスク検証項目）

- **Kotlin override だけでは不可**。Swift `override var canBecomeKey` に対応する selector
  `canBecomeKey` は platform klib に**存在しない**（`fun canBecomeKey()` / `override val
  canBecomeKey` はどちらも "overrides nothing"。klib に生えているのは legacy 名
  `canBecomeKeyWindow` のみ）
- runtime を実測調査（method list ダンプ + class_respondsToSelector）:
  `class_respondsToSelector(NSPanel, "canBecomeKey") = false`。実クラス階層の *BecomeKey* 実体は
  **NSWindow の `canBecomeKeyWindow` / `swizzledCanBecomeKeyWindow` / `becomeKeyWindow`**
  （AppKit が実際に引くのは `canBecomeKeyWindow` と判明）
- **sel register 方式は必要 → Yes**。実装は二重がけ:
  1. Kotlin `override fun canBecomeKeyWindow(): Boolean = true`（klib 実在 → 正しい导出）
  2. `class_addMethod(実クラス, sel_registerName("canBecomeKey"), IMP(→YES), "B@:")`
     （P1 §5-1 と同じ runtime 口。`canBecomeKey` を名乗る要求にも将来応える）
  実クラス method list に両方が生えていることをダンプで確認済み
- **key 化の最終可否は開発シェルコンテキストでは測定不能**: gui-selftest では
  `isKey=false` だが、これは **keyWindow が通常窓（設定窓）でも null** —
  開発シェルからの `open` 起動はアプリ activate が OS に拒否される（`appActive=false`）
  ためオーバーレイ以前にどの窓も key を取れない。canBecomeKey 経路とは無関係。
  **実機（ユーザー起動・本番ホットキー経由）でのみ確定可能** → §「ユーザー再確認」

### デモ検査追加（`--gui-selftest`）

`HistoryPanel.selfTestReport()` を public 化し、`gui-selftest historyOverlay:` 行として生値記録:
```
isNSPanel=true styleMask=128 titled=false nonactivating=true opaque=false bgAlpha=0.0
level=3（floating=3 一致=true） glassInContentView=true material=13（hud=13 一致=true）
cornerRadius=14 isKey=false（開発シェルは activate 拒否のため実機でのみ true を期待）
```

### 副産物: K/N 陷阱 2 件 + 司会向け修正 1 行

- **陷阱: NSObject サブクラスに純 Kotlin interface を mix できない**（`Mixing Kotlin and
  Objective-C supertypes is not supported`）。司会 WIP の `ClipboardModule.kt:32`
  （`NSObject(), HistoryRowSource`）がこれで赤く、`:shell:build` が通らない（**私の変更とは
  無関係**、当該 1 行のみがエラー）。修正提案（components 側にアダプタ追加済み）:
  ```kotlin
  class ClipboardModule(...) : NSObject()            // HistoryRowSource を外す
  // ShellApplication 側の窓構築:
  source = HistoryRowSourceFn(rows = { store.items.size }, text = { store.items[it].text })
  ```
- 陷阱: `isOpaque`/`isFloatingPanel`/`isVisible` 等は getter `isX`+setter `setX:` 組でも
  **K/N はプロパティ合成しない**（`isOpaque()` 関数 + `setOpaque(..)`）。`blendingMode`/`state` の
  定数は enum メンバ形式 `NSVisualEffectBlendingMode.NSVisualEffectBlendingModeBehindWindow` で参照
- 追加 API: `HistoryPanel.showFront()`（開いたまま前面化・再ホットキー結線用）、
  `HistoryRowSourceFn`（クロージャ供給アダプタ）

### 検証連鎖（ラウンド 4）

`:ui:build` 緑 → `--selftest` PASS(exit 0・既存検査すべて維持) → `kn-bundle.sh Debug adhoc`
codesign OK → `open --args --gui-selftest` で `gui-selftest historyOverlay:` 全項目一致 →
sentinel 終了 OK。`:shell:build` は上記司会 WIP 1 行のみが障害（部品差し替え起因エラーはゼロ、
`:core` は緑復帰済み）。

**ユーザー再確認（1 行）**: konpeShell 常駐で **⌥⌘V**（デモなら菜单栏から履歴開閉）→
**画面中央に半透明 HUD ガラス（角丸・タイトルバー無し）の履歴オーバーレイ**が見えていれば OK。

## 12. P2 ラウンド 3（2026-12-26・選択→貼り出しの受け口 onSelect）

### 部品 API（`components/HistoryPanel` に追加・既存 API は不変）

```kotlin
/// 選択確定の受け口。Enter / ダブルクリックで確定すると選択行テキストを渡す。
/// 部品は onSelect を呼んだ**直後に orderOut で閉じる**（Swift choose: selectAndSend→close と同じ順序。
/// ⌘V 送出の小遅延（Swift +0.06s）と貼り出し/送出/保存は結線側の責務 — 部品は送出しない）
var onSelect: ((text: String) -> Unit)? = null

/// 選択行確定の共通経路（Enter monitor・doubleAction・検証 direct call が同一関数）。
/// 行範囲外（未選択 -1・件数超）は no-op で閉じない（Swift guard と同じ門番）。
fun choose(row: Long)
```

- **Enter**: 局所キー監視（`installEnterMonitor`）。**この panel が key のときだけ** kVK_Return(36) を
  飲んで `choose(selectedRow)`。それ以外のキー／他窓が key のときは素通し（↑↓ は table の
  native キーバインドへ）。監視は構築時 1 回張り・visible/key で毎回ガードなので張り替えない
  （Swift の open/close 張替と挙動等価・取り逃しバグなし）
- **ダブルクリック**: `tbl.doubleAction = installTargetAction("konpeHistoryDoubleClicked:")` →
  `choose(clickedRow)`（Swift `doubleClicked` と同じ）
- **フォーカス**: open/showFront 時に `makeFirstResponder(table)`（Swift は検索欄。部品は table。
  開いてすぐ ↑↓ が効く）
- **閉じ统一**: `closeIfKey` を performClose → **orderOut** に修正（borderless に閉じるボタン無し。
  Swift close() と同じ）。`HistoryRowSource` / `HistoryRowSourceFn` は**無変更**

### 結線例（司会向け・ShellApplication 1 行）

```kotlin
// 閉じる処理は部品内（onSelect 直後に orderOut）。shell 側は貼り出しだけ:
historyPanel.onSelect = { text -> clipboard.selectAndSend(text) } // ClipboardModule.selectAndSend 済み
```

Swift と同じ「閉じきってから ⌘V」になる: `selectAndSend` は書き込み＋⌘V スケジュール（小遅延）を
して即戻る → 部品が orderOut → 遅延切れた ⌘V は前面の別アプリに届く。

### 検査（`--gui-selftest`）と正直注記

```
gui-selftest historyChoose: 空選択no-op=true(呼び出し=1 表示維持)
  確定受領='ダミー履歴 2 — Kotlin/Native × AppKit interop' 閉じた=true => PASS
```
- 空選択 `choose(-1)` → onSelect 呼ばれず・閉じず（判定は検査時点の呼び出し回数で実施。ログの
  「呼び出し=1」は後続の choose(1) 後の値）
- 確定 `choose(1)` → onSelect が正しいテキストで 1 回呼ばれ、**直後に panel が閉じている**
- **正直注記**: ダブルクリック／実 Enter 打鍵は gui-selftest でシミュレーションできないため、
  検証は**同一内部関数 `choose(row)` の direct call**。打鍵→choose の配線（Enter monitor の key
  ガード・doubleAction selector）は構造同一＋selcheck/実機任せ
- headless `--selftest` 追加: 窓未構築の `choose(0)` は no-op（クラッシュせず・onSelect 非発火）

### 検証連鎖（ラウンド 3）

`:ui:build` 緑 → `--selftest` PASS(exit 0・新検査込み) → bundle codesign OK →
`gui-selftest historyChoose … PASS` → sentinel 終了 OK →
**:shell:build 緑**（司会が ClipboardModule を `HistoryRowSourceFn` 経由へ修正済み。
既存 API 非変更のまま onSelect が乗ったことの証明）。

**ユーザー実機確認（1 行）**: ⌥⌘V で履歴オーバーレイを開き、**行をダブルクリック / Enter**
→ パネルが閉じて**カーソル位置にそのテキストが貼られる**（権限無ければ貼付板に入る）こと。

## 13. P2 ラウンド 4（2026-12-26・検索欄 M16 の 1:1 移植＋透明度点検）

ユーザー実機反馈「ガラスUIの透明度とウインドウ幅が変わってる気がする」→ 司会確定の主因
（本番 Swift の `NSSearchField`（M16）が K/N 部品に無くヘッダ構成が寂しい）を移植で解消。

### 検索移植の実装状態（`components/HistoryPanel`・公開 API は `HistoryRowSource`/`HistoryRowSourceFn`/`onSelect` とも不変）

| Swift（本番正） | K/N 部品 | 状態 |
|---|---|---|
| ヘッダ直下 左右±16 フル幅 / placeholder「検索」/ font 13 | 同一（constraints 定数一致: search.top=header.bottom+8・scroll.top=search.bottom+6） | ✅ |
| open: `searchField.stringValue=""` → `applyFilter` → center → makeKeyAndOrderFront → `makeFirstResponder(searchField)` | `openPanel()` が同順（toggle/showFront 共用）。開いてすぐ打鍵=Spotlight 式 | ✅ |
| `controlTextDidChange` → applyFilter | **`NSSearchFieldDelegateProtocol` の protocol override で実装・コンパイル/导出確認**。実打鍵での発火は実機のみ検証可（K/N protocol 導出は P1 以来の実績経路）。✕ クリアは `action`（installTargetAction `konpeHistorySearchAction:`）で applyFilter | ✅（発火=実機確認待ち） |
| 絞り込み `localizedCaseInsensitiveContains` | klib に `NSLocalizedCaseInsensitiveSearch` 無く `rangeOfString:options:` も Kotlin 名で導出なし（selector は klib に存在するが呼べない・実測）→ Kotlin `contains(ignoreCase=true)` で近似。日本語＋ASCII では差なし（局所依存大小=トルコ語 i 等のみ別） | 近似（正直注記） |
| **表示・選択・貼り出しは表示配列基準** | `displayed: List<Int>`（表示行→元行番号写像）。numberOfRows/viewFor/choose/数字選択/Enter/doubleAction 全部表示配列経由。`choose(row)` の門番も絞り込み後件数 | ✅ |
| open 時 `allItems` スナップショット（開いている間の裏追加を映さない） | `allRows` スナップショット同意味。`refresh()` は**閉じているときのみ**再スナップショット（Swift 意味論。選択→store 追加→refresh が閉じる前に走っても一覧不変） | ✅ |
| ↑↓・^J^K（ctrl のみ）・数字1-9（クエリ空のみ）・Enter・Esc を**ローカル監視が先に握る**。握らなかった文字だけ検索欄へ | `installKeyMonitor` に 1:1 ポート（keyWindow 時のみ。数字は選択に使えなければ素通し） | ✅ |
| IME 変換中（hasMarkedText）は全キー素通し | `(searchField.currentEditor() as? NSTextInputClientProtocol)?.hasMarkedText()`（klib に protocol 実在・cast 可） | ✅ |
| 0 件「履歴はまだありません」/ 検索 0 件「該当なし」 | `applyFilter` で同じ出し分け（`noMatchText` 追加・既定「該当なし」） | ✅ |
| セル「N. 最初の行だけ」+ 全文 toolTip・`HistoryRowView`（centerY・左右 16pt） | `HistoryRowCell`（NSTableCellView サブクラス・reuse 付き）で同構造。ヒント文言も Swift と同一化 | ✅ |
| 選択行の文字色反転（backgroundStyle didSet→alternateSelectedControlTextColor） | **未移植**（K/N の ObjC property override 回避。選択ハイライト自体は NSTableView が描画するので差は文字色のみ） | 差（軽微・記載済み） |

**フォーカス実測の陷阱（新）**: `makeFirstResponder(searchField)` 後も `window.firstResponder` は
検索欄でなく **field editor（NSTextView）** に変わる（AppKit 制御系フォーカスの正常挙動）。
検査は `firstResponder == searchField or == currentEditor()` で判定 → 実測
`focusedOnSearch=true editor=true firstResponder=NSTextView`。

### 透明度点検結果（glass/label の alpha 系・Swift 全行対照）

`Sources/HistoryPanel.swift` の色/不透明度系は **全 7 行**（panel.backgroundColor=.clear /
hint・emptyLabel=.secondaryLabelColor / tableView・scrollView=.clear /
selection 時の label 色）— うち 6 行は K/N 側と**同一パラメータ済み**、残る 1 行は上の
「選択行文字色反転」のみ。**glass.layer.opacity・controlTint 等は Swift 側にも元々無し**
→ 「透明度」の数値差なし。体感差は検索欄不在によるヘッダ密度・セル左インセット（0→16pt 修正）
が主因と見てよい。

### selftest 追加分

headless（`--selftest`・窓なしでも applyFilter 経路が壊れない証明兼ねて）:
```
datacheck search filter '2'→1=true 'zzz'→0=true 'KOTLIN'→5=true クリア→5=true
```
GUI（`--gui-selftest`・`historySearch:`）:
```
focusedOnSearch=true editor=true firstResponder=NSTextView query='' displayed=5
検索欄フォーカス=true '2'で1件=true 'zzz'で0件=true 該当なしラベル=true
0件確定no-op=true クリアで5件=true 表示基準選択(3行目受領+閉じた)=true(受領='ダミー履歴 3 …') => PASS
```
- **表示配列基準の実証**: 「ダミー履歴 3」で 1 件にした状態の `choose(0)` が元行 3 行目の
  テキストを返して閉じる（表示行→元行マッピング通過证明）
- **正直注記**: 検索欄への実打鍵はシミュレーション不能のため、絞り込み検証は
  `controlTextDidChange` と同一経路（applyFilter）へ至る `setQuery` の direct call。
  protocol override 自体の実発火は実機打鍵でのみ確認可能

### 検証連鎖（ラウンド 4）

`:ui:build` 緑 → `--selftest` PASS(exit 0・検索検査含む) → bundle codesign OK →
`gui-selftest historyOverlay/historyChoose/historySearch すべて PASS` → sentinel 終了 OK。
**:shell:build は赤（bind 起因のみ）** — エラーは全て B の WIP
`bind/.../tilingdemo/TilingWriteDemo.kt`（untracked・Java 風コードの未解決参照）で、
`shell/`・`uimods/` のエラーはゼロ。shell 側の HistoryPanel 利用（named args の
source/windowTitle/titleSuffix + `toggle/isVisible/refresh/onSelect`）はすべて非変更 API で
互換維持（`noMatchText` は末尾前插入だが既定値付き named 呼び出しのため影響なし）。

**ユーザー実機確認（1 行）**: ⌥⌘V → ヘッダ直下に**検索欄（placeholder「検索」）**が出て、
開いた直そのまま打鍵で絞り込め（↑↓/Enter/数字はそのまま選択系が優先）、
行の左に「1. 2. …」の番号が付いていれば OK（幅・透明度の違和感が消えていることも）。

## 14. P2 ラウンド 5（2026-12-26・選択行の文字色反転 backgroundStyle）

§13 の残件「選択行の文字色反転（`HistoryRowView.backgroundStyle didSet`）」を 1:1 移植。
Swift 正は `didAddRowView`/`willDisplayCell` は**使っておらず**、`NSTableCellView`
サブクラスのプロパティ override のみ（再確認済み）。

### 実装（`components/HistoryPanel`・公開 API 不変）

- **Kotlin override は不可（実測）**: `override var backgroundStyle` →
  `'backgroundStyle' in 'NSTableCellView' is final and cannot be overridden`
  （klib が final 扱い。canBecomeKey と同系列的な「klib が塞ぐ」陷阱）
- → **ObjC runtime 口**（P1 §5-1 / P2 R2 の実績機構）で `setBackgroundStyle:` を
  `HistoryRowCell` の実クラスに class_addMethod（encoding `v@:q` =
  `void (id, SEL, NSInteger)`。**NSBackgroundStyle は klib で Long=NSInteger typealias**。
  ULong/Q ではない・実測）。IMP 内で Swift `didSet` と同じ分岐:
  `style == NSBackgroundStyleEmphasized → alternateSelectedControlTextColor : labelColor`
- **新陷阱（有用）**: `staticCFunction` の `self` 引数を **`Any?` 型にすると ObjC id →
  Kotlin 実体へ自動 bridging** される（actionTrampoline と同じ機構）。
  `self as? HistoryRowCell` で实例に直接届くため **per-cell レジストリ不要**。
  一方、C 関数 pointer の `.invoke` は `Any?` 引数形を解決できない（実測）ため
  **super 転送は意図的に省略**（NSTableCellView 側 setter は内部保存のみで可視挙動なし・
  getter を部品から読み戻す箇所なし。実機で異常が出れば objc_msgSendSuper 版を足す）
- `class_getInstanceMethod` は **super のメソッドを拾う**ので「未結線判定」に使えない
  （常に非 null → 初回から add をスキップしてしまう）。canBecomeKey と同じく
  class_addMethod 無条件実行（2 实例目以降は false を返すだけ・無害）

### 検査（`--gui-selftest`・構造検査＝Reachable まで・正直注記つき）

```
gui-selftest historyCellEmphasis: setBackgroundStyle:導出=true emphasized反転=true
  labelColor復帰=true => PASS
```
- **導出=true**: 実 ObjC クラス method list に `setBackgroundStyle:` が在る
  （AppKit の行描画時の実設定 selector がこの IMP に到達する構成の証明）
- **反転/復帰=true**: Kotlin からの `cell.backgroundStyle = …` の property set が
  **msgSend 経由で runtime 結線 IMP に到達**し、label.textColor が
  alternateSelectedControlTextColor へ反転 → labelColor へ復帰（ObjC `isEqual:` 判定）。
  = AppKit と同じ selector 経路が両方向に生きている実証
- **正直注記**: AppKit が emphasized を載せるのは「選択が active（key window あり）」の
  ときだけ。開発シェルは activate 拒否で key を取れないため、**実選択行の反転外観は
  実機目視でのみ確定**（既存 isKey 検査と同じ制約）

### 透明度点検で残っていた差分のクローズ

§13 の「未移植（軽微）」は本項目のみで、**これで Swift との差分表の ❌ はゼロ**。
（新規に洗い出した差分: Swift には `NSWindowDidResignKeyNotification` で
「パネル外クリックで閉じる」があるが K/N 部品は未実装 — **本ラウンドの指示範囲外のため
未実装のまま記録のみ**。結線側（shell）の Esc/再ホットキー閉じで実害は出ないが、
1:1 を望むなら次ラウンドの候補）

### 検証連鎖（ラウンド 5）

`:ui:build` 緑 → `--selftest` PASS(exit 0) → bundle codesign OK →
`gui-selftest`: overlay / choose / search（既存全検査維持）+ **historyCellEmphasis PASS**
→ sentinel 終了 OK。
**:shell:build は赤（bind 起因のみ・実測）** — エラーは全て `bind/facade/MiniJson.kt`・
`bind/facade/Update.kt` 等の B-WIP で、`shell/`・`uimods/` のエラーはゼロ。
ui の公開 API は本ラウンドも不変。

**ユーザー実機確認（1 行）**: ⌥⌘V で履歴を開いて **↑↓ で行を動かすと、選択行の文字が
白っぽく反転**（非選択行は標準色。ガラス背景で行が見分けやすい）こと。

## 15. P2 ラウンド 6（2026-12-26・resignKey で閉じる）

§14 で「指示範囲外のため記録のみ」とした残差分 — Swift の
`NSWindow.didResignKeyNotification` 観察（**パネル外クリックで自然に消える** UX・
Spotlight 系定石）を 1:1 移植。

### 実装（`components/HistoryPanel`・公開 API 不変）

- `build()` 末尾（Swift `buildPanel` と同じ位置）で
  `NSNotificationCenter.addObserverForName(NSWindowDidResignKeyNotification, panel,
  mainQueue) { panel.orderOut(null) }` を登録。閉じは既存の orderOut 経路のまま（赤ボタン無し）
- **観察者は `resignKeyObserver` フィールドで strong 保持**（K/N GC 教訓: block 版観察者は
  戻り値 token を Kotlin 側で持たないとラムダが GC されて黙って外れる）。登録は窓と同一生命
  — Swift も resignKey 観察者は取り外し持たず（取り外すのは key monitor 側のみ）
- **Swift 注意点の移植と対応**:
  - 「close() は冪等なので閉じ処理中の resignKey 再入でも安全」→ 本部品の閉じ=orderOut は
    そのもの冪等。選択/Esc の閉じ最中に本通知が再発火しても無害（同じ基準）
  - 「windowWillClose から close() を呼ばない（orderOut まで走ると閉じ処理の再入）」→
    本部品は windowWillClose を**配線しない**設計で対応（閉じ経路が orderOut のみのため、
    Swift が windowWillClose でやっていた「key monitor 確実除去」自体が不要 —
    当部品の key monitor は keyWindow ガードの常設型。再入源が存在しない。設計差として正直記録）
  - 「赤ボタン/他経路で観察者を確実に外す」→ borderless に赤ボタンは元々無く、
    観察者の除去は窓の生命と一体（窓は一生もの・取り外し不要）
- **K/N 陷阱（新）**: `addObserverForName(... object: ...)` の **`object:` 引数は Kotlin
  予約語と衝突**し named argument が構文エラー（`Variable expected`）。位置指定で渡す

### 検査（`--gui-selftest`・構造検査＝programmatic post・正直注記つき）

```
gui-selftest historyResignKey: 観察者登録=true before=true post後は表示=false
  発火→閉じた=true => PASS
```
- ハンドラ direct call より一段正直な**同一 NotificationCenter dispatch 経路**検証:
  `postNotificationName(NSWindowDidResignKeyNotification, panel)` を main スレッドから
  → 観察者登録・object 一致・main queue 同期実行（Foundation 仕様）を通って orderOut 実行
- **正直注記**: 実「他所クリック → OS 発火」は開発シェルでは作れない（パネルが key を
  取れないため OS 発火自体が起きない）→ 実機目視でのみ確定

### 検証連鎖（ラウンド 6）

`:ui:build` 緑 → `--selftest` PASS(exit 0) → bundle codesign OK →
`gui-selftest`: overlay / choose / search / cellEmphasis（既存全検査維持）+
**historyResignKey PASS** → sentinel 終了 OK。
**:shell:build は赤（bind/system 起因・実測）** — エラーファイルは `shell/system/
UpdateModule.kt` のみ（B 領分）。ui の消費者側（uimods / ClipboardModule / ShellApplication）
のエラーはゼロで、ui 公開 API 不変の担保とする。

**ユーザー実機確認（1 行）**: ⌥⌘V で履歴を開いた状態で**別のアプリやデスクトップを
クリック**（または別の窓を前面化）→ **履歴窓が自然に消える**こと
（Esc・再⌥⌘V・行選択で閉じるは従来どおり）。

## 16. P2 ラウンド 7（2026-12-26・メニュー側残件: submenu / 矢印 keyEquivalent / ライブ行 hidden）

### 追加 API（`MenuKit.kt`・後方互換: 既存引数・既存型すべて不変）

- `MenuSubmenu(title:, symbolName: = null, items:)` … サブメニューノード（Swift AppDelegate
  の「その他…」タイル submenu 相当の入れ子）。submenu 内のライブ行も同一コントローラの
  `menuNeedsUpdate` で再評価される（submenu にも delegate を張る）。R1 からの `MenuGroup` は
  デモの全使用箇所を `MenuSubmenu` へ移したので**未使用化したが削除していない**（public 互換）。
- `MenuEntry(..., symbolName: String? = null)` … SF Symbol を template 画像として載せる。
- `ArrowKeys.LEFT/UP/RIGHT/DOWN` … ファンクションキー文字定数（U+F702〜F705・`\u` エスケープ
  構築で mojibake チェーン非依存・§8 と同じ作法）。`keyEquivalent` に載せると AppKit が
  グリフ（←）＋mask（⌘）で「⌘←」と描画する。
- `MenuLiveEntry(id:, titleProvider: () -> String?)` … provider が **null/空文字でライブ行
  ごと hidden**（Swift BatteryModule の `visible=false` 相当）。rebuild 時と `menuNeedsUpdate`
  （メニュー開直前）に再評価。既存の呼び出し側（ShellApplication の battery 行・返り String）は
  そのまま互換。
- `MenuIconCapabilities.osHidesMenuImages / iconsVisible` … 下記 OS 27 問題の正直判定口。

### macOS 27「メニュー画像隠し」— K/N 2.4.21 では結線不能と実測確定（正直記録）

Swift 側の教訓（kb-menu-icons・2026-12-19 実機空白事件）どおり `preferredImageVisibility =
.visible`（setter `setPreferredImageVisibility:`・encoding `v@:q`・NSMenu.h 実測）を宣言しようと
し、**全経路が閉じていることを一本ずつ実測した**:

1. platform klib にプロパティ無し（klib の SDK が 27 より古い）→ `item.preferredImageVisibility=` はコンパイル不可
2. KVC 逃げ: **`setValue:forKey:` が klib に一切無い**（Foundation/darwin klib を IR 文字列で全検索。
   `NSKeyValueCoding` 系ゼロ・`valueForKey` は observers 系の名残のみ）
3. runtime trampoline 逃げ: `class_addMethod` で生やした IMP から実 setter を叩く形は、
   **C 関数 pointer を Kotlin から呼べない**ため IMP 内部で破綻
   （`staticCFunction` 結果の直接 call も `.invoke` も不可・プローブで全 candidate 不一致を確認。
   `objc_msgSend` は変引数マッピングが無く 1 個目の変引数位置が SEL 扱いなので NSInteger を載せられない。
   `class_getMethodImplementation` の返りも呼べない）
4. NSInvocation 逃げ（ObjC オブジェクトのみで成立する唯一の任意 selector 発火口）:
   `methodSignatureForSelector`（Any? で返る→キャスト可）・`invocationWithMethodSignature`・
   `target`/`selector`/`setArgument`/`invoke` までは導出あり。だが **NSInteger 引数を
   native memory に書けない**:
   - `LongVar`（kotlinx.cinterop に実在）は `.value` 代入が未導出形（`LongVarOf<Long>` に
     `value` 無し・`pointed.value` 代入・`place`・pinned `LongArray.addressOf().pointed.value=` すべて不可）
   - 唯一の直書き口 `kotlinx.cinterop.writeBits` は **intrinsic が codegen で
     `extractConstUnsignedInt` assertion**（全引数定数の最小プローブでも `link...Executable` が
     AssertionError で落ちる・K/N 2.4.21 実測。`readBits` も同経路のため不使用）
   - `memScoped` は block 必須形のみ・`arena{}` ヘルパ無し・`MemScope` に scoped free 口
     （`destroy`/`clear`）も無い（この stdlib の実測形）
5. `@ObjCAction` は Kotlin サブクラスにしか生やせず、実 OS の `NSMenuItem` プロパティには
   届かない（performance メモ: 過去ラウンドで確認ずみ）

→ **結論: この環境では 27 でメニューアイコンを描画する手段が無い**。`image`/`template` の
代入は残す（macOS 26 以前ではそのまま見える・klib が口を持った瞬間に効く前方互換コード）。
`MenuIconCapabilities.osHidesMenuImages`（`respondsToSelector("setPreferredImageVisibility:")` の
lazy 判定）で caller が「アイコンが見えない OS」を判定できる。**タイトル文字だけで成立する
UI を組むこと**（Swift 側のタイル図柄 `tileIcon` は元々 SF Symbol ではなく `tileDiagram` の
自作描画。メニュー表示の正はタイトル＋キー表記であり、本ラウンドの自己宣言はそこまで）。

### 検査（新: `menucheck` 3 項・headless `--selftest` と `--gui-selftest` で共用 `checkMenuR7`）

```
menucheck submenu title='タイルデモ…' items=3(期待3) 親アイコン=true = true
menucheck arrow keyEquivalent cps=[f702](期待 f702=U+F702 ←) len=1 mask⌘=true 子アイコン=true = true
menucheck liveRow 空→hidden=true 非空→表示=true = true
gui-selftest menuR7: => PASS
```

- submenu: `representedObject` で子を引きにいく構造検査（「その他…」相当の入れ子・items 数・
  親項目の `image` 代入確認）
- 矢印: **自己宣言できるのは「U+F702 が生値のまま NSMenuItem に渡っている＋mask=⌘」まで**。
  「⌘←」グリフ描画とアイコン実表示は AppKit の描画仕事 → 実機目視
- ライブ行: `demoBatteryVisible=false → menuNeedsUpdate → isHidden=true`、`true → 再評価で
  復活＋タイトル復元`（メニュー開直前と同一経路）

### 検証連鎖（ラウンド 7）

`:ui:build` 緑 → `--selftest` PASS(exit 0) → bundle → `gui-selftest`:
overlay / choose / search / cellEmphasis / historyResignKey（既存全検査維持）+ **menuR7 PASS**
→ sentinel 終了 OK。**`:shell:build 緑**（今ラウンドは B の UpdateModule WIP も通った。
ui 公開 API 後方互換 = ShellApplication 既存呼び出しそのまま可をビルドで担保）。

**ユーザー実機確認（1 行）**: メニューバーの KD アイコン →「タイルデモ…」に**矢印付きキー表記
（⌘←・⌘→）が表示される**ことと、「バッテリー 87%（デモ）」行の表示（アイコンは macOS 27 では
上記のとおり既定で隠れる — 隠れていればむしろ OS 挙動どおり）。

### §16 訂正（R8・2026-12-26・ArrowKeys コードポイント 1 ズレの実機反馈）

**症状（実機）**: メニュー「その他…」のキー表記が `左半分 ⌘←`（正しい）に対し
`右半分 ⌘F1`・`最大化 ⌘▶`・`右上 1/4 ^⌘F1` と化けていた。

**原因（正直記録）**: R7 の ArrowKeys を「F702〜F705 の連番」と**思い込みで並べた**。
Apple の正は私的領域の**先頭 4 つ**で、矢印は F700 番台の途中ではなく始まりに居る:

| 定数 | R7 の誤り | 正（NSEvent.h） | 誤時の実表示 |
|---|---|---|---|
| UP | U+F703 | **U+F700**（NSUpArrowFunctionKey） | →（右グリフ） |
| DOWN | U+F705 | **U+F701**（NSDownArrowFunctionKey） | F2 |
| LEFT | U+F702 | **U+F702**（NSLeftArrowFunctionKey） | （偶然正解） |
| RIGHT | U+F704 | **U+F703**（NSRightArrowFunctionKey） | F1 |

教訓: **LEFT が偶然合っていたため menucheck（LEFT のみ検証）を通過してしまった**。
「1 本正しければ連番の残りも正しい」は成立しない（F704/F705 は本当に F1/F2 キー）。
当リポジトリの `KeySymbols` 変換表（F700=↑/F701=↓/F702=←/F703=→）が既に正だった —
**既存の単一データ源を先に照合すべき**だった（自前定数を置く前に気付け、という話）。

**修正**: `ArrowKeys` を正のマッピングへ（**公開名 UP/DOWN/LEFT/RIGHT は不変**なので
ShellApplication 側は無変換で表示が ⌘→・⌘↑ に直る）。menucheck は「LEFT 1 本」から
**←=f702 / →=f703 / ↑=f700 の 3 方向 item 実値 + 定数 ↑** の照合に強化した
（デモ「最大化」に ↑⌘ を追加して item 実値検証の口にした）。

**訂正後の menucheck 出力（`--selftest` / `gui-selftest menuR7` 共通）**:

```
menucheck submenu title='タイルデモ…' items=3(期待3) 親アイコン=true = true
menucheck arrow keyEquivalent ←=[f702](期待 f702) →=[f703](期待 f703) ↑=[f700]
  定数↑=[f700](期待 f700) len=1 mask⌘=true 子アイコン=true = true
menucheck liveRow 空→hidden=true 非空→表示=true = true
```

検証連鎖（R8）: `:ui:build` 緑 → `--selftest` PASS(exit 0) → bundle →
`gui-selftest` 全検査維持 + menuR7 PASS → sentinel 終了 OK → `:shell:build` 緑
（ArrowKeys 名前参照のみで再結線不要の実証）。

**ユーザー実機確認（1 行）**: メニュー「その他…」で `右半分 ⌘→`・`右上 1/4 ⌃⌘→`・
（デモの）`最大化 ⌘↑` と**矢印グリフが揃って表示される**こと（F1/F2 表記が消えていれば OK）。

---

## 17. P2-V C ラウンド（2026-12-26・見た目一致: tileIcon 移植 / KVC visible / 設定窓 5 タブ / BatteryIcon / ライブ行 onClick）

対象: Swift 旧アプリとの見た目一致（`doc/plan-kmp-visual-parity.md` の V1〜V5）。
新規 `TileIcons.kt` / `BatteryIcon.kt` / `MenuImageVisibility.kt`、更新 `MenuKit.kt` /
`SettingsFormWindow.kt` / `KeyRecorder` 照合 / demo 3 点 / `shell/uimods/SettingsModule.kt`。
`:ui` に core 依存を追加（tileIcon が core `Tile.unit` を単一データ源にするため。
方向は ui → core の一方向・D-7 境界は不変）。

### 17-1. KVC visible 焼込み — **§16「結線不能」の訂正（本ラウンド最大の発見）**

§16 で「NSInvocation の NSInteger 引数を native memory に書けない」としたのは
**`kotlinx.cinterop.value`（Var の `.value` 演算子）の import 漏れが原因の誤診**だった。
import 込みなら `LongVar.value = 1L` → `inv.setArgument(arg.ptr, 2L)` → `invoke()` が
compile/link/発火まで通る。**`setPreferredImageVisibility:`(1) を K/N から直接発火でき、
KVC `valueForKey:` での読み戻しも 1 を返す**（selftest 実測）:

```
menuV kvc supported=true readBack=1(期待1・setter無しOSはn/a) item画像=true = true
```

- 読み戻しは `performSelector(valueForKey:)` の**object 返り**限定（void 返りを performSelector
  すると ARC が id と誤読して SIGSEGV — §5-3 の教訓のまま。書き込み側は NSInvocation 一択）
- `NSNumber` ファクトリ（numberWithInt 等）は本 klib で未導出。プリミティブ direct 形で
  足りるため不要。object スロットへの Kotlin 値 auto-boxing は保証を確認できないので、
  保険として作っていた KVC 書き込み経路（applyViaKvc）は**削除**した（危険経路を残さない）
- `MenuIconCapabilities` は判定口として維持（`supported=true` = 画像隠し OS）

### 17-2. TileIcons（Swift AppDelegate 246-353 の移植）

数値 1:1（22×15・枠 lw1.3 alpha0.8・field inset2.2・gap1.3・活性0.95/非活性0.28・
格子=半分2列/4隅2×2/最大化1×1/1・2/3系3列）。塗るセルは core `Tile.unit` から算出
（unit 表の二重管理なし）。

- **落とし穴**: `-initWithSize:flipped:drawingHandler:` は constructor 未導出
  （候補に出るのは `NSImage(size)` / `NSImage(cgImage,size)` 等のみ・司会ビルドでも赤確認）。
  **クラスファクトリ `NSImage.imageWithSize(size, flipped, drawingHandler)` が導出**されて
  いてこれが通る（selector `+imageWithSize:flipped:drawingHandler:` は klib 実測済）。
  lockFocus bitmap 版も compile は通る（フォールバックとして記録。Swift コメント
  「bitmap/drawingHandler とも実機表示確認済」に対応）
- drawingHandler 版は**生成時に描画しない**ので headless（`--selftest`）でも安全に生成できる
- 実ピクセルの見えは実機目視（自己宣言は構造まで）:

```
menuV tileIcon 22x15=22.0x15.0 template=true 格子(半分2/隅2x2/max1x1/2of3=3col)=true = true
```

### 17-3. BatteryIcon（BatteryCenter 349-417 の移植・純関数）

`BatteryIcon.icon(percent, isCharging)` — 34(+10)×20・+極/薄塗りバー(0.45)/枠(0.6 lw1.4)/
数字素描き（「100」のみ 10pt）まで数値 1:1。⚡ は `bolt.fill` を
`drawInRect(rect, fromRect, operation, fraction 0.85)` の**全形**で描画。

- 列挙子導出形の实测（`NS_OPTIONS` vs `NS_ENUM` で形が違う）:
  - `NS_OPTIONS` 系（compositing）= **`型名.定数名` コンパニオンメンバ形**
    （`NSCompositingOperation.NSCompositingOperationSourceOver`）。トップレベル名は未解決
  - `NS_ENUM` 系（`NSScrollerStyleLegacy`・`NSGridCellPlacementLeading`）= トップレベル定数。
    ただし `NSGridCellPlacement` に X/Y サフィックスは無い（行中央は `NSGridCellPlacementCenter`）
- `%` 数字描画: NSString の drawing は `platform.AppKit` の**トップレベル extension**
  （`sizeWithAttributes` / `drawAtPoint(_:withAttributes:)`）で compile 可
- 微差（正直記録）: `systemFont(ofSize:weight:.bold)` は未導出 → `boldSystemFontOfSize` 使用
- 装配（ステータスアイテム反映・percent 供給）は B/司会。`BatteryIcon` 自体は入力のみの純関数

```
menuV batteryIcon 充電=44.0x20.0(期待44x20) 非充電=34.0x20.0(期待34x20) template=true/true = true
```

### 17-4. 設定窓 5 タブ化（Swift SettingsWindow.swift の正に一致）

タブ順/文言/行構成/サイズを正に合わせた: 「クリップボード履歴 / タイルショートカット /
メニューバー表示 / プレゼンツール / ヘルプ」・窓 580×550・tabView 540×470・
**statusLabel はタブ共通の最下行**（window 直下 frame・Swift の stack 最下を frame 写し）。
タイル tab は 4 列表組み（アイコン+ラベル+録音+既定/解除・列幅 115/105/76）+
legacy スクロールバー常時 + ドラッグ復元チェック。履歴 tab の「既定に戻す」ボタンは
**正に無いので廃止**（`resetShortcut()` 口自体は互換維持）。
recorder は**窓レベル単一スロット**（Swift の static recording 相当。`beginRecording` が
旧録音を止めてから新録音）。録音失敗ロールバック（commit が false を返す契約）と
状態行文言も正の 1:1。`SettingsFormTarget` の追加口（タイル/バッテリー/プレゼン/ヘルプ）は
**既定実装付き**なので ShellApplication の `by settingsModule` 委譲は無変換で通る。

実測（`--gui-selftest`・前回までの検査すべて維持）:

```
gui-selftest: settingsVisible=true historyVisible=true （設定窓=タブ5・履歴窓=テーブル5行）
gui-selftest layout: ... formInsideTab=true tabClip=false tab上余白=16px
  tabViewFrame y=64 h=470 contentH=550 tabs=5 録音ボタン='⌥⌘U' cps=[2325 2318 55] 表示不変=true
```

K/N 制約（実測・正との差分として正直記録）:
- **`NSView.flipped` は final で override 不能**（Swift の `FlippedDocumentView` が作れない）
  → documentView は非 flipped の NSView + 開くたび `scrollTilingToTop()`（clipView の
  scrollToPoint + reflectScrolledClipView。`NSScrollView.contentView` は**関数**導出）
- `NSMenuItem.action` は val（K/N）→ action は生成時引数で渡す
- `installTargetAction` の lambda 内で `it` は `Any?`（stepper 等は明示 cast）
- apply ブロック内で `target` プロパティが結線口 `target` を遮蔽する（`this@` 明示が必要）

### 17-5. KeyRecorder 照合（変更なしで一致が確認できた項目）

`ShortcutRecorder.swift` と突き合わせ: プレースホルダ「ショートカットを記録」/ 録音中
「キーを押してください…（Esc で中止）」/ Esc=onCancel（onChange を通さない）/ 修飾単体・
⌥⌃⌘ なしは採らない / 表示は ⌃⌥⇧⌘ 順 + キー記号（F700 台→グリフ変換表済み）。
未結線の注記: Swift は録音中に `HotKeyCenter.suspendAll()` でグローバルホットキーを退避する —
本 K/N 結線では B の facade が無く**退避なし**（録音中に ⌘← 等を押すと発火側の挙動は
facade 結線まで実機依存・§17-7 の facade 待ちに含まれる）。

### 17-6. MenuLiveEntry.onClick（司会結線要件）+ 呼び出し形両対応

`MenuLiveEntry(id, titleProvider, onClick=null)` — onClick 付き行は trampoline action を持ち、
`menuNeedsUpdate` の再評価（title/hidden のみ更新）と**発火が両立**する。検査:

```
menuV liveClick action付与=true 発火→反転=true 再評価タイトル'許可済'=true 原状復帰=true = true
```

司会が ShellApplication（WIP）で `MenuEntry(title, id) { ... }` / `MenuLiveEntry(id) { title }` の
**末尾ラムダ形**で書いていた（Kotlin は末尾仮引数が関数型のときだけ書ける）。ShellApplication は
触れない方針のため、こちらに末尾形の受け口（`onClickTrailing` / `titleProviderTrailing`・
指定時優先）を追加して両形 compile とした（第 3 位置引数形=R1 契約もそのまま通る）。

### 17-7. 未達・負債（正直記録）

1. **タイル/履歴のグローバルホットキー再登録**は B の HotKeyCenter facade 未結線。
   録音→保存（AppSettings per-id ユーザー上書き）と行表示反映まで。実発火は B 側の再読取待ち
2. `settingsModuleSelfTest()` は拡張済み（タイル per-id 往復/解除/プレゼン/フラグ 13 検査）だが、
   **Main.kt（司会）に呼び出し口が無い**ため本ラウンドでは未実行（`:shell:build` 緑=型チェックまで）
3. ヘルプ行は「設定から言える行」の暫定版（司会 helpLinesProvider 差し替え前提）
4. タイルキー表のラベル/既定表示は SettingsModule 内蔵ミラー（実データ源は B の TilingModule）。
   **`tilingRowsOverride` 注入口**を用意して重複を局所化済み（司会が結線すれば解消）
5. autostart 失敗時の「チェック押し戻し+エラー文言」は facade が Unit のため未実装
6. 画像の実ピクセル（tileIcon/battery のメニュー表示・5 タブの目視外観）は**実機確認待ち**

### 17-8. 検証連鎖（本ラウンド実測）

`:ui:build` 緑（BUILD SUCCESSFUL 2m3s・`:shell:build` 同時緑）→ `--selftest` PASS(exit 0・
menuV 4 項 + 既存全検査) → `scripts/kn-bundle.sh Debug adhoc` → `--gui-selftest`
（overlay/choose/search/cellEmphasis/resignKey/menuR7 維持 + **menuV PASS**・tabs=5 実測）→
`touch /tmp/konpe-ui-demo-quit` → pgrep 消滅（終了クリーン）→ `:shell:build` 緑維持。

**ユーザー実機確認（4 行）**: ①メニューのタイル項目に間取りミニ図が出る（KVC visible 効果）
②バッテリー項目の数字入りアイコン（充電中 ⚡ 込み）③設定窓 5 タブのレイアウト（タイル tab
スクロール上詰め含む）④「贴付権限」相当のライブ行がクリックで動くこと。

---

## 18. 実機反馈ラウンド 2 F1（2026-12-26・設定窓のはみ出し + ポート桁区切り）

症状（ユーザー実機・プレゼンタブのスクリーンショット）:
1. base URL フィールドと「※ 保存は手動…」注記がタブ枠（窓枠）からはみ出す
2. ポート表示が `8,787`（桁区切り込み）。正 Swift は素の `8787`
3. 全 5 タブを正 `SettingsWindow.swift` と測り比べ、枠に収まらない要素を潰す

### 18-1. 桁区切りの発生源 — `NSTextField.integerValue` setter（実測で実証）

自己検証で同一フィールドに 2 経路を書いて読み戻した実測:

```
ポート表記 plain='8787' integerValue='8,787' 経路区切り=true 最終表示='8765' 表示区切り=false
```

- **`integerValue` setter 経由の表示に locale の桁区切りが入る**（本機・本 OS で `8,787`）
- `stringValue = n.toString()` 直書きは locale 非依存の素値（`8787`）
- 対策: 表示書き込みを全経路（refreshFromTarget / stepper 戻し / clamp 戻し）**stringValue
  直書き**へ統一。読み取り（parse）は `integerValue` getter のまま（入力 "8787" の解析には
  区切り問題なし）。件数欄（maxHistoryCount）も同経路（4 桁超は来ないが同じ作法に揃えた）
- 正直注記: 正 Swift もソース上は `integerValue` セッターを使うが、本 K/N 結線では同じ
  AppKit でも区切りが出た（出たものとして事実を記録）。**素値表示の保証は stringValue
  直書き側で持つ**設計にし、OS/formatter 挙動依存を残さない

### 18-2. はみ出しの真因 — NSGridView の列共有 + NSTabView の frame 管理（2 段構え）

**第 1 の原因（構造）**: プレゼン tab を NSGridView の混合行（ポート欄 70 と base 欄 430 が
同列）+ 注記の全列マージで組んでいた。正 `presentationContent()` は **vertical NSStackView
+ 行ごと独立の horizontal stack** で、行の幅が互いに独立。grid 変換では
- 注記ラベル（intrinsic ≈516px）がマージ cell 経由で**列幅 required に繰り込まれ**、
  外側から trailing 制約を張っても押さえ切れず grid 自体が膨らむ（実測 grid=554>546）
- base 欄の merged span（col1..3）が空 col3 を ≈325px へ風船化させる

→ **プレゼン tab を正と同型の NSStackView 構成へ再構築**（ポート行=[ラベル,欄70,stepper]・
base 行=[ラベル,欄430]・注記 2 本とチェックは stack 直の行。注記は正と同じく trailing に
押されて切り詰められる側へ回る）。履歴/メニューバー tab は注記が短く実測で収まるため grid
続投（trailing cap は追加済み）。タイル tab の doc 幅=clip 幅は元から正と同制約。

**第 2 の原因（枠基準そのもの）**: tab の入れ物 `tabContainer()` は NSTabViewItem.view で、
**NSTabView は item view を Auto Layout でなく frame で管理**する。layoutSubtreeIfNeeded 後も
生成時 frame（幅 540）が残り、その trailing に張った cap が 566 (=26+540) を指して
「枠内」を許していた。leading は正しく x=38 に付くので、**trailing 制約は tab.leading 基準の
固定マージン +508（=tabContent 520−右余白12）**に統一（窓は non-resizable なので 520 固定で
安全）。修正後 stack 幅はちょうど 496 に収まった（`stackxw=38+496 base右=534 ≤ tab右546`）。

ついでに窓直下 statusLabel の幅 548 → **540**（tabView と右端そろえ。旧値はタブ右縁を
8px 越え「窓枠に接近」印象の一因だった）。

### 18-3. NSStackView の K/N 導出形（probe 実測・§17 の追補）

- `NSStackView()` 無引数 ctor + `s.setSpacing(14.0)` / `s.setOrientation(...)`（**関数形**）
  + `addArrangedSubview(v)` / `insertArrangedSubview(view=…, atIndex=Long)`
- `NSStackView(views=…)` ctor・`s.orientation=` / `s.spacing=` プロパティ形は**未導出**
  （`s.alignment = NSLayoutAttribute…` だけプロパティ形が通る）
- `setContentHuggingPriority(Float, forOrientation=…)` は NSView レシーバーでは未導出
  （行幅は intrinsic 合計で確定するため引き伸ばしは起きず、設定なしで可）

### 18-4. fit 構造検査の追加と、検査自身の落とし穴 2 つ

`SettingsFormWindow.selfTestFitReport()`（`--gui-selftest fit` 行・PASS/FAIL 判定付き）:
- **罠 1**: NSTabView は非選択 tab の view をレイアウトしない（frame=0）。そのまま測ると
  履歴 tab 以外が 0≤tab右 で**空検査 PASS**になった（実測で発覚）。selectTabViewItemAtIndex
  で全 tab を巡って測り、元へ戻す方式に変更。0/マイナス値は不合格扱い（空検査防止）
- **罠 2**: 選択直後 1 pass の layout では NSTabView の item view リサイズ（540→520）が
  反映されず、古い枠で通ってしまう（18-2 第 2 の原因と同根）。**2 pass layout** で確定
- 判定: 全 tab の主コンテンツ右端 ≤ tabContent 右端（tile は clip 右端）+
  **最終表示ポート値に桁区切りが無いこと**（検査後の書き込みは refreshFromTarget で復元）

### 18-5. 測り比較表（正 vs K/N 修正前後・実測値）

tabContent の枠: 左 x=38（窓基準）〜 右 **546**、有効幅 **496**（左右 12 余白）。

| 要素 | 正 Swift | K/N 修正前（実測） | K/N 修正後（実測） |
|---|---|---|---|
| プレゼン行 container | stack trailing=container−12 | grid 幅 516・右端 **554（枠 546 を 8 超過）** | stack 幅 496・右端 **534** ✓ |
| base URL 欄（430 固定） | 枠内（右 ≤534） | grid 膨張に随伴して枠外 | 右端 **534** ✓ |
| 注記行「※ 保存は手動…」 | trailing に押され切詰め | intrinsic ≈516 が grid を押す | stack 496 内で切詰め ✓ |
| ポート表示 | 素値（例 8787） | `8,787`（integerValue 区切り） | 素値（`8787`/最終 `8765`）✓ |
| 履歴 件数欄+stepper 行 | 行 natural（余白あり） | **341**（実測では収まっていた。スクショ印象は statusLabel とプレゼン tab のせいか） | 341 ✓（trailing cap 追加） |
| statusLabel | tabView と同幅 540 | **548**（タブ右縁 +8px） | 540 ✓ |
| タイル表 documentView | width=clipView.width | 同一制約（検査の測り方が scroll ローカル座標で誤っただけ） | doc 右=clip 右 **529≤529** ✓ |
| メニューバー/ヘルプ | stack/340 固定 | 386 / 384（収まり） | 386 / 384 ✓（cap 追加） |

### 18-6. 検証連鎖（本ラウンド実測）

`:ui:build`/`:shell:build` 緑（BUILD SUCCESSFUL 2m1s）→ `--selftest` PASS(exit 0) →
bundle → `--gui-selftest` **全行 PASS**（layout/fit/overlay/choose/search/cellEmphasis/
resignKey/menuR7/menuV）・sentinel 終了 pgrep 0。

```
gui-selftest fit: tab右=546 収まり=true t0=341≤546:true t1=529≤529:true t2=386≤546:true
  t3=534≤546:true t4=384≤546:true (stackxw=38+496 base右=534)
  ポート表記 plain='8787' integerValue='8,787' 経路区切り=true 最終表示='8765' 表示区切り=false => PASS
```

**実機目視待ち**: ①プレゼンタブの base 欄・注記が枠に収まり注記末尾が「…」で切れるか
②ポート表示が素値（例 `8765`）③履歴 tab の余白印象が直ったか（statusLabel 540 化）。
構造検査は額縁計算までで、実ピクセルの宣言はしない（§17 と同じ作法）。

---

## 19. R3 差分表是正ラウンド C タスク（2026-12-27・D-3/D-9/D-10/D-11/D-12/D-14）

差分表 `doc/kb-swift-kotlin-divergence.md` の「理由なし」UI 領 6 項目（D-3 高・D-14 中格上げ、
残 4 は中・余力制）。**すべて是正**（送りなし）。MenuKit の menuNeedsUpdate/onMenuNeedsUpdate
（司会 F5 領）は未 touch。正の実測を各項目の先頭に置く。

### 19-1. D-3（高）録音中のホットキー退避結線 — facade 実在を確認し結線のみ実施

正 ShortcutRecorder の実測（B-4 行の根拠どおり）: `startRecording()` で
`Self.recording?.stopRecording()` → `Self.recording=self` → **`HotKeyCenter.shared.suspendAll()`**、
`stopRecording()` で **`Self.recording === self` のときだけ** `resumeAll()`。窓は
`windowShouldClose` で `ShortcutRecorder.cancelActiveRecording()`（退避取り残し防止）。
bind facade `BindHotKeys.suspendAll()/resumeAll()`（HotKeys.kt:172-195）は**実在**を確認
（旧 §17-5「B に facade が無い」は失効 → 本ラウンドで結線）。

- **依存方向**: ui は bind を import しない（D-7 境界）。ui 側に `interface HotKeyBackoff`
  （suspendAll/resumeAll）を置き、**KeyRecorder が正同様 start/stop の中で backoff を呼ぶ**。
  実装本体（BindHotKeys 直）は **SettingsModule（uimods・C 領）**が `HotKeyBackoff` を実装し、
  init で `KeyRecorder.backoff = this` に登録（構築 side effect・ShellApplication 無修正）。
  resumeAll の失敗 id は正 stopRecording も使わないので同様に捨てる（コメント化）
- **退避の対（決定論）**: `KeyRecorder` に正 `Self.isRecording` 相当の独立フラグ +
  companion の単一スロット（正 `Self.recording`）を導入。`start()`=旧保有者 stop→引き受け→
  suspend、`stop()`=**スロット実保有者のときだけ** resume。確定/Esc/差し替え/二重 stop/
  窓 closure（`cancelActiveRecording`）**どの経路も必ず stop を通り、対が崩れない**。
  確定/Esc は「stop（=resume 済み）→ onChange/onCancel」順で、コールバック内 exception でも
  resume 済み（正と同順）。selftest `r3 d3` が呼び出し列で実証:
  `calls=[S,R,S,R,S,R,S,R,S,R]`（通常対・二重 start 冪等・二重 stop 無走査・差し替え対・
  closure 対・Esc 対、suspend 数=resume 数）= true

### 19-2. D-11（中）録音採否の isWhitespace — 正と同条件

正 `guard let key = charsIgnoringModifiers?.first, !key.isWhitespace`。K/N は `' '` のみ除外で
Tab/改行等を採っていた → `keyChar.isWhitespace()`（Kotlin stdlib）へ。採らないが**イベントは
消費**（正 guard → `return nil` と同じ）。selftest `r3 d11`: Tab/CR/SP/修飾なし=不採（録音継続）・
⌘U=採る・onChange 呼出 1 回 = true。

### 19-3. D-12（中）KeySymbols に ⌦・␣ 追加（正一字一致・\u 作法）

正 ShortcutRecorder.keySymbol の 0xF728→**⌦(U+2326)**・0x20→**␣(U+2423)**（hexdump 実測で
コードポイント確認済み）を `\u2326`/`\u2423` エスケープで追加（ソース符号化非依存の作法遵守）。
selftest `r3 d12`: keySymbol 往復 codepoint + `⌘⌦` の NSString 2unit + Kotlin UTF-8
`e2 8c a6 e2 90 a3` = 期待一致。␣ は録音経路では D-11 の空白不採で通常到達しないが、
正の表が持つ以上ミラーする（解析・他経路用・コメント明記）。

### 19-4. D-9（中）設定窓 toggle→show 意味論

正 SettingsWindow は `show()` のみ（開き済みなら前面化のみ・**閉じない**）。K/N はメニュー結線が
`toggle()` で再選択で閉じていた。→ `SettingsFormWindow.show()` を正 1:1 で追加（開き済みは
center+前面化のみ）。**開閉トグルを期待する既存結線（グローバル ⌥⌘S・デモ）は toggle のまま**。
**司会結線例**（ShellApplication「設定…」メニュー・C 領外なので報告）:
```kotlin
// ShellApplication.kt「設定…」MenuEntry の onClick を toggle → show に
MenuEntry("設定…", "settings", { settingsWindow.show() }, keyEquivalent = ",", symbolName = "gearshape")
// ※ グローバル ⌥⌘S のような「開閉」ホットキーは toggle 維持（正に開閉口はないが既存 UX 維持）
```
gui-selftest `r3 D-9`: 開窓時に show×2 で isVisible 不変（閉じない）→ toggle で閉じる → show で
再オープン = PASS（show≠toggle の差分を決定的に実証）。

### 19-5. D-10（中）件数入力中の即時反映

正 SettingsWindow `controlTextDidChange`（**件数のみ**・下限未満は無視・**欄を書き換えない**・
settings へ当てるだけ。確定時の正規化は `countFieldChanged`）。K/N は delegate 未設定で
Enter/FO のみ。→ 件数欄に `delegate = this`、`controlTextDidChange` 実装（正 1:1）。
上限超過値が一瞬 settings に乗っても core `AppSettings.maxHistoryCount` setter が clamp する
（正 AppSettings も clamp・同構成）。検査 `selfTestCountLive()` は `internal applyCountLive` を
直接叩き「33→反映・欄本文 33 のまま・0→無視・保持」を確認。gui-selftest `r3 D-10`:
`before=50 '33'→applied=true after=33 欄不変=true '0'→無視=true 保持=true pass=true` = PASS。
※ `controlTextDidChange(obj)` は**非 Optional**、`obj.object` は Kotlin 予約語→`` obj.`object` ``。

### 19-6. D-14（中格上げ）履歴窓ヘッダ「貼付履歴（上限 200）」→ 正「履歴」

正 HistoryPanel.swift:144 は **`NSTextField(labelWithString: "履歴")`**（件数注記なし）。
K/N は `windowTitle + titleSuffix` 連結で「貼付履歴」「（上限 200）」。
- **C 領で是正済**: `SettingsModule.historyTitleSuffix()` を **`""`**（件数注記を廃止。§11 の
  「件数注記付きは Swift 移植」根拠が正と矛盾していた＝H-6 の格上げ理由）。デモ窓は
  `windowTitle="履歴"`, suffix="" で**正と一字一致**（gui-selftest で描画確認）
- **司会結線例**（ShellApplication の HistoryPanel 構築・C 領外）:
```kotlin
// ShellApplication.kt:158-162 の HistoryPanel(windowTitle=...) を「貼付履歴」→「履歴」に
historyWindow = HistoryPanel(source, windowTitle = "履歴", ...)   // suffix は ""（historyTitleSuffix()）
```
（suffix は "" を返すので windowTitle のみ表示＝正と一字一致になる）

### 19-7. 差分表の更新範囲

本文表（②）の担当行 **B-4 / H-1 / H-2 / H-3 / H-4 / H-6** の末尾セルにのみ
「是正済 2026-12-27・C」を追記。**まとめ表③（D-3/9/10/11/12/14 の推奨列）は司会領**なので
未変更（各 6 件「次回寄せる」のまま＝司会が「是正済」へ更新）。

### 19-8. 検証連鎖（本ラウンド実測）

`:ui:build` 緑 → headless `--selftest` PASS（新規 `r3 d3/d11/d12` 全 true + 既存 menuV/fit 維持）
→ bundle → `--gui-selftest` 全行 PASS（新規 `r3 D-9/D-10` PASS・FAIL 0・既存 overlay/choose/
search/cellEmphasis/resignKey/menuR7/menuV/fit 維持）→ `:shell:build` 緑。

```
r3 d3 退避の対 通常対=true 二重start冪等=true 二重stop無走査=true 差し替え対=true closure対=true
  Esc対=true calls=[S, R, S, R, S, R, S, R, S, R] = true
r3 d11 空白不採 Tab=true CR=true SP=true 修飾なし=true 採る=true onChange=1(期待1) = true
r3 d12 keySymbol ⌦=2326 ␣=2423 utf8=[e2 8c a6 e2 90 a3](期待 e2 8c a6 e2 90 a3) = true
gui-selftest r3: D-9 show前面化不閉窗=true/true toggle閉じる=true show再開=true => PASS /
  D-10 countLive before=50 '33'→applied=true after=33 欄不変=true '0'→無視=true 保持=true pass=true => PASS
```

**注記（正直）**: 検証中、`:shell:build` が一時的に B 領域 `UpdateModule.kt`（D-4 バックグラウンド
化 WIP・smart-cast エラー）で赤かった。C 領域外なので触らず、B の修正後に再走して緑を確認した。

**実機目視待ち**: ①録音中に ⌘← 等を押してもホットキーが発火せず録音できる（D-3 退避）
②履歴窓ヘッダが司会結線後に「履歴」へ（D-14）③メニュー「設定…」再選択で窓が閉じず前面化（
D-9・司会結線後）④件数入力中の即时反映の体感（D-10）⑤⌦/␣ の実グリフ描画（D-12）。
