# kb-kotlin-native: Kotlin/Native（Kmp/）再構築のビルド土台の知見

出典タスク: M22（plan-kotlin-native-migration P0・2026-12-25）。
Kmp/ 足場で実測して確定した制約・はまり所。**Kmp/ のビルドで詰まったら最初にここを見る**。

## 1. ツールチェーン構成（本機の実測で確定）

| 項目 | 値 | 根拠 |
|---|---|---|
| Kotlin | **2.4.21** | `~/.konan/kotlin-native-prebuilt-macos-aarch64-2.4.21` が既存（再 DL 不要）。Konpainter / Konpetomoide と同一版本 |
| Gradle | wrapper **9.8.2**（bin） | Konpainter と同一・`~/.gradle/wrapper/dists` にキャッシュ済み |
| JDK | Homebrew openjdk 27（既定の java_home）で Gradle/KGP とも動作 | Konpainter 運用と同一。`org.gradle.java.installations.auto-download=false`（未検証配布元の自動取得経路を作らない規約） |
| configuration-cache | 2.4.21 + Gradle 9.8.2 で KMP/K/N タスクと共存可（実測） | `Kmp/gradle.properties` で有効 |

- Kmp/ のビルド口は `scripts/kn-build.sh`（開発シェルで可）。**成果物パスは
  `Kmp/<mod>/build/bin/macosArm64/<binary名>DebugExecutable/<binary名>.kexe`** —
  1 ターゲットに executable が複数ある場合の既定レイアウト（`debug/` というディレクトリではない）
- テスト実行口: `./gradlew :core:macosArm64Test`（ホストで直接走る）。結果 XML は
  `Kmp/core/build/test-results/macosArm64Test/`

## 2. エントリポイント指定（P0 で踏んだ最大陷阱）

- **K/N 2.4 で `-Xbinary=entryPoint` は廃止**。効かせると
  `w: Unknown binary option 'entryPoint'` → `e: Could not find '/main' function`（`/main` は
  「ルートパッケージの main」を探しに行った結果。パッケージ付き main は自動発見されない）
- 正しい口は **`Executable.entryPoint`（文字列プロパティ）**:

  ```kotlin
  binaries {
      executable("konpeCoreDemo") {
          entryPoint = "app.konpeto.konpetools.core.demo.main"  // パッケージ付き関数名
      }
  }
  ```

- `NativeBinary.linkTask` は **deprecated-for-removal（ビルドスクリプトのコンパイルが error で止まる）**。
  使うなら `linkTaskProvider`。ただし `KotlinNativeLink.entryPoint` は読み取り専用
  （`binary.entryPoint` から導出されるだけ）なので、entry point は上のプロパティでしか入れない
- コンパイラ CLI には `-entry (-e) <qualified name>` が残っている（`kotlinc-native -help` で確認）

## 3. Swift → Kotlin 契約スタブの構文陷阱

- **Swift の引数ラベルは Kotlin に写せない**: `func isVersion(_ candidate:, newerThan current:)` を
  素直に `newerThan current: String` と写すとコンパイルエラー。Kotlin は引数名 1 つ
- `public private(set)` → `var ... private set`。`nonmutating set` → `set(value) { ... }`
- 二重 optional（`PresentationShareKind??`）は Kotlin に無い → `kindSpecified: Boolean` フラグで
  「明示 null」を表現する契約にした（`PresentationSharePatch`）
- `kotlin.time.Clock`（epoch ミリ秒）は 2.4.21 で opt-in なしで使用可（`nowEpochMillis()`）
- common stdlib に**無いもの**（移植時に自前実装が必要・**A 実装済み**: `Kmp/core` を参照）:
  `String.format`（`%.1f` 等）、`codePointCount`（JS と同じコードポイント数）、ISO8601 日時変換、
  JSON パーサ、base64（url）、Swift 風 float 文字列化（`1e+300` 形）。
  `Regex` は common にあり native で使える

## 4. P1-A（core 移植）で出た知見（2026-12-25）

- **テスト本数は実測 124**（`swift test --package-path Core` = `Executed 124 tests`）。
  plan 記載の 123 は試算数字で、`AppSettingsTests.swift` に 2 クラス（`AppSettingsTests` と
  `HistoryStoreMaxCountTests`）が入っていた。kotlin.test 移管もクラス 1:1 で **124 本**が合否ライン
- **platform 穴の線引き（司会承認済み）**: core の `macosArm64Main` に **internal expect/actual で
  「OS プリミティブの穴」だけ持込可**（HOME 参照・posix ファイル IO・`arc4random_buf` CSPRNG。
  条件: commonMain は `platform.*` import ゼロ・public 契約無変更）。
  `PasteboardBridge` / `KeyValueStore` のような**機能抽象は shell 側注入のまま**（D-7 境界の基準線）
- **契約読み替え（司会判断）**: `PresentationJSON.intValue` は `Int?` → **`Long?`**。
  Swift の `Int` は 64bit で、Kotlin `Int`（32bit）だと `since` 検査や状態復旧の挙動がずれるため。
  境界定数 `9.2e18` は encode/intValue 共有のまま
- **K/N raw string（`"""`）は先頭改行を含む**（Swift の multiline リテラルは含まない）→
  pretty-printed golden が 1 バイトズレる。`removePrefix("\n")` で吸収（逆移植時も同じ罠）
- **ISO8601 自前実装（Hinnant civil_from_days）は 1〜2 月の「年 +1」調整が定番陷阱**
  （1 年ズレで round-trip テストに弾かれた）
- stdlib 差分の定番（移植時に毎回効く）: Kotlin `%` は負オペランドで負を返す（巡回索引は二重 `%`）、
  Swift `split(separator:)` は空要素を省く（Kotlin は `filter{it.isNotEmpty()}` 要）、
  `max/min` の Comparable 総称 generic が無い（clamp 自前）、`trim()` 既定は NBSP/全角を落とすので
  CharacterSet 相当は字母集合を明示
- `String(9.0e18)` 系: Double→Long 変換は 64bit 幅のまま `toLong()` で一致（`9_000_000_000_000_000_000L`）

## 5. 依存方向の境界（Kmp での D-7 模倣）

- `:core` の **commonMain は `platform.*` を import しない**（pure Kotlin）。機能抽象の穴は protocol 注入で塞ぐ:
  `KeyValueStore`（macOS 実装 = CFPreferences 直叩きは shell/bind 側で提供する・P2）
  / `PasteboardBridge` / `SecureRandomSource`（CSPRNG。`PresentationRandom.source` に注入）
- **司会承認済みの特例**（§4 参照）: core の `macosArm64Main` に internal expect/actual で
  「OS プリミティブの穴」（HOME 参照・posix ファイル IO・`arc4random_buf`）だけ持込可。
  機能抽象の shell 注入まで持ち込む線引きではない（境界を動かすときは司会承認・contract と同じ gate）

## 6. ビルド競合（3 体並列）

- Gradle daemon / `~/.gradle` キャッシュ / `~/.konan` klib cache はプロセス間ロックで待つだけだが、
  link 待ちが伸びる。**並列エージェントは `--no-daemon` + 自分の `:<mod>:` タスクのみ**（plan の鉄則）
- git は司会がコミットする（エージェントは `git add`/`commit` しない — index.lock 競合と混在コミット防止）

## 7. cinterop / platform interop の陷阱（P1-B・2026-12-25）

出典: `Kmp/bind/P1-REPORT.md`（実測ログ・demo スクリプト全文あり）。P2 のシステム機能移植はここを前提に読む。

- **同梱 platform を先に疑え**: K/N 2.4.21 同梱 klib に `platform.ApplicationServices`（AX 一式）・
  `platform.IOKit`（IOPS 一式）・`platform.CoreGraphics` などが**既に生成済み**。
  P1-B の 4 デモで自作 .def が必要だったのは **Carbon のみ**。存在確認は
  `strings ~/.konan/kotlin-native-prebuilt-*/klib/platform/macos_arm64/org.jetbrains.kotlin.native.platform.<X>/default/linkdata/*/*.knm | grep <symbol>`
- サブフレームワークヘッダ（`HIToolbox/...`）は cinterop に通らない。umbrella（`Carbon/Carbon.h`）起点で解決
- **CFRelease/CFRetain/CFGetTypeID は生成されない**（CFTypeRef の RC はランタイム自動）。
  **`CFDictionaryRef as? NSDictionary` の toll-free bridging cast は "cast can never succeed" で常に null**
  （ラウンド 2 訂正。バッテリー機で値読み全滅する潜伏バグになった）。CF 辞書読みは
  `CFDictionaryGetValue` + unchecked pointer cast で。`CFSTR` 系定数は Kotlin `String` に畳まれるので、
  CFStringRef 引数には `CFStringCreateWithCString` で明示変換
- **Carbon ホットキーは NSApplication を起こさないと発火しない**: `RegisterEventHotKey` は
  「登録チャネル」だけで成功するが、`kEventHotKeyPressed` の**投递には WindowServer への UI クライアント
  セッション接続**が要る。純 CFRunLoop 待機の CLI は「登録 status=0・配信ゼロ」になる（傍証: AX の
  frontmost が loginwindow になる）。解は `sharedApplication`+`.accessory`+delegate
  `applicationDidFinishLaunching:` で登録+`NSApp.run()`（本番 Swift と同一形状）。
  `terminate:` は `run()` に戻らないので終了ログは `dispatch_after` 側に置く
- macOS 27 のアクセシビリティ設定は**＋ボタン廃止**。`AXIsProcessTrustedWithOptions`
  （`kAXTrustedCheckOptionPrompt=true`・辞書は `CFDictionaryCreateMutable`+`kCFBooleanTrue`）で
  **アプリ側から要求を出すと一覧にエントリが出る**方式。要求は実行ターミナルの
  bundle ID+署名に紐付く（Terminal.app から実行すること）
- **bundling されていない kexe からの AX 要求は一覧に出ない**（実機反馈: kexe `--prompt` では
  何も出ず）。TCC は主体を .app（bundle ID+署名）として登録するため、`.app にバンドルして
  open 起動`して要求を出すこと（`Kmp/bind/scripts/bundle-axdemo.sh`。※要求の行き先ペインは
  27.3 では下記の「システムとアプリ保護のオーバーライド」側）
- **開発シェルでは `NSPasteboard.general` が空セッション**（`changeCount` 常に 0、
  `writeObjects` しても上がらない・`pbcopy` も別セッションに当たる。実測）。クリップボードの
  検証は **.app 化して `open` 起動**して行うこと（`scripts/kn-bundle-shell.sh` →
  `open KonpeShell.app --args --clip-selftest`。ログは tty でない stdout を
  `freopen` で `~/Library/Logs/KonpeShell/` へ差し替えて拾う）。TCC の
  「launchd System domain」の壁と同じ系譜。`open` 起動は stdout が
 取れないので**ログは必ずファイルへ**（~/Library/Logs/…）。`platform.posix` に `ACCESS_DEFAULT`
  は無い（mkdir mode は `0x1C0u` 直書き）
- **macOS 27.3 で AX 許可モデルが分割された（2026-11-16 アナウンス・確定情報）**。
  「アクセシビリティ」ペインは**スクリーンリーダー等の支援技術専用**になり、ウィンドウマネージャ等の
  一般 AX アプリは対象外 → **いくら要求を出してもアクセシビリティ一覧には出ない**（KonpeAxDemo が
  出なかったのはこれ。コードのバグではない）。一般 AX アプリは **「システムとアプリ保護の
  オーバーライド」（System & App Protection Override）** ペインが許可先で、`Add App` 追加可・
  ターゲットアプリ単位の scoped 許可（Ask First / At Any Time・初回 24h 一時許可あり）・
  広域許可は「Bypass System Protections」（パスワード認証）。**既存の許可は失効しない**
  （bundle ID+署名の grant が保持される → 本番 `app.konpeto.konpetools` の現許可は Upgrade でも生存、
  ただし**新規インストールや ID/署名変更では scoped フローを新規に通る必要がある** = P3 の重要事項）。
  `AXIsProcessTrustedWithOptions` に新オプション `kAXTrustedCheckOptionTargetBundleIdentifier`
  （ターゲット bundle ID 単位の信頼確認）。出典: Apple dev news oqng0zjk / Apple forums 860570 /
  recall.ai ブログ（2026-12-13）
- **K/N 産 .app からの AX「書き込み」が 27.3 実機で動作（2026-12-26・ユーザー確認）**。
  `KonpeShell.app`（demo ID・ad-hoc）がオーバーライド許可を得た状態で、⌘←→↑/4 隅タイル
  （`AXUIElementSetAttributeValue` の position/size）が実窓を動かし、履歴窓からの貼り出しで
  CGEvent ⌘V 自動送出も実動作。**読み取り + TCC 取得に続き書き込み側でも P3 前提が証明**
  （自己照射 SIGTRAP のため「他アプリの窓だけ操る」実運用設計はそのまま妥当）。
  ad-hoc 再ビルドは署名 ID が変わりうるので、**実機で許可した binaries は作り直さない**
  （作り直したら再許可になる。恒久解は本番署名への P3 差し替えまで）
- `staticCFunction` はコールバック引数の `const void*` が `CPointer<out CPointed>?`（通常関数の out 側は `CValuesRef<*>?`）。
  シグネチャ 1 個のズレは `C function signature element mismatch` で黙殺される。キャプチャ不可 → 状態は file-scope `AtomicInt`
- pass-by-value C 構造体は `cValue<T> {}`（`EventHotKeyID` 等）。alloc 実体をそのまま渡せない
- マクロ関数（`htons` 等）は生成されない。`kotlinx.cinterop` の `ptr/value/refTo/plus` は個別 import 必須
- kexe の stdout はリダイレクト時ブロックバッファ → サーバ系デモは `fflush(null)` 必須
- `NSWorkspace.runningApplications` は AppKit interop に無い（生成漏れ相当）→
  `NSRunningApplication.runningApplicationsWithBundleIdentifier` を使う
- resident size 計測口: `platform.osx.proc_pidinfo(PROC_PIDTASKINFO)` の `pti_resident_size`。
  `GC.collect()` は `@OptIn(NativeRuntimeApi::class)`。リーク検査は「GC 暖機 → ループ → GC → 計測」
- **未署名 kexe では TCC 権限（アクセシビリティ等）は取れない**（bundle ID+署名 ID 紐付け・kb-signing-tcc と同じ壁）。
  AX/ホットキー系の実機検証はターミナル経由許可か、P3 の .app バンドル（`kn-bundle.sh`）でやる
- BSD socket: macOS は切断先 send で SIGPIPE 死 → `SO_NOSIGPIPE` + `SO_RCVTIMEO` を各 fd に
- **CoreImage のカテゴリ由来メソッドは top-level extension として出る（P2-A R2・QR SVG 移植 2026-12-26）**:
  `CIFilter.filterWithName(...)` / `CIContext.createCGImage(...)` は `import platform.CoreImage.CIFilter`
  だけでは未解決。**`import platform.CoreImage.filterWithName` / `...createCGImage` を個別 import** して
  拡張関数として呼ぶ（klib の `dump-metadata-signatures` で `pkg/name|Receiver.objc:selector:` 形式なら
  top-level extension）。`filterWithName:keysAndValues:` 等は CIFilterGenerator/CIPlugIn.Companion の
  member extension にも現れるが、使う口は package レベルの方
- **KVC の `setValue:forKey:` は platform klib に生えない**（Foundation/darwin/objectiveC すべて実測ゼロ）。
  CIFilter への入力は `CIFilter.filterWithName(name, withInputParameters = mapOf<Any?, Any?>(...))` で
  一度に渡す（CIQRCodeGenerator なら `inputMessage`（NSData）/ `inputCorrectionLevel`）。
  map の型は `Map<Any?, *>` に合わせて `mapOf<Any?, Any?>` にしないと引数型不一致
- `NSData.create(bytes = pin.addressOf(0), length = n.convert<ULong>())` は `@OptIn(BetaInteropApi::class)` 必須。
  戻りは非 null なので elvis 不要。`CGBitmapContextCreate` の `void*` 引数（klib では `CValuesRef<*>?`）には
  `pin.addressOf(0)` を**そのまま**渡せる（`reinterpret()` は型パラメータ明示でないと推論失敗・不要）
- `CGRect` は `cValue<CGRect> { origin.x = 0.0; size.width = ... }` と**入れ子フィールドを直接代入**する
  （`origin = cValue { ... }` は val に代入しようとして失敗する。`CGRectMake` は C マクロで未生成）
- CIQRCodeGenerator の行列は `CIContext.context()` + `createCGImage(_:fromRect: extent)` +
  グレースケール `CGBitmapContextCreate`（bitmapInfo=0 = `CGImageAlphaInfo.none`）でピクセル化。
  extent はモジュール数+2（内蔵 quiet zone）で左下原点 — 剥がし方・y 反転は Swift `PresentationQR.swift` と同じ（kb-presentation §7）

## 8. AppKit interop について

AppKit（メニュー・窓・TableView・target-action）の陷阱は **`doc/kb-kotlin-native-appkit.md`** に分離
（最重要: K/N 2.4 では Kotlin カスタムメソッドが ObjC runtime に露出せず、target-action は
`class_addMethod`+trampoline が唯一の口。実装は `Kmp/ui/.../ObjCTargetAction.kt`）。

## 9. 起動子プロセス（fork/exec）と tailscale ガード（P2-A R3・2026-12-26）

実装: `core/api/PresentationProcess.kt`（判定の純粋部）+ `Process.macosArm64.kt`（実行の穴）。

- **自前 fork/exec を選んだ理由**: Swift 側が Foundation Process で「readDataToEndOfFile が返らない」
  ハングを実測済み。K/N では子を作ったら dup2→close→execv→(_exit(127)) だけを走らせる。
  **argv は fork 前に親の MemScope で確保**（`.cstr.ptr`。子は malloc を触らない）。env は
  fork がコピーした environ を execv がそのまま渡すので `FAKE_TAILSCALE_LOG` 等は自然に届く。
  読み取りは親が生存中から poll で並行ドレイン（pipe 満杯デッドロック余地を構造的に消した）
- `WIFEXITED/WEXITSTATUS` は sys/wait.h マクロで platform.posix klib に**生成されない** →
  status ビット直デコード（`(status and 0x7f)==0` → `status shr 8 and 0xff`、それ以外 128+signum）。
  Kotlin は `a and b == 0` が `a and (b==0)` と結合するので**括弧必須**（1 回やった）
- `accept4`/`SOCK_CLOEXEC` は生成済みだが `F_SETFD` の型が怪しいので **`ioctl(fd, FIOCLEX)`** を
  listen/accepted に後付け。これを忘れると fork/exec した子（tailscale/pmset/open）へ
  listen socket が継承され「終了したのにポートが塞がったまま」になる（check-start の
  ポート再投入検査が落ちる形）。`POLLIN`/`pollfd.events` は Short（toInt してから演算）
- 締切は `kotlin.time.TimeSource.Monotonic`（`Clock` は wall clock 用。`Clock.Monotonic` は無い）
- commonMain の internal は commonTest から import できる（friend module）。import 行の
  "Unresolved reference" は bulk 置換（perl）が import 行自体を壊していないか `cat -vet` で疑うこと
- **tailscale ガード（この機械は serve 本番稼働中・tailnet only 5 本）**:
  - 本物 tailscale の変更系（`serve/funnel set/unset/--reset/cert-pair`）は**読み取り含め実行禁止**。
    検証は check-start.ts と同じ「偽 tailscale を PATH に差し込む」スタブのみ。使い捨て dir +
    起動前に `PATH=... command -v tailscale` が sandbox 内へ解決することをアサート（解決先が
    /opt/homebrew/bin や /usr/local/bin なら即失敗）
  - **陷阱**: `which()` は PATH 空/最小のとき `/usr/local/bin` `/opt/homebrew/bin` を足す（Swift と同じ）。
    よって **`PATH=""` + `--funnel` は本番 tailscale を実行してしまう**。funnel 検証は常に
    「sandbox ディレクトリ 1 個だけの PATH」で行い、空 PATH・素のログイン PATH では起動しない
  - `funnel --reset`/`serve --reset` は「修復」に見えて破壊操作。壊したら自己修復せず司会へ（基準スナップショット照合）

## 10. stdout と検査台（check-start 向け替え・2026-12-26 実測）

- **pipe のとき C stdio が full buffering** で、プロセス終了まで stdout に 1 バイトも出ない。
  check-start.ts の banner/token 検査が「stdout 空」で全滅した（Swift の `print` は
  FileHandle 直書きでこの問題がない）。対策は入口で `setvbuf(stdout, null, _IOLBF, 0)` の
  行バッファ化（tty は元来行単位で挙動不変・ログ freopen 先も行単位で実用上問題なし）
- **`Bun.spawn` の `stdout: "pipe"` は POSIX パイプでなく socketpair**。`fstat` の
  st_mode が `S_IFSOCK`（`S_IFIFO` ではない）。「stdout がパイプなら freopen しない」判定を
  FIFO だけで見ると、検査台相手でもログへ freopen されcontinue 0 バイト続行となった。
  判定は `S_IFIFO | S_IFSOCK` の両方（`S_IFMT` マスクで自己実装。`S_ISFIFO`/`S_ISSOCK`
  マクロは klib に生成されない）
- 見分け方: 検査台が明示的に stdout を取っている（fifo/socket）= stdout を返す、
  `open`/launchd 起動（/dev/null = character device）や `> file` = 従来どおりログ freopen。
  `open --args --gui-selftest` でログに結果が積めることの回帰確認を忘れない

## 11. 自前実装の基盤強制裁定と SSE 能動検知（R3-A・2026-12-27 実測）

D-25/D-26/D-27 の裁定根拠（差分表 `kb-swift-kotlin-divergence.md` G-4/G-15/G-16 の * 外し）。

### commonMain に Foundation は無い（D-26 percent デコード・D-27 暦計算の自前化の真相）

- `PresentationHTTP.kt`（percent デコード）と `PresentationAPI.kt`（exportStamp の civil_from_days）は
  **commonMain** に居る。Foundation klib（`NSString.stringByRemovingPercentEncoding`、
  DateFormatter/NSTimeZone）は **macosArm64Main source set からしか見えない**（ビルド構成の実測）。
  Kotlin stdlib に percent デコードも暦算も無く、kotlinx-datetime 等は外部依存禁止（D-1）で入れない。
- よって「自前実装」は**移植時の寄せ不足ではなく基盤強制**。macosArm64Main へ移して Foundation を
  使えば消えるが、commonTest の byte 契約検証が死んで G-11 の 3 層分離（純ロジック/OS 穴/結線）が
  崩れる。**commonMain 据え置き**が正解（コード側コメント: PresentationHTTP.kt / PresentationAPI.kt）。
- 等価実装の注意: NSString の removingPercentEncoding は不正 % 列で nil を返す癖がある。自前版は
  同じく null を返し呼び出し側が生パスへフォールバック（正 `removingPercentEncoding ?? path` と一致）。
  暦計算は正が UTC 形式スタンプのおかげで TZ 依存が消え pure 整数演算で閉じる。

### NWConnection 状態購読は移植不能 — BSD 形能動検知で意図を移植（D-25）

- 正 S/PresentationServer.swift:469-475 は `nw_connection_set_state_changed_handler` で
  failed/cancelled/waiting を能動購読解除している。K/N 2.4.21 の `platform.Network` klib では
  この API と状態 enum（failed=4/cancelled=5/waiting=1）は **import を付ければ実参照できる**
  （無 import だと一律 unresolved・IOPM の `beginActivityWithOptions` と同じ見落としパターン）。
- **しかし本エンジンに届かない**: NWConnection は `nw_connection_create(endpoint, parameters)` でしか
  作れず、**既存 BSD fd を NWConnection へ attach する公開 API が klib 全体に 0 件**
  （nw_socket 系・with_fd/from_fd 系を linkdata 実査）。raw fd を握るエンジン（G-1 の BSD 設計）では
  正の 1:1 移植は NWListener/NWConnection 全面書き換えを意味し、G-1/G-2/G-8 の済裁定と衝突する。
- 意図移植の実装: `HttpServerEngine.sweepDeadSse()` — poll tick（100ms）ごとに非ブロッキング
  `recv(MSG_PEEK|MSG_DONTWAIT)` を全 SSE fd へ当て、0（FIN）/ECONNRESET/ENOTCONN を即除去。
  従来は次の書き込み失敗（heartbeat ≤20s±）まで死んだ購読者があった。決定的検査は
  `HttpServerEngineSocketTests`（FIN除去・RST除去・生接続不被弾の 3 本。SO_LINGER(on,0)+close が RST 発生装置）。
- 定数実測（macOS）: **MSG_PEEK=2・MSG_DONTWAIT=128（Linux の 64 を持ち込まない）**・
  EAGAIN=EWOULDBLOCK=35・ECONNRESET=54・ENOTCONN=57・EINTR=4。SO_LINGER/linger 構造体は klib 有。

### GCD 直列キュー新設の摩擦（D-28 の是正見積の前提実測）

- `dispatch_queue_create(label, attr)` は klib で `attr: NSObject?` 署名。serial の
  `DISPATCH_QUEUE_SERIAL` は CPointer なので `as? NSObject` の**「cast can never succeed」警告つき
  cast が必要**（実行時は `<OS_dispatch_queue_serial: …>` が返り動作する実測済み）。キューは
  NSObject として返るため寿命は K/N GC が管理して安全。警告ゼロ方針のプロジェクトでは
  採用時にこの 1 行の扱いを明示すること。
