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
# 2) 「設定窓を開閉…」→ タブ 2 枚 + フォームの窓。⌥⌘S でも開閉。stepper/checkbox/録音ボタンが効く
# 3) 「履歴リストを開閉…」→ 5 行ダミー
# 4) 情報タブ「デモを終了」またはメニュー「終了」→ プロセスが消える
#    （菜单栏のアイコンが見えない場合: 本番 KonpeTools の KD と混同しないよう「KD」はデモ専用）
# 終了確認: pgrep -f MacOS/KonpeUiDemo → 何も出ないこと
```
