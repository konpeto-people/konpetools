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
   **toll-free bridging cast（`CFDictionaryRef as? NSDictionary` / NSNumber）が最速で安全**。
   opaque 型（`__CFString` 等）はエクスポートされないので素の CF accessor の型変換は詰まる。
4. **CFSTR 定数は Kotlin String に畳まれる**: `kAXFocusedWindowAttribute` 等が `String` として
   生える。API の CFStringRef 引数には `CFStringCreateWithCString(null, 定数, kCFStringEncodingUTF8)`
   で明示変換する（Create 系なので返り値の所有権は Kotlin → GC が解放）。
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
| ① HOTKEY FIRED ログ | 実機キー入力（⌘⌥⇧H） | 本レポート「ユーザー実機手順（①）」 |
| ② AX 座標ログ（Finder/TextEdit） | ターミナルへのアクセシビリティ許可（TCC） | 本レポート「ユーザー実機手順（②）」/ demo-ax.sh ヘッダ |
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
