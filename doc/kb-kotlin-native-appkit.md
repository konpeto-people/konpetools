# kb-kotlin-native-appkit: Kotlin/Native × AppKit interop の落とし穴

出典タスク: M22（plan-kotlin-native-migration P1-C・2026-12-25）。実測は `Kmp/ui/P1-REPORT.md`。
Kmp で AppKit（ステータスメニュー・窓・TableView 等）を書くときに最初に読む。**shell 結線（P2）の前提知識**。

## 1. target-action は `class_addMethod` + trampoline が唯一の口（最重要）

- **K/N 2.4 では `class X : NSObject()` の Kotlin カスタムメソッドが ObjC runtime に露出しない**。
  `respondsToSelector("demoMenuAction:") == false`。`class_copyMethodList` に出るのは
  init / override した protocol メソッド / K/N の shim（`KUD_toKotlin:` 等）のみ。
  `@ObjCName` は framework エクスポート用で効かない。旧サンプルの
  `action = sel_registerName("onClicked:")` は 2.x ではそのまま刺さらない
- 解は `Kmp/ui/.../ObjCTargetAction.kt` の `installTargetAction`:
  `class_addMethod`（**platform.objc**・platform.darwin ではない）で selector を実クラスに生やし、
  静的 `staticCFunction` trampoline 1 個 → ハンドラ表 → Kotlin クロージャ
- IMP の型エンコーディングは **`@@:@`（id を返す・nil 返却）**。`v@:@`（void 扱い）だと
  `performSelector:withObject:` 側が返り値を id として ARC 操作して **SIGSEGV**
- `staticCFunction` の lambda が `return null` 一本だと返り値推論が `Nothing?` になり
  **バックエンド ICE**。`staticCFunction<Any?, COpaquePointer?, Any?, Any?> { ... }` と型を明示
- ObjC クラス/メソッドの登録は**実行時動的**（Mach-O の `__objc_*` セクションに載らない）→
  `strings`/`otool -oV` での静的調査は無意味。`respondsToSelector` 等の自己検証コードで確認する

## 2. API マッピングの癖（実測）

- `SEL` は型として import できない（正体は `CPointer<out CPointed>?`）。`sel_registerName` の
  返り値はそのまま `action` に渡せる
- **`NSMenuItem.action` は読み取り専用（val）→ 構築時引数でしか入れられない**。
  `NSControl.action`（NSTextField/NSStepper）は var。API が不揃い
- NSObject サブクラスの **companion にフィールドを持てない**（`Fields are not supported...`）→ topLevel const へ
- ObjC enum 定数が型スコープに出るものがある（`NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory`）。
  トップレベルに出るものと混在
- `isXxx` プロパティは関数として出る（`w.isVisible()`・`setReleasedWhenClosed(false)`）
- protocol override の引数 null 許容は SDK アノテーション準拠
  （`applicationDidFinishLaunching(notification: NSNotification)` は**非 null**で書く）
- `NSString*` は Kotlin `String` として出る
- platform klib（2.4.21 同梱）に**新しい SDK の API が無い**例: `NSMenuItem.preferredImageVisibility` 不在。
  → kb-menu-icons の「macOS 27 SDK ビルドでメニュー画像既定全隠し」問題には**現時点では当たらない見込み**
  （実機目視で確認のこと）。SDK ポリシーが当たったら cinterop で API を生やす（:bind 領分）
- この構成では `kotlin.io.File`・`kotlin.concurrent.thread` が使えない場面あり →
  ファイルは `NSFileManager`/posix stdio、スレッドは `NSOperationQueue`（メイン反映は
  `NSOperationQueue.mainQueue.addOperationWithBlock`）
- `kotlinx.cinterop` API は file レベル `@OptIn(ExperimentalForeignApi::class)` 必須
- platform klib は IR-less で `klib contents` 不可 → API 確認は**コンパイル・プローブ**（型エラー表示）が最速

## 3. NSApplication デモ/アプリの構造（P2 shell の雛形）

- `main()` で `NSApplication.sharedApplication` を保持、`setActivationPolicy(Accessory)`、
  delegate は **strong 保持**（NSApp.delegate は assign・解放注意）、`NSApp.run()`
- 状態メニュー更新は `menuNeedsUpdate`（ライブ更新）、項目の識別は `representedObject`
- 終了は `NSApplication.terminate:` 1 経路（`applicationWillTerminate` で後始末）。
  K/N kexe は Ctrl+C 以外でも terminate 経路で終わる
- 局所イベント監視（`NSEvent.addLocalMonitorForEvents`）は権限不要。kb-hotkey-recorder の
  順序教訓（後足し monitor が先に受ける・nil で吞む）は K/N でも同じ
- 検証の型: `--selftest`（ヘッドレス: respondsToSelector 全数 + trampoline 往復）と
  `--gui-selftest`（`open` 起動で窓が実際に表示されるか）の 2 段構えが効いた

## 4. バンドル化・署名（scripts/kn-bundle.sh）

- kexe → .app（`Contents/MacOS/` に executable・Info.plist は `Resources/Info.plist` 踏襲・LSUIElement）
- ad-hoc: `codesign --force --sign - --options runtime`（開発シェル可・ローカル検証専用）。
  正式: `KN_SIGN_IDENTITY="Apple Development"` + `--timestamp`。**GUI セッションのみ可**
  （開発シェルでは `security find-identity` が空 = login 鍵束制約・kb-signing-tcc と同一）
- **デモ/検証バンドルの bundle ID は `app.konpeto.konpetools.ui.demo` 等、本番
  `app.konpeto.konpetools` を絶対に流用しない**（TCC 権限の保持は ID+署名 ID 紐付け）
- zip→`ditto -x -k` 解凍→`codesign --verify --strict`→`open` の Gatekeeper 相当運用は
  ad-hoc で通る（実測）。依存は `/usr/lib`・`/System/Library/Frameworks` のみ（同梱 dylib ゼロ）
- 開発シェルからの `osascript`（System Events）と `screencapture` は TCC で弾かれる
  （-1712 / could not create image）。菜单栏の目視・スクショ提出はユーザー実機手順に回す

## 5. レイアウト・ラウンド 2 実機反馈で確定したこと（2026-12-26）

- **`addSubview` した NSGridView に frame（または制約）をやらないと 0 寸法**で、子 view が枠外へ零れる
  （AppKit は子 view を既定でクリップしない）。Auto Layout で親（tabViewItem.view）にアンカーすること
- **NSGridView は全行の列数を揃える**（空セル=スペーサ）。行ごとに列数が違うと列幅が最長セルに
 引きずられ truncation の山になる。全幅行（チェックボックス・状態行）は
  `mergeCellsInHorizontalRange:verticalRange:` で結合する
- 窓の開くと同時にフィールド全選択の青リングが出ることがある → `initialFirstResponder` を明示設定
- 表示シンボル（⌥=U+2325・⌘=U+2318 等）はソースに直接置かず **`\uXXXX` エスケープ定数**に集約し、
  `--selftest` に「リテラル→定数→NSString→部品（NSTextField/NSButton/NSMenuItem）往復で不変」の
  strcheck を常設する（mojibake の再発検査。「⌥⌘」が「で発」に見えるのは MacRoman→SJIS 変換の指紋）

## 6. ObjC ブリッジラッパの同一性 — `===` は使えない（2026-12-26 実機陷阱 F5）

- **症状**: メニューの「開く直前組み替え」フックを `menuNeedsUpdate` の
  `menu === this.menu` ガードで main メニュー限定した途端、フックが**一度も発火しなく
  なった**（プレゼンツール起動中に submenu が「停止」へ切り替わらない）。
- **原因**: NSMenu のような **external class（ObjC 側が本体のクラス）は Kotlin/Native の
  オブジェクト同一性が保証されない**。同じ ObjC インスタンスでも bridge を渡るたびに
  **新しい Kotlin ラッパ**になり、`===` は false。AppKit が delegate に渡す `menu` は
  いつも新ラッパなので、`===` ガードは常に不発になる。Kotlin 側で生成した参照を
  そのまま自己呼び出しするテスト（`probe.menuNeedsUpdate(probe.menu)`）は**通ってしまう**
  ため、この種のバグは機構テストだけでは見えない — 必ず「Getter で読み戻した新ラッパ」
  で検証する（shell gui-selftest `submenuNoRebuild` がその決定的検査）
- **対策**: 同一インスタンス判定は `==`（K/N は external class の `equals` を ObjC の
  `isEqual:` に写像。NSObject 既定はポインタ一致なので `==` ＝望みの同一性判定）。
  `hashCode` も `hash` に写像される
- **一般則**: 「ObjC オブジェクトの同一性比較を K/N で書かないといけない場面」は
  全て `==`。`===` が意味を持つのは **Kotlin 側で定義したクラス**（KotlinObjCClass）の
  インスタンスだけ（こちらは関連付けで同一性が保たれる）
