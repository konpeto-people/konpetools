# P1-REPORT: エージェント B「binders」（M22・P1-B）

日付: 2026-12-25 / ブランチ: `refactor/kotlinMultiPlatform` / 所有: `Kmp/bind/` のみ。
plan 参照: `doc/plan-kotlin-native-migration.md` P1-B・「分担の鉄則」。

## 結果サマリ

| デモ | 状態 | 検証口 |
|---|---|---|
| ④ HTTP/1.1 エコー（BSD socket） | **green** | `bash Kmp/bind/scripts/demo-http.sh`（in-process self-check + 外部 curl 200） |
| ③ IOPS 電源情報 | **green** | `bash Kmp/bind/scripts/demo-ps.sh`（バッテリー無し経路 + 1000 回リーク検査 PASS） |
| ② AX focused window | **緑-実機待ち**（権限待ち） | `bash Kmp/bind/scripts/demo-ax.sh`（API 経路は通る。未署名 kexe は -25211 が正直に出るだけ） |
| ① Carbon ホットキー | **緑-実機待ち**（発火ログのみ） | `bash Kmp/bind/scripts/demo-hotkey.sh`（登録成功＋ハンドラ生存まで自動検証済み） |

リーク検査（②③）: **③ 1000 回で resident -144KB / ② 200 回x2 で -96KB**（増分なし＝リーク無し）。
自作 cinterop .def は **1 個だけ**で済んだ（②③④は K/N 同梱 platform で足りた。下記陷阱 §1）。

## 成果物一覧（すべて Kmp/bind/ 内）

- `build.gradle.kts` — cinterop `carbon` 追加 + 別名 executable 4 個追加（P0 スタブ konpeBindDemo は維持）
- `src/nativeInterop/cinterop/carbon.def` — 唯一の自作 .def（Carbon/Carbon.h・-framework Carbon）
- `src/macosArm64Main/kotlin/app/konpeto/konpetools/bind/hotkeydemo/HotKeyDemo.kt`（①）
- `src/macosArm64Main/kotlin/app/konpeto/konpetools/bind/axdemo/AxDemo.kt`（②）
- `src/macosArm64Main/kotlin/app/konpeto/konpetools/bind/psdemo/PsDemo.kt`（③）
- `src/macosArm64Main/kotlin/app/konpeto/konpetools/bind/httpdemo/HttpEchoDemo.kt`（④）
- `scripts/demo-{http,ps,ax,hotkey}.sh` — 検証スクリプト（ビルド→実行→検査→ログ）
- 実行ログ: `Kmp/bind/build/p1-logs/demo-*.log`（build 配下＝成果物扱い。下記に転記済み）

成果物 kexe: `Kmp/bind/build/bin/macosArm64/<binary>DebugExecutable/<binary>.kexe`
（`bindHotKeyDemo` / `bindAxDemo` / `bindPsDemo` / `bindHttpDemo`。ビルドは
`cd Kmp && ./gradlew :bind:link<Name>DebugExecutableMacosArm64 --no-daemon`）

## 各デモの自己検証コマンドと実測ログ

### ④ HTTP — green

`bash Kmp/bind/scripts/demo-http.sh`（デモは無引数で自己接続 self-check、`serve [port]` で外部 curl 対応）

```text
== 1) in-process self-check (kexe -> kexe) ==
bind-http-demo selfcheck: server got request line "GET /echo?q=1 HTTP/1.1"
bind-http-demo selfcheck: server sent response (135 bytes)
bind-http-demo selfcheck: client received 135bytes <<
HTTP/1.1 200 OK
Content-Type: text/plain
Content-Length: 51
Connection: close

konpe-bind-http ok
request: GET /echo?q=1 HTTP/1.1
>>
bind-http-demo selfcheck: status200=true echo=true connectionClose=true
bind-http-demo selfcheck PASS

== 2) serve mode + external curl (port 39873) ==
bind-http-demo serve LISTENING port=39873 pid=50580
bind-http-demo serve REQ#1 "GET /ping HTTP/1.1" -> 200 sent=131 bytes
bind-http-demo serve REQ#2 "GET /hello?from=curl HTTP/1.1" -> 200 sent=142 bytes
HTTP/1.1 200 OK
Content-Type: text/plain
Content-Length: 58
Connection: close

konpe-bind-http ok
request: GET /hello?from=curl HTTP/1.1
curl http_code=200
demo-http: GREEN
```

設計メモ: 単一スレッド決定的 self-check は「connect →（listen キューで完了）→ send →
accept → 応答 → 受信」の順。スレッド/コルーチン依存ゼロ。`SO_NOSIGPIPE`（macOS は切断先
send で SIGPIPE 死する）と `SO_RCVTIMEO` を各 fd に。

### ③ IOPS — green（バッテリー無し経路が正）

`bash Kmp/bind/scripts/demo-ps.sh`

```text
== IOPS 読み + リーク検査（1000 回） ==
bind-ps-demo sources=0 timeRemainingEstimate=-2.0 (=kIOPSInfinityTime: AC 給電/バッテリー無しの正常値)
bind-ps-demo battery-absent path OK: list 空 = BatteryInstalled 相当 false（デスクトップ正常）
bind-ps-demo iops calls ok=true
bind-ps-demo leakcheck loops=1000 resident 6717440B -> 6569984B diff=-144.0KB
bind-ps-demo leakcheck PASS
demo-ps: GREEN
```

kb-battery-menubar の「Apple Silicon で IOPS 空」の裏側を K/N で再現確認（list 空・estimate<0）。
**P2 では IORegistry（AppleSmartBattery）フォールバックが必須**という Swift 側の結論も裏付け。
実測の resident 計測口: `proc_pidinfo(pid, PROC_PIDTASKINFO, ...)` の `pti_resident_size`
（platform.osx。`GC.collect()` は `@OptIn(NativeRuntimeApi::class)` 必須）。

### ② AX — 緑-実機待ち（-25211 は権限なしの正常経路）

`bash Kmp/bind/scripts/demo-ax.sh`（TextEdit を `open -g` で起動し frontmost 宛てと bundle id 名指し両方）

```text
== 1) frontmost 宛て ==
bind-ax-demo AXIsProcessTrusted=false
bind-ax-demo target="loginwindow" pid=187
bind-ax-demo copy focusedWindow status=-25211 (kAXErrorAPIDisabled(アクセシビリティ権限なし))
bind-ax-demo leakcheck loops=200 resident 9043968B -> 8945664B diff=-96.0KB
bind-ax-demo leakcheck PASS

== 2) TextEdit 宛て（bundle id 名指し） ==
bind-ax-demo AXIsProcessTrusted=false
bind-ax-demo target="テキストエディット" pid=40572
bind-ax-demo copy focusedWindow status=-25211 (kAXErrorAPIDisabled(アクセシビリティ権限なし))
bind-ax-demo leakcheck loops=200 resident 9060352B -> 8962048B diff=-96.0KB
bind-ax-demo leakcheck PASS
demo-ax: PERMISSION-PENDING
```

API 組立（CreateApplication→focusedWindow→position/size の型接続・AXValueGetValue・
kAXValueTypeCGPoint/CGSize）はコンパイル/リンク済みで、通っているのは権限だけ。
開発シェルのセッションでは frontmost が loginwindow になる点も記録（実機ターミナル実行時は
実際に最前面のアプリが target になる）。

**ユーザー実機手順（②）**:
1. システム設定 → プライバシーとセキュリティ → アクセシビリティ → 実行するターミナルアプリを ON
2. `bash Kmp/bind/scripts/demo-ax.sh` 再実行
3. `focused window (AX 左上原点): x=... y=... w=... h=...` 行が出れば緑
   （AX 座標は**左上原点**。TilingCenter と同じ基準で P2 に使える）

### ① Carbon ホットキー — 緑-実機待ち（発火ログのみ）

`bash Kmp/bind/scripts/demo-hotkey.sh`（唯一の自作 cinterop。リンク確認済み:
`otool -L` に `Carbon.framework` 出現）

```text
== 登録 + 発火待ち（5s） ==
bind-hotkey-demo InstallEventHandler status=0 handlerRef=true
bind-hotkey-demo REGISTERED ⌘⌥⇧H (keyCode=4) — 発火待ち（押せる環境で ⌘⌥⇧H）
bind-hotkey-demo 発火なし（5.0s 待機）— 実機キー入力が無い環境では想定内。
bind-hotkey-demo 自己検証到達点: 登録成功 + ハンドラ生存 = HEADLESS-GREEN
demo-hotkey: HEADLESS-GREEN（登録成功＋ハンドラ生存。発火ログは wait:30 で ⌘⌥⇧H を押して提出）
```

トランポリン（`staticCFunction` → GetEventParameter で `EventHotKeyID.id` 取得）までが
Swift HotKeyCenter と同一構造。開発シェルからでも RegisterEventHotKey 成功＝WindowServer
接続は生きているので、発火はキー入力だけ待っている状態。

**ユーザー実機手順（①・発火ログ提出物）**:

```bash
Kmp/bind/build/bin/macosArm64/bindHotKeyDemoDebugExecutable/bindHotKeyDemo.kexe wait:30
# 30 秒以内に ⌘⌥⇧H を押す → 「bind-hotkey-demo HOTKEY FIRED count=1 hotKeyID=1」が出れば合格
```

（⌘⌥⇧H が他アプリと衝突していたら `REGISTERED` が出ず FAIL ログになる。その場合は
keyCode/modifiers を変えて再実行する＝HotKeyCenter の衝突検出と同じ挙動。）

## リーク検査まとめ（CFTypeRef 自動 RC の実証）

| デモ | ループ | resident 前後 | 増分 | 判定 |
|---|---|---|---|---|
| ③ IOPS | 1000 回 | 6,717,440B → 6,569,984B | **-144KB（減少）** | リーク無し |
| ② AX(frontmost) | 200 回 | 9,043,968B → 8,945,664B | -96KB | リーク無し |
| ② AX(TextEdit) | 200 回 | 9,060,352B → 8,962,048B | -96KB | リーク無し |

いずれも `GC.collect()` を暖機後・ループ後に呼んでからの計測（GC 遅延を成長と取り違えない）。
K/N は CoreFoundation オブジェクトの参照カウントを自動管理するため手動解放漏れのしようが
ない（下記陷阱 §3）。②の辞書/Value 経路は権限無し環境では実行されないため、**権限を通した
際に同じ leakcheck 行をもう一度取ること**（実機手順の副産物として出る）。

## cinterop の陷阱（kb-kotlin-native 行きの知見）

1. **同梱 platform を先に疑え（P1-B の 3/4 は cinterop 不要だった）**
   K/N 2.4.21 同梱 `klib/platform/macos_arm64` に `platform.ApplicationServices`
   （AXUIElement*/AXValue*/kAX* 一式）・`platform.IOKit`（IOPS 一式）・`platform.CoreGraphics`
   などが入っている。存在確認は
   `cat ~/.konan/kotlin-native-prebuilt-*/klib/platform/macos_arm64/org.jetbrains.kotlin.native.platform.<X>/default/linkdata/*/*.knm | strings | grep <symbol>`。
   自作 .def が必要だったのは **Carbon のみ**（platform.Carbon 不在・RegisterEventHotKey
   も全 platform を grep してゼロ）。②③ で追加リンクすら不要だった。
2. **サブフレームワークヘッダは cinterop に通らない**: `headers = HIToolbox/CarbonEvents.h`
   は `file not found`（Carbon.framework/Versions/A/Frameworks は検索されない、互換
   シンボリックリンクも現行 SDK に無い）。`headers = Carbon/Carbon.h`（umbrella）起点だと
   フレームワーク文脈からサブヘッダが解決でき、生成は約 20s で済む。
3. **CFRelease/CFRetain/CFGetTypeID は K/N バインディングに生成されない**: CFTypeRef の
   RC はランタイム自動管理。手動解放は不要かつ不可能。型の動的判定もできないので
   スキーマ既知の値は直接アクセサへ流す。CF Dictionary 読みは
   ~~toll-free bridging cast（`CFDictionaryRef as? NSDictionary`）~~ **→ ラウンド2で訂正: この cast は常に失敗（"cast can never succeed" 警告。ビルドは通るが実行時 null）。素の CFDictionaryGetValue + unchecked pointer cast で読むこと（ラウンド2 §D 参照）**。
   opaque 型（`__CFString` 等）はエクスポートされないので素の CF accessor の型変換は詰まる。
4. **CFSTR 定数は Kotlin String に畳まれる**: `kAXFocusedWindowAttribute` 等が `String` として
   生える。API の CFStringRef 引数には `CFStringCreateWithCString(null, 定数, kCFStringEncodingUTF8)`
   で明示変換する（Create 系なので返り値の所有権は Kotlin → GC が解放）。
   ※ ラウンド2実測: 畳まれるのは **CFSTR マクロ定義**の定数だけ。`extern const CFStringRef`
   宣言（`kAXTrustedCheckOptionPrompt` 等）は `CPointer<__CFString>?` のまま生える。定数ごとに型を確認すること。
5. **`<void*>`/`<const void*>` の写像は文脈で違う**: 通常関数の out 側は
   `CValuesRef<*>?` なのに、コールバック引数の `const void*` は `CPointer<out CPointed>?`。
   `staticCFunction` は型が 1 個ずれると `C function signature element mismatch` で黙殺される。
   書き方: `val cb: EventHandlerUPP? = staticCFunction { _: EventHandlerCallRef?, e: EventRef?, _: CPointer<out CPointed>? -> }`
   （`EventCallRef` の型名は `EventHandlerCallRef`）。`staticCFunction` はローカルを
   キャプチャできないので状態はファイルスコープの `AtomicInt`（`kotlin.concurrent`）。
6. **pass-by-value C 構造体は `cValue<T> { ... }`**（`RegisterEventHotKey` の `EventHotKeyID`）。
   alloc した実体はそのまま渡せない（`CValue<T>` を要求される）。
7. **マクロ関数は生成されない**: macOS の `htons` は無く 16bit スワップ自前実装でOK。
   `kotlinx.cinterop` の `ptr` / `value` / `refTo` / `plus` は個別 import 必須で、
   忘れると「receiver type mismatch」の迷宮に入る（本作成中 3 回踏んだ）。
   `refTo` は index 0 専用なので recv ループは毎回 index 0 の小 buffer + 文字列連結が簡便。
8. **kexe の stdout はリダイレクト時ブロックバッファ**: kill されるサーバ系デモは
   ログ毎回 `fflush(null)` が必須（無いと curl 検査ログが飛ぶ）。
9. **`NSWorkspace.runningApplications` は K/N AppKit に存在しない**（セレクタはヘッダにあるのに
   バインディング生成漏れ相当）。名指し検索は `NSRunningApplication.runningApplicationsWithBundleIdentifier`。
10. **resident size の計測口**: `platform.osx.proc_pidinfo` + `proc_taskinfo.pti_resident_size`
    （flavor `PROC_PIDTASKINFO`）。`kotlin.native.runtime.GC.collect()` は
    `@OptIn(NativeRuntimeApi::class)` 必須。`String.format` 不在（kb-kotlin-native §3 再確認）。
11. `CFTypeRefVar`（CFTypeRef* の out 引数用）は **package `platform.CoreFoundation`** に
    生える（klib 実体は CoreFoundationBase 側で package 名は別）。AX/Carbon 双方の out 引数で使った。

## 権限待ち・ユーザー実機待ちの一覧

| 項目 | 待ち内容 | 手順の場所 |
|---|---|---|
| ① HOTKEY FIRED ログ | 実機キー入力（⌥⌘⇧H）**※手順はラウンド2 §A の 1 行コマンドで更新済み** | 本レポート「ユーザー実機手順（①）」 |
| ② AX 座標ログ（Finder/TextEdit） | ターミナルへのアクセシビリティ許可（TCC）**※手順はラウンド2 §B（`--prompt` 先出し）で更新済み** | 本レポート「ユーザー実機手順（②）」/ demo-ax.sh ヘッダ |
| ② の権限通過後リーク再計測 | ②許可後にもう一度 demo-ax.sh を回す | 同上 |

未署名 kexe への単体許可は不可（TCC は bundle ID+署名 ID 紐付け、kb-signing-tcc と同じ壁）。
親ターミナル経由の継承が通るかどうかが実機判断の要点。通らなければ P3 の .app バンドル
（エージェント C の `kn-bundle.sh` 経路）での確認に回す。

## 司会への申請事項

- **ルートファイルの変更要求なし**（settings/gradle.properties/libs.versions.toml は無変更で全緑）。
- `:bind` の依存追加もなし（外部依存ゼロ維持。cinterop framework は linkerOpts 直指定のみ）。
- 陷阱 §1–§11 は `doc/kb-kotlin-native.md` の cinterop 節（新規 §）行き推奨（当レポートに全文あり、
  司会の kb 追記時に転記可）。
- 補足: ④ の `bindHttpDemo serve` は P2 プレゼンサーバの土台としてそのまま流用可
  （`Connection: close` 準拠・単一スレッド event loop への拡張余地あり）。

---

# 実機反馈ラウンド 2（2026-12-26）

対象: ① ホットキー発火失敗への対処 + macOS 27 実機判明事項（AX 許可の＋ボタン無し）の反映。
変更ファイル: `HotKeyDemo.kt` / `AxDemo.kt` / `PsDemo.kt`（潜伏バグ修正）/
`scripts/demo-hotkey.sh` / `scripts/demo-ax.sh`。`cd Kmp && ./gradlew :bind:build --no-daemon` 緑。

## A. ホットキー発火失敗 — 原因分析と修正方針（方案 A 採用）

**症状**: ラウンド1形状（CLI → RegisterEventHotKey 成功 status=0 → 素の `CFRunLoopRunInMode`
待機）で、実機で ⌥⌘⇧H を押しても `kEventHotKeyPressed` が届かず「発火なし」。

**原因分析**: Carbon ホットキーの配送は WindowServer がシステムキー入力フックでキーを検知し、
そのプロセスのイベント経路に `kEventHotKeyPressed` を投递する形で実現される。
`RegisterEventHotKey` の登録自体は WindowServer との「登録用チャネル」が通れば成功するが、
**イベント投递には UI クライアントとしてのセッション接続**が要る。NSApplication を
起こしていない CLI プロセスはその接続を張らないため「登録は効くが配信が来ない」状態になる。
傍証: 同一環境の AX デモで `frontmostApplication` が `loginwindow` を返していた
（＝このプロセスは GUI クライアントとして最前面セッションに参加できていない）。
本番 Swift は LSUIElement の NSApplication アプリ内で登録しており発火する。

**方案比較と選定理由**:
- **方案 A（採用）**: `NSApplication.sharedApplication`（初アクセスで WindowServer と
  セッション接続）+ `setActivationPolicy(.accessory)`（LSUIElement と同義）+ delegate の
  `applicationDidFinishLaunching:` で登録 → `NSApp.run()` で待機 → `dispatch_after` で
  wait 秒後 `terminate`。**発火実績のある本番と同一形状**であり、届く理屈が説明できる。
- 方案 B（不採用）: `TransformProcessType(kProcessTransformToUIElementApplication)` は
  carbon klib に**生成されていなかった**（Processes.h が umbrella 展開されない）ため
  .def 拡張が必要。かつ A と違い「NSApp.run() イベントループで受ける」実績形状ではない。
  実機キーを消費して両方を試せる状況ではないため、実績側の A を正とした。
- ObjC delegate は **protocol override（`applicationDidFinishLaunching:`）のみ**で完結
  （`class_addMethod` トランポリン不要・:ui に依存しない）。カスタムセレクタは使わない。

**既定 wait を 5s → 30s**（ラウンド1は「5s 以内に押す」こと自体が実機で困難だった）。
起動時に「⌥⌘⇧H を 30 秒以内に押してください」を明示ログ（fflush あり）。

**実装中の追加陷阱 2 個**（kb 行き）:
- `NSApplication.terminate(_:)` は **`run()` に戻さずプロセスを殺すことがある**。
  終了時ログは `run()` 後続ではなく `dispatch_after` ブロック内（terminate 前）に印字する。
- 検証スクリプトの発火マーカーは `HOTKEY FIRED count=` にすること。案内文に
  "HOTKEY FIRED" という語を含めると grep 誤検出で偽 FIRED になる（実測で踏んだ）。

**HEADLESS 検証ログ**（デモ実行。押下なしの正常系）:

```text
== NSApp（Accessory）起動 + 登録 + 発火待ち（wait:30） ==
bind-hotkey-demo NSApplication を起動します（Accessory。既定 30s 待機）
bind-hotkey-demo NSApp launched (activationPolicy=Accessory) — GUI セッション接続確立
bind-hotkey-demo InstallEventHandler status=0 handlerRef=true
bind-hotkey-demo REGISTERED ⌥⌘⇧H (keyCode=4) — WindowServer に登録反映済み
bind-hotkey-demo ⌥⌘⇧H を 30 秒以内に押してください（押下直後に HOTKEY FIRED と出ます）
bind-hotkey-demo wait 30s 経過 — NSApp を終了します
bind-hotkey-demo 発火なし（30s 待機）— 実行中に ⌥⌘⇧H が押されなかった。
bind-hotkey-demo 自己検証到達点: NSApp 起動 + 登録成功 + ハンドラ生存 = HEADLESS-GREEN

demo-hotkey: HEADLESS-GREEN
```

**ユーザー実機再実行（1 行）**:

```bash
bash Kmp/bind/scripts/demo-hotkey.sh   # 起動後 30s 以内に ⌥⌘⇧H → "HOTKEY FIRED count=…" → demo-hotkey: GREEN/FIRED
```

## B. AX 許可 — macOS 27 実機判明「＋ボタン無し」への対応

**実機判明**: 現行 macOS（27）のアクセシビリティ設定ペインには＋ボタンが無く、リストには
「アクセスを要求したアプリ」のみが表示される（説明文: 「…アクセシビリティ用として指定された
アプリのみがここに表示されます」）。既存 KonpeTools が許可取れているのも
**アプリ側が要求プロンプトを出したから**と考えるのが自然。

**対応**: `AxDemo.kt` に `--prompt` モード追加。
`AXIsProcessTrustedWithOptions(kAXTrustedCheckOptionPrompt=true)` を呼び、TCC 一覧に
エントリを生やす。実装上のポイント（kb 行き）:
- 引数は `CFDictionaryRef`（**Foundation 辞書からは作れない** — §D の bridging 失敗と同根）。
  `CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, …)` +
  `CFDictionaryAddValue` で素の CF 辞書を組み立てる。
- 値は **`kCFBooleanTrue`（CFBoolean 実体）**。Kotlin `Boolean` や NSNumber では渡せない。
- `allocArray<CFTypeRefVar>` の添字代入はオーバーロード解決が壊れて通らなかった
  （`[0].value=` でも不可）→ 可変辞書経路が唯一の現実解。
- `kAXTrustedCheckOptionPrompt` は `extern const CFStringRef` なので **CPointer のまま**生える
  （ラウンド1 §4「CFSTR 定数は String 畳み込み」はマクロ定義限定。混同注意）。

**HEADLESS 検証ログ**（`--prompt`。プロンプト表示自体は TCC が行うため「API がエラーなく
呼べて trusted が取れる」まで）:

```text
bind-ax-demo AXIsProcessTrustedWithOptions(prompt=true) trusted=false
bind-ax-demo アクセシビリティ許可を要求しました。システム設定にこのアプリ（の実行主体ターミナル）が
bind-ax-demo 一覧に出ます → トグル ON → ターミナル再起動 → 再実行、で通るようになります。
```

**`demo-ax.sh --grant-help` 更新**（＋追加 → 要求先出しフローへ）。手順サマリ:
1. **Terminal.app** で `bindAxDemo --prompt` を 1 回実行（要求を出す。TCC は実行主体の
   bundle ID+署名に紐付く — kb-signing-tcc と同じ壁。開発シェル直実行は責任親が怪しい）
2. 設定ペイン（`--grant-help` が深いリンクで開く）→ 一覧に出たターミナルアプリのトグル ON
3. ターミナル再起動 → `bash Kmp/bind/scripts/demo-ax.sh` 再実行 → 座標行が出れば緑

**ユーザー実機再実行（1 行）**:

```bash
bash Kmp/bind/scripts/demo-ax.sh --grant-help   # 手順表示+設定ペイン open（許可出し）→ 許可後は bash Kmp/bind/scripts/demo-ax.sh
```

## C. TCC エントリの性質（grant-help に明記済み）

TCC の許可は**実行主体の bundle ID + 署名 ID**に紐付く（kb-signing-tcc と同一の壁）。
未署名 kexe を単体でリストに出すことはできず、実機運用では「要求を出したターミナルアプリ」
が許可対象になる。開発シェル（launchd System domain）からの直実行は責任親が不定のため
**Terminal.app からの実行を必須**として grant-help・レポートともに明記。

## D. 潜伏バグ修正（③ PsDemo・② にも波及しえた陷阱）

ラウンド2のビルド警告で判明: **`CFDictionaryRef as? NSDictionary` は「cast can never
succeed」**（コンパイルは通るが実行時常に null）。バッテリー搭載機ではラウンド1の PsDemo は
値が全部 null になっていたはず（本機は list 空なので偶然見えていなかった）。→ 素の
`CFDictionaryGetValue` + 返り CFTypeRef の **unchecked pointer cast**
（`v as CFStringRef?` / `v as CFNumberRef?` — CPointer 間の cast なので実行時は素通り）+
`CFStringGetCStringPtr` / `CFNumberGetValue` で読む形に修正。`kCFTypeDictionaryKeyCallBacks`
等のグローバル構造体は `.ptr` でそのまま渡せることも確認。
AxDemo の `winRef.value as AXUIElementRef?`（CFTypeRef→AX 型）は CPointer 間なので無事。
**「CF 型 → ObjC クラス」の `as?` だけ禁止**（P2 実装時の注意として kb 推奨）。

## ラウンド2 合否サマリ

| デモ | 状態 | 差分 |
|---|---|---|
| ① ホットキー | **緑-実機待ち**（HEADLESS-GREEN・NSApp 経路） | 方案 A 実装・既定 30s・FIRED 判定マーカー修正 |
| ② AX | **緑-実機待ち**（PERMISSION-PENDING＋`--prompt` 追加） | macOS 27「＋無し」対応の要求先出しフロー |
| ③ IOPS | **green**（回帰確認 + 辞書読み潜伏バグ修正） | CF 直接読みへ切替（搭載機で正しく読める形状に） |
| ④ HTTP | **green**（回帰確認のみ） | 変更なし |

`bash Kmp/bind/scripts/demo-{http,ps}.sh` 緑 / `demo-hotkey.sh` HEADLESS-GREEN /
`demo-ax.sh` PERMISSION-PENDING / `demo-ax.sh --grant-help` 手順表示+ペイン open 確認済み。

---

# 実機反馈ラウンド 3（2026-12-26）— .app 化と TCC 検証の位置づけ

**実機反馈**: ラウンド2の `--prompt`（kexe 直実行）では「やっぱり一覧に出ない」。
**最有力原因: bundling されていない kexe では TCC がリクエスト主体を登録できない**
（本番 KonpeTools は .app なので許可取れている／P1-C の KonpeUiDemo.app と同様に
.app として要求を出す必要がある、という推定）。

本ラウンドはこれを **P3「Kotlin 産 .app で TCC 権限が維持/取得できるか」の事前検証**として
位置づける。成功すれば kb / PROGRESS に「K/N 産 .app でも TCC 許可取得可」の証拠になる。

## A. .app バンドル化（`Kmp/bind/scripts/bundle-axdemo.sh` 新規）

`kn-bundle.sh`（C 所有）の写しを bind ローカルに作成。`bindAxDemo.kexe` →
**`Kmp/bind/build/bundle/KonpeAxDemo.app`**:

- `Contents/MacOS/KonpeAxDemo` + Info.plist（**LSUIElement=true**・
  bundle ID **`app.konpeto.konpetools.axdemo`**（本番 ID 流用禁止・TCC 破壊防止の
  絶対ルールをヘッダに明記）・版数 `0.0.1-demo`・`NSPrincipalClass=NSApplication`）
- 署名: `codesign --force --sign - --options runtime`（**ad-hoc + hardened runtime**。
  開発シェルで通る。正式署名は GUI セッション限定なので不使用・kb-signing-tcc）

**HEADLESS 検証結果**（開発シェルで確認済み）:

```text
Info.plist: OK（plutil -lint）
codesign -dv: Identifier=app.konpeto.konpetools.axdemo
            flags=0x10002(adhoc,runtime)  Signature=adhoc  TeamIdentifier=not set
codesign --verify --strict: OK
otool -L: システムフレームワークのみ（外部依存なし）
```

## B. `open` 起動でも動く AxDemo（ファイルログ + `--prompt` 挙動）

open 起動は stdout が取れないため、全ログを **`~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log`**
にも書く（C の KonpeUiDemo と同流義。`demo-ax.sh` が行番号スライスで「今回の run だけ」を検査）。
起動時に `bundleId=` / `bundle=` を必ず印字 — TCC に見える主体が何かの生命線。

**`--prompt` 時の挙動 = 「即終了」を選んだ根拠**（wait:<秒> 明示時のみ待機）:
1. TCC の「要求したアプリ」登録は `AXIsProcessTrustedWithOptions` を呼んだ時点で完了し、
   プロセス生存に依存しない（待ち時間に意味がない）
2. 生存したままだと許可 ON 後の再 `open` が LaunchServices の「起動済み」判定に当たり
   new args の受け渡し/取り込みが不確実になる。**毎回起動し直す方が冪等**
3. 許可 ON はシステム設定でのユーザー操作。デモアプリが待機しても状況は変わらない

**HEADLESS 検証ログ**（`open KonpeAxDemo.app --args --prompt …`。開発シェルからでも起動できた）:

```text
[.. 11:21:43 2026] bind-ax-demo run args=--prompt app:com.apple.TextEdit leaks:200 pid=80059
    bundleId=app.konpeto.konpetools.axdemo bundle=.../build/bundle/KonpeAxDemo.app
[.. 11:21:43 2026] bind-ax-demo AXIsProcessTrustedWithOptions(prompt=true) trusted=false
[.. 11:21:43 2026] bind-ax-demo アクセシビリティ許可を要求しました。…一覧に **KonpeAxDemo**（のトグル）が出るはずです（実機確認待ち）。
[.. 11:21:43 2026] bind-ax-demo 要求を出して終了。許可 ON 後に起動し直してください（即終了設計・理由はコード内コメント）
```

→ `NSBundle.mainBundle.bundleIdentifier` が .app の ID を返しており、**バンドルコンテキスト
での起動が確認できた**。API 要求はエラーなく发出、プロセスは自己終了。

**K/N 追加陷阱（kb 行き）**: `platform.posix` に `ACCESS_DEFAULT` は無い（`mkdir` の mode は
`0x1C0u`=0700u を直書き）。`ctime` は `time_tVar.ptr.reinterpret()` で取れる（静的バッファ・
単一スレッド限定）。ファイルログは `fopen(,"a")` + `fputs("…\n".cstr)` + `fclose` で素直に書ける。

## C. `demo-ax.sh` 更新（.app 既定 / kexe フォールバック）

- **既定**: `open KonpeAxDemo.app --args --prompt app:com.apple.TextEdit leaks:200` →
  ログファイルから今回の run だけをスライスして検査 → GREEN / PERMISSION-PENDING / RED。
  .app 未作成なら `bundle-axdemo.sh` を自動実行して作成。
- `--kexe`: ラウンド2までの kexe 直実行経路をフォールバックとして保持（緑確認済み:
  -25211 正常経路 + leakcheck PASS diff=-304KB）。
- `--grant-help`: 「**bundle-axdemo.sh → open --args --prompt → 一覧に出た KonpeAxDemo を ON
  → 再 open**」フローに更新（＋ボタンで追加する手順は廃止。深いリンク open は維持）。

## D. 合否と残る実機待ち（正直書き）

| 項目 | 状態 |
|---|---|
| :bind:build / bundle 化（codesign・plutil・verify） | **緑** |
| open 起動 → ファイルログ → 要求发出（trusted=false）→ 自己終了 | **緑** |
| **一覧に KonpeAxDemo のトグルが出るか** | **実機待ち**（--prompt の要求が TCC 一覧に出るかの確認自体が本次数の検証対象。ad-hoc 署名の挙動も未確認）※**ラウンド4で訂正: 「アクセシビリティ」一覧には出ない（27.3 で支援技術専用に分割）。正解は Override ペイン（ラウンド4参照）。** |
| ON 後の focused window 座標 + リーク再計測 | **実機待ち**（出れば「K/N 産 .app で TCC 許可取得可」= P3 証拠） |

**ユーザー実機手順（1 行・Terminal.app で）**:

```bash
bash Kmp/bind/scripts/bundle-axdemo.sh && bash Kmp/bind/scripts/demo-ax.sh
```

一覧に出たら `--grant-help` の 3→4（トグル ON → 再実行）へ。緑行
`focused window (AX 左上原点): x=… y=… w=… h=…` が本ラウンドの最終ゴール。

---

# 実機反馈ラウンド 4（2026-12-26）— macOS 27.3 の AX 許可分割が真因

**確定情報（司会調査・`doc/kb-kotlin-native.md` 登録済み／本機 macOS 27.3（26C62））**:
27.3 で AX 許可モデルが分割された。

- **「アクセシビリティ」ペインは支援技術（スクリーンリーダー等）専用**。
  一般 AX アプリ（ウィンドウマネージャ等）は要求しても**あの一覧に一切出ない**
  ＝ ラウンド2〜3の「一覧に出ない」の**真因**。コード・バンドルのバグではなかった
  （bundling 自体は依然必要。ラウンド3の .app 化は無駄ではない）。
- 一般 AX アプリの許可先は **「システムとアプリ保護のオーバーライド」**
  （System & App Protection Override）。`Add App` で追加可・**ターゲット単位 scoped**
  （Ask First / At Any Time・初回 24h 一時）。広域は「Bypass System Protections」
  （全カテゴリ OK + パスワード認証）。
- `prompt=true` の**ダイアログは 27.3 では出ない**（27.3 実測レポート: WinPin 26C62 検証）。
  要求は「Recently Requested」（新設定ページの＋の奥）に記録されるだけ。
  → **アプリ自身がログ/導線で場所を説明する**必要がある。
- **既存の許可は 27.3 への更新後もすべて保持**される（Apple 公式）。

## A. 対応内容

- `demo-ax.sh --grant-help`: **Override ペイン正解フロー**に全面書き換え
  （要求 → Override で ＋/Recently Requested or **Add App**（.app パス実値を表示）→
  Choose Apps（TextEdit・At Any Time 推奨）か Bypass → 起動し直し）。
  「アクセシビリティ」ペイン案内は廃止し、深いリンクの補足に落とす。
- `AxDemo.kt`: 「一覧に出るはず」文言を実態に修正（「27.3 ではダイアログは出ない。これが正常」
  +「許可先は Override ペイン」+ Add App 案内）。
- `kAXTrustedCheckOptionTargetBundleIdentifier`（ターゲット単位信頼の新オプション）は
  **platform ApplicationServices klib に未生成**（klib strings 実測: 生成されているのは
  `kAXTrustedCheckOptionPrompt` のみ）。cinterop .def 追加なしでは使えないため
  **`--target <bundleId>` モードは作らず**。→ **P2 で `ApplicationServices/HIServices.h` を
  含む .def 追加時に検討**（自作 carbon.def と同様に extern const が CPointer で生えるはず）。

## B. 深いリンク（Override ペイン直行 URL）の調査結果

- **あり得る（未確定）**: `x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_Accessibility`
  — **macOS 27.3（26C62）実測レポート（WinPin, 2026-12-18）が「Override ペイン（旧 Accessibility
  と同一アンカー）に開く」と報告**。grant-help はまずこのリンクを開き、失敗時は旧リンク
  `com.apple.preference.security?Privacy_Accessibility` へフォールバック。
- ただし 27.3 では `Privacy_AllFiles` がトップレベルにしか飛ばない報告など**アンカー挙動の
  退行が複数報告されており、本機での着地は実機確認待ち**（「飞べなければ手動で」と正直に明記済み）。
- 開発シェルから `open` 自体は exit 0（System Settings が起動する着地面の確認のみ実機待ち）。

## C. 検証結果（HEADLESS）

| 項目 | 結果 |
|---|---|
| `:bind:build --no-daemon` | **緑**（警告なし） |
| `demo-ax.sh --grant-help` | 27.3 フロー表示 + 深いリンク open（exit 0）確認 |
| `demo-ax.sh`（app 既定経路） | PERMISSION-PENDING 回帰緑。ログ新文言確認: 「要求を記録しました（27.3 ではダイアログは出ません。これが正常）」→ Override ペイン案内 → 即終了 |
| `--target`（TargetBundleIdentifier） | **未実装**（klib 未生成。上記 A 参照。P2 持ち越し） |

## D. P3（本番 Kotlin 版）への含意

1. **既存の TCC 許可は保持される**（Apple 公式）→ 現行 Swift 版 KonpeTools のアクセシビリティ
   許可は 27.3 でも無事。**新規インストール/新規 bundle ID は Override ペインの scoped フローが
   必須**（プロンプトが出ないため、**オンボーディングで「Override ペインを開く + Add App 位置案内」
   をアプリ自身がやる**設計が必須。grant-help の 1〜5 がそのまま流用できる形にしたい）。
2. 27.3 のオーバーライドは**ターゲット単位**（Ask First / At Any Time）。本番のウィンドウ
   タイルing は「対象アプリ（Finder/各アプリ）の操作」なので、**Choose Apps 運用だと対象を
   増やすたびにユーザー操作が増える**。本番は Bypass（広域）許可を前提に、理由説明文を
   用意するのが現実的（TidBITS 指摘通り reason string は提供されない仕様）。
3. 「一覧に出ない」系の調査打ち切り: **許可確認の分岐は OS バージョンで出す文言を変える**
   （26 以前: Accessibility / 27.0〜27.2: Device Control and Data Access / 27.3+: Override）。
   P2 の権限オンボーディングに version 分岐として実装すること。

**ユーザー実機手順（1 行）はラウンド3から不変**（手順の中身は `--grant-help` が 27.3 版に更新済み）:

```bash
bash Kmp/bind/scripts/bundle-axdemo.sh && bash Kmp/bind/scripts/demo-ax.sh
```

---

# P2 ラウンド 1（2026-12-26・M22・refactor/kotlinMultiPlatform）— bind 製品化 facade 化 + shell/system 結線

所有領域拡張: `Kmp/bind/` + `Kmp/shell/src/.../shell/system/`。git 操作禁止・`--no-daemon`・
外部依存禁止・`:ui` 非依存・日本語 /// は継続。plan は `doc/plan-kotlin-native-migration.md` P2。

新規: `Kmp/bind/src/.../bind/facade/{HotKeys,Accessibility,PowerReader,LaunchAgent,FacadeSelfTest}.kt`
・`Kmp/bind/src/nativeInterop/cinterop/appservices.def`・`Kmp/bind/scripts/demo-facade.sh`
・`Kmp/shell/src/.../shell/system/BatteryModule.kt`。`bind/build.gradle.kts` に cinterop `appservices`
と executable `bindFacadeSelfTest` を追加。

## A. 製品化 facade API 一覧（shell 結線用の public 面）

### ① `BindHotKeys`（HotKeyCenter 相当・一元管理）
Carbon コールバックは `staticCFunction`（キャプチャ不可）→ 発火ハンドラはファイルスコープの
登録テーブルに保持し `EventHotKeyID.id`（自動採番 numeric ID）で引く（demo のトランポリン構造の製品化）。
signature "KPTH"（本番 Swift と同値）。**メインスレッド限定**。
```kotlin
BindHotKeys.register(id, keyCode, modifiers, handler): HotKeyRegisterResult   // Registered / Failed(status,reason)
BindHotKeys.unregister(id): Boolean
BindHotKeys.unregisterAll()
BindHotKeys.suspendAll()               // ショートカット録音中の一時退避（Swift 版と同仕様）
BindHotKeys.resumeAll(): List<String>  // 再登録失敗 id（衝突可視化）
BindHotKeys.registeredCount / failedIdsSnapshot() / statusSummary() / firedCount(id)
carbonStatusReason(status): String     // -9873=eventHotKeyExistsErr 等
```
**NSApplication 前提**: ラウンド2の教訓（投递には GUI セッション接続）を型コメントに明記。
シェルは `NSApplication.sharedApplication`+`.accessory` 起動後に登録すること。

### ② `BindAccessibility`（AX 読み取り）
```kotlin
BindAccessibility.isTrusted(): Boolean
BindAccessibility.requestAccess(prompt=true): Boolean      // 27.3 では無ダイアログ（記録のみ）
BindAccessibility.isTrustedForTargets(bundleIds): Boolean?  // 27.3 ターゲット単位。新オプション
BindAccessibility.isTrustedForAllApplications(): Boolean?   // kAXTrustedCheckTargetAllApplications
BindAccessibility.frontmostApplication() / application(bundleId): AxTarget?
BindAccessibility.focusedWindow(pid): AxFocusedWindowResult // Ok/PermissionDenied/Error（型で分岐）
BindAccessibility.windows(pid): List<AxWindow>              // title/focused/rect 列挙
axErrorReason(code): String
```
許可先は「システムとアプリ保護のオーバーライド」（Override ペイン）である旨をコメント明記。

### ③ `BindPowerReader`（バッテリー reader）
```kotlin
BindPowerReader.read(): PowerReading   // 二段構え（IOPS→AppleSmartBattery registry）+ システム残り時間優先
BindPowerReader.systemRemainingMinutes(): Int?
```
`PowerReading` は生値のみ（表示規則は Core `BatteryDisplay`、D-11/D-7 境界維持）。
`CFDictionaryGetValue` 修正済み CF アクセサを facade 化。**IORegistry の mach オブジェクトだけ
`IOObjectRelease` 明示解放が必要**（CF と違う・コード内コメント）。

### ④ `BindLaunchAgent`（plist 生成・検証）
```kotlin
BindLaunchAgent.validate(spec): List<String>            // 静的校验のみ（書かない）
BindLaunchAgent.renderPlistXml(spec): String
BindLaunchAgent.install(spec, dryRun=true): LaunchAgentResult   // 既定 dry-run。実書込は明示時のみ
BindLaunchAgent.uninstall(label, dryRun=true)
BindLaunchAgent.launchctlBootstrapArgs/BootoutArgs(...) // 引数生成のみ（実行しない）
BindLaunchAgent.plistPath/isInstalled(...)
```
**本番 ID `app.konpeto.konpetools` は validate/install/uninstall で常に拒否**（demo ID のみ可）。
launchctl は実行しない（引数生成まで。実セッションの常駐状態を R1 検証で変えない）。

## B. TargetBundleIdentifier の可否 → **可（自作 .def で対応）**

`kAXTrustedCheckOptionTargetBundleIdentifier`（27.3・extern const CFStringRef）は同梱
platform.ApplicationServices klib に**未生成**（旧 SDK 生成）。対応可否の実測:
1. `headers = HIServices/HIServices.h`（サブ FW 直呼び）→ **不可**（clang file not found）。
2. `headers = ApplicationServices/ApplicationServices.h`（umbrella）→ cinterop は通るが
   **AX シンボルが 1 個も生成されない**（klib 実測: CGPDF*/ColorSync 系のみ）。**陷阱・kb 行き**。
3. **採用**: `appservices.def` の `---` ブロックで `extern const CFStringRef kAXTrustedCheckOption
   TargetBundleIdentifier`（と `kAXTrustedCheckTargetAllApplications`）を**weak_import 付きで直接
   extern 宣言** + `-framework ApplicationServices`。シンボルは 27.3 SDK の ApplicationServices.tbd
   / HIServices.tbd にエクスポート済み（grep 実測）。→ **ビルド緑・実行時解決可**。
   weak_import なので 27.3 未満 OS では null 解決 → facade は `null`（判定不能）で返す設計。
   実機（27.3）で `isTrustedForTargets(["com.apple.TextEdit"])` が `false` を返すことを確認（実在シンボル）。

## C. shell/system 結線（バッテリー実演）

`BatteryModule : Utility`（core の `Utility` 契約）が `bind.BindPowerReader`（実測）→
`core.BatteryDisplay`（純関数）→ `MenuState`（メニュー文字列/情報行/changeKey）へ畳む。
NSMenu には結線しない（C の枠待ち・司会待ち）。`BatteryModule.selftest()` で結線前自己検証。

**検証**: `:bind:build` 緑 / `demo-hotkey` HEADLESS-GREEN / `demo-ps` GREEN / `demo-ax`
PERMISSION-PENDING（正常）/ `demo-facade` GREEN（facade 4 項目 + demo plist lint + 往復削除）/
facade selftest pass=4 fail=0（hotkey 2登録+衝突+全解除・電源 200 loop リーク diff<4MB・
AX 完走・LA 校验/dry-run/本番ID拒否）。**`BatteryModule` 単体は core/bind klib 解決で緑**
（HEAD の core/bind を一時ビルドし kotlinc-native で `-p library` 緑・selftest 実行も GREEN）。

### 司会への結線依頼コード例（konpeShell main）
```kotlin
// 起動時: NSApplication(.accessory) を起こしてから（ホットキー投递の前提・ラウンド2教訓）:
// val hk = BindHotKeys.register("history-toggle", kVK_ANSI_H.toUInt(),
//     (cmdKey or shiftKey or optionKey).toUInt()) { /* 履歴パネル切替（C の UI） */ }
// if (hk is HotKeyRegisterResult.Failed) statusMenu.markConflict(hk.id, hk.status)

// バッテリー（メニュー文字列生成だけ。NSStatusItem 結線は C と絡むため司会/C 側で）:
if (args.contains("--battery-selftest")) BatteryModule.selftestExit()  // exit code 付き
val battery = BatteryModule()
val st = battery.currentMenuState(settingsEnabled = settings.batteryMenuBarEnabled)
// st.visible / st.buttonText / st.percent / st.isCharging / st.healthLine / st.chargePowerLine
// 前回 st.changeKey と違えば描き直す（無変化ガードは結線側）。60s+IOPS通知で再評価。
```

## D. 残課題・実機待ち

- `konpeShell` main から `BatteryModule`/`BindHotKeys` を呼ぶ結線は**司会**（facade/selftest は public 済み）。
- ホットキーの**発火投递**は NSApplication 起動時に実機キーで確認（`demo-hotkey.sh`）。
- AX 座標取得・Override ペインでの許可付与は**実機待ち**（ラウンド3/4 の手順そのまま）。
- `--battery-selftest`/`--hotkey-selftest` の main 引数分岐の追加も司会（`BatteryModule.selftestExit()` 用意済み）。
