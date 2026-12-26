# kb: プレゼンツール（LT-System 移植）— Swift 実装に効く知見

LT-System の `doc/kb-auth-url-token.md` / `kb-architecture-decisions.md` /
`kb-tailscale-funnel.md` / `kb-start-script.md` から、**KonpeTools での Swift 実装
（plan-presentation-server.md / P23）に効くものだけ**を集約した。実測値・制約・
「やめた理由」が本体。コード詳細は P23 を正とする。
司会画面・弾幕の UI 知見（`kb-host-screen.md` / `kb-danmaku-lanes.md`）はフロント側で、
フロントは無修正移植のため原則 LT-System 側に残す（§6 の関連のみ持ってきた）。

## 1. 認可と URL トークン（kb-auth-url-token）

- 防御は**トークンの長さではなくロール分離**。`/p/`（POST のみ・QR に載る）
  `/d/`（GET のみ）`/h/`（全許可・ターミナルにしか出さない）の 3 個。
  QR を 1 枚撮られても「他人がコメントできる」までに被害を限定するのが目的
- トークンは **16 バイト（128 bit）→ base64url 22 字で十分**。長くても QR の版が
  上がるだけの損失。ECC=M 前提の目安: URL 約 55 字で**版 4（33×33）**、約 76 字で版 5。
  **CIQRCodeGenerator の行列サイズはこの見積りで検算する**（上映距離に効く）
- 不一致は**常に 404 同型**（本文・ヘッダまで同一。403/401 はセッション存在を漏らす）
- **パスにトークン、API にトークン**。API ルートは `/api/{d,h}/*` でトークンは
  Cookie / ヘッダ / `?t=` の中。**Cookie 昇格は Host/Display のみ**（`/p` は昇格しない:
  昇格すると QR が読めなくなる損失が上回る）。開発経路 `x-rt-token` ヘッダと
  `?t=`（SSE と `<img>` はヘッダを付けられない）は Swift 版も維持（検査がこれで叩く）
- 定数時間比較は「忘れないための仕組み」。不一致応答にトークンを載せない
- 投稿だけ IP レート制限。**Funnel を越えたとき X-Forwarded-For に実 IP が立つかは
  未検証のまま**（立たないとレート制限がトークン単位に落ちる。本番前に潰す宿題）
- 印刷 QR 事故: 起動ごとにトークンが変わるので QR はその場で生成。印刷前提を作らない

## 2. SSE と Tailscale Funnel（kb-tailscale-funnel）

- Funnel 公開ポートは **443/8443/10000 の 3 つのみ**（ローカル側は自由）。
  TLS 終端は手元 tailscaled（証明書管理ゼロ）。公開名 `<machine>.<tailnet>.ts.net` は
  **マシン固定**→パスのトークンが唯一の防御。band 上限は非公開 → SPA は gzip 後
  100KB 級目標・UI ライブラリ/Web font 禁止の由来。**新規 DNS は最大 10 分**なので
  「開会 30 分以上前に起動」の運用ルールは README に残す
- **heartbeat 20 秒は必須**（議題が動かない 5 分が必ずある）。フロントの
  watchdog 45 秒は実装済み・不変。**Bun の `idleTimeout`（既定 8 秒）が SSE を切った**
  教訓は Swift では「SSE 接続にサーバー側アイドル切断を作らない」こと。
  代わりの脅威は **App Nap**（P23 §7.3 の `beginActivity(.latencyCritical)` に対応）
- gzip: **SSE は明示的に除外**（小さなフレームを溜めて弾幕が止まるのをライブラリ既定に
  預けない）。静的アセット・JSON は圧縮する。実測（band 制限下で効く）:
  JS 237KB→75KB、司会 snapshot 3000 件 423KB→**9KB**。
  **転送量は必ず `curl --compressed` でサーバの外から測る**（ビルドツールの gzip 値は嘘）
- macOS の tailscale は **.pkg 版必須**（App Store 版は funnel 不可）
- **2026-12-26 ユーザー指示: この環境では funnel 禁止**。実 `tailscale serve/funnel` の
  実行・有効化・公開テストは行わない（実网络に出す操作を検証でもしない）。funnel 周りの
  検証は **偽 tailscale スタブを PATH に差し込む決定的検査**（check-start.ts と同じ方式・
  引数ログで起動/閉じ/警告/証跡を確認）に限定し、「実 tailscale 疎通」を実機待ちに
  載せないこと。M22 Kotlin 移植の funnel 項目もこの方針（A へ伝達済み）。もし誤って
  開いていたら `tailscale funnel --reset` を手動で
- **同: serve が本番稼働中であることがさらに重要**（2026-12-26 実測）。この機械には
  serve プロキシ 5 本（443/:8443/:9300/:9301/:10000・全 tailnet only）に実サービスが
  載っており、**funnel/serve の変更系コマンド（`--reset` 含む）が 1 発走ると設定が
  上書きされて全サービスへのアクセスが失われる**。funnel 系の検証ハーネスは
  「`command -v tailscale` が sandbox 内の偽バイナリを指していなければ即失敗」の
  **アサート必須**。司会は読み取り専門で `serve status` の基準照合（drift 検知）を行う

## 3. 起動・終了・外部コマンドの嘘（kb-start-script）

Swift 実装（P23 §4.1/§7）でそのまま仕様に落ちるもの:

- **終了パスの書き込みは同期一択**。async 書き込み + 終了は「保存した」と表示して
  **音もなく消える**（3000 件実測）。`writeFileSync` → Swift では `Data.write(.atomic)`。
  報告していいのはディスクに載ったことだけ
- **tailscale CLI は失敗しても exit 0 を返す**。開封/クローズとも判定は**出力文字列**
  （`cliFailed` の正規表現 + 「開いた」は URL が 1 個取れたときだけ）。
  閉じ損ねたら `tailscale funnel --reset` を手で、を**赤で明示**。末尾 `/` 付き URL を
  そのまま連結すると `//p/` の読めない QR になる（末尾除去必須）
- **env は全部 `\|\|` 主義（空値 = 未指定）**。`PUBLIC_BASE_URL=` の空値で QR が
  `/p/<token>` になり、`PORT=` でランダムポート、`RATE_LIMIT_PER_MIN=` で全投稿 429
  （実測済みの最悪表）。優先順位は `--funnel > 実環境変数 > .env > 焼き込み > LAN IP 自動`
- **base の由来表示は飾りでなく検査対象**。「`.env` に書いたのに環境変数が勝った」で
  嘘を書いた実測あり。表示文言ごと移植する
- **IOPM アサーション名の実物**: `-d`=`PreventUserIdleDisplaySleep`、
  `-i`=`PreventUserIdleSystemSleep`、`-s`=`PreventSystemSleep`（**AC 電源のときだけ効く**）。
  caffeinate はアサーション作れなくても黙って素の exec に落ちる（= 守られていない）。
  **蓋を閉じるのは止められない → 運用「蓋は閉じない」で決まり**
- **既定値は「誰がどう叩くか」の一部**。配布物に wrapper は無いので、
  KonpeTools の `--lt-serve` / .app 起動で「開く・開かない」の既定を分けた
  Bun exe の教訓（§9.5）は、トグル起動とヘッドレス起動の既定にそのまま効く
- 検査の型: 外部コマンド（tailscale/open/pmset）は**子プロセスの PATH を偽バイナリに
  差し替えて**両系統決定的に検査する（Swift の `Process.environment` でも同じ手）。
  **検査が本物のブラウザを開く罠**（既定 ON + PATH 継承）に注意。
  SIGINT/SIGTERM は本物を送る（関数を直接叩くと exit 前後関係を検査できない）
- 終了時に司会 URL を再掲しない（ターミナルログのトークン 2 個は誤配布事故の元）
- Bun exe 内蔵（§9.2/9.3）は Swift で意味が変わるが、教訓は残る:
  **「認可が生きるのに画面だけ死んだサーバ」は起動ログが元気なので気づけない**
  → 静的アセットは `Bundle.main` 絶対パスで解く（Finder 起動の cwd=`/` に依存しない）。
  成果物 3 個の名前固定と「3 個以外出たら音を出す」は plan-lt-port.md 手順2 が同じ役目

## 4. 採用/不採用の系譜（kb-architecture-decisions・再論防止用）

- **「サーバを立てるのは議論中だけ」**という運用前提が DB・セッション管理・履歴・
  マルチインスタンスを丸ごと消した。Swift 版でも状態はメモリ 1 個 + JSON 1 個
- WS 不採用・**SSE 採用**（下り一方通行 + `Last-Event-ID` が無料）。
  polling は降格先として維持（`?since=` 差分は SSE より単純）
- **1 プロセス = 1 セッション**。`sessions` テーブルを作らないことで消える実装が多い
- 承認キューなし（司会の隠す/止める/全消去で運用）。onair はポインタ 1 個。
  検証は zod 等なしの `validate` 1 本（**規則が 10 項目を超えたら再考**）
- 判断の順番: (1) 運用制約が設計を軽くする (2) 通信は方向で分類してから手段を選ぶ
  (3) 公開 URL が固定なら防御は長さでなく分離

## 5. 数値メモ（実測）

| 項目 | 実測 |
|---|---|
| 弾幕の耐えどころ | 1920×1080・領域 648px → 10 レーン（フロント側定数） |
| 全件購読 | 1 時間ぶん 3000 件でも司会画面は許容内（フロント実測。ring 300 はこれとは独立） |
| snapshot gzip | 3000 件で 9KB（レート制限より転送側の余裕の証左） |
| 同期保存 | 436KB 同期書き込みは体感なし（終了処理に使える） |
| SSE drift 合格線 | 込み合い試験（5 件/秒）で ±300ms（P23 §6） |

## 6. フロント側の不変契約（サーバが守るべき面）

フロント（`Web/presentation/`）は無修正で置く前提なので、以下の**フロント前提**が
サーバ仕様に化す: クリップボード API は secure context（https か localhost）にしか
存在しない → 司会・上映は localhost 誘導 / funnel は https。export は Blob で落とす
（`?t=` を増やさない）。WebRTC 共有・字幕・拍手はサーバは中継と lease のみ（P23 §4.6）。

## 7. QR 生成の実測（2026-12-22・S0-2 クリア）

`CIQRCodeGenerator`（ECC=M）に参加者 URL（約 50 字）を食わせて実測:

- **1 extent 単位 = 1 px = 1 モジュール**（extent 35.0 → `createCGImage` で 35×35、一致）。
  P23 §4.3 の「extent==モジュール数」は厳密には**モジュール数 + 2**。CIQRCodeGenerator は
  **1 モジュールの quiet zone を内蔵**して出す（35 = v4 の 33 + 1+1）
- 行列抽出は extent 寸法のまま読めばよい。ただし **SVG 自前生成時は内蔵の 1 モジュールリングを
  剥がして margin 2 を自分で描く**（npm qrcode の `margin:2` と見た目を揃えるため）
- **向き注意**: CGContext は左下原点。行優先行列には y 反転が要る。実装側では finder の当たり位置
  （反転有無の両方で (1,1)/(27,1)/(1,27) にヒットした）で検証してから採用する
- **PNG 撤退案（S0-2 の保険）は不要と確定**。行列 → SVG 文字列（Core）で進めてよい

## 8. P-B 実測: state.ts の細部と JSON byte 契約（2026-12-22・実物を読んで確定）

P23 のスケッチは要所が古い/簡略だった。**仕様の正は `state.ts` の実コード**として読み直した結果:

- `SHARE_CONNECT_TIMEOUT_MS = 60_000`（20 秒ではない）で**厳密 `>`**。`CLAP_LEASE_MS = 4_000`
- `setShare(patch)` は **patch merge + `updatedAt = now` 上書き**。状態遷移の禁止（off 直書き等）は
  ルートの仕事で state 側に guard は無い。「やめて」は `setShare({ ...offShare() })` なので
  **updatedAt は now（0 ではない）**
- `setPaused` は**同じ値でも毎回配信**。変化したときだけ配信は `setClap`/`setSubtitles`/`setTheme`/`setIdleNote` の 4 つ
- `hideItem` は**対象が見つからなくても `hide` を配信**する。`clearScreen` は `clear` を配信するだけで
  **onair にも items にも触れない**（P23 §3 の「onair を nil にする」は実コードと違い、実コードに寄せた）
- `questionToTopic` は質問を**消さない／隠さない**。title は質問本文そのまま（最初の行には切らない）
- `charLen` は JS スプレッドと同じ**コードポイント数**（書記素クラスタではない）。JS の `trim()` は
  NBSP・全角スペースも落とすので Swift の `.whitespacesAndNewlines` では不一致（`jsTrim` 自前集合）
- `newToken` は 16 バイト→base64url 22 字。`newId` は 6 バイトを 1 バイト 2 桁 base36（字母 [0-9a-z]）で 12 字

**JSON byte 契約の落とし穴（実測）**: Swift `JSONEncoder` は

- **キー順が宣言順にならない**（`{"text":...,"nickname":...,"createdAt":...,"seq":...}` のように並ぶ）
- **`/` を `\/` にエスケープする**

`JSON.stringify` はキー順=記述順で `/` をそのまま出すため、Codable encode では
autosave / SSE data 行の byte 契約が守れない。→ Core に手書きシリアライザ
`PresentationJSONEncode` を置き、JS と同じエスケープ（`"` とバックスラッシュと 0x20 未満のみ。
制御文字は短縮形と小文字 hex の u エスケープ、非 ASCII と `/` は素出し）で出している。
証憑は `PresentationStateTests.testSnapshotのJSONバイト列がTSと一致する`
（bun で `fromSnapshot → toSnapshot → JSON.stringify` した 1 行を金色固定）。
デコード側は JSONDecoder のまま TS 形式も Swift の旧形式も読めるので問題ない

## 9. P-D 実測: TS ⇄ Swift 往復検査の罠（2026-12-22・`check-interop.sh` 29/0）

> **2026-12-23 追記: 本検査は撤退**（`check-interop.sh` 削除）。役割が「LT-System → Swift
> への乗り換えの安全証明」で、LT-System はマージ後アーカイブされ TS 側に生き残りがいなくなる
> ため、`--resume` を読む相手が消える。ファイルの byte 契約は今後 **Core の golden
> （`PresentationJSONEncodeTests` / autosave snapshot・TS 由来 fixture を本リポジトリに同梱済み・
> LT-System 不要）** と check-start の form 検査が担保。以下は検査から得た技法の記録として残す
> （bash/bun 技法は check-start など現役台でも有効）。

- **`( cd … && bun … ) &` に SIGINT は届かない**: `$!` はサブシェルの PID で、bash/zsh は
  シグナルを内側の bun へ転送しない。`kill -INT` 後 `wait` が無限ハングした（実測）。
  `( cd dir && exec env VAR=val bun … ) &` にすると `$!` が bun そのものになる
- **`d/state` に `topics`/`items` は無い**: 上映側は `onair`（1 件）だけ見る。一覧は `h/state`。
  往復比較を `d/state` の `topics.0.title` でやると両側 KeyError → 空 vs 空で**空振りで ok** に
  なった。比較フィールドは実在する面（`d/state`: seq/theme/idleNote/share/onair、
  `h/state`: topics/items）に分けて持つ
- **検査スクリプトの python フィールド抽出は例外を握りつぶさない**: stderr に traceback が
  出て stdout が空 → 両側一致で偽の ok。欠損は `MISS` sentinel を返して FAIL 側に出す
- **ポート残骸は失敗の意味を変える**: 前の回（中断含む）の取り残しが 8792〜8794 を握ると、
  新規サーバの bind 失敗が「検査の失敗」として読めてしまう。起動前に `lsof -ti tcp:<port>` を
  掃き、healthz 待ちは「立たなければ exit 1」の fail-fast（後段の空振りを防ぐ）

## 10. P-E 実機フィードバック第 1 巡（2026-12-22・ユーザー実測 5 件）

- **サブプロセスをメインで待つと全部固まる（実測）**: メニューから `tailscale funnel` を
  メインスレッドで `waitUntilExit` すると、その間メニュー・グローバルホットキー（タイル）が
  軒並み停止し、web 画面もローディングのまま止まったように見えた。GUI からの補助コマンドは
  専用の直列キューで走らせ、完了を `DispatchQueue.main.async` で返す。
  tailscale は**ハングすることがある**ので `run(cmd)` にタイムアウト（terminate → Darwin `kill`。
  `Process.kill()` はこの SDK に無い。`readDataToEndOfFile` を先に呼ぶと無限待ちなので、
  終了を待ってから pipe を読む順序）
- **Cmd-Q / 終了メニューに保存と funnel 閉じが繋がっていないと、開いたまま終わる（実測事故）**。
  `applicationWillTerminate` → `runtime.stop()`（保存 → funnel reset → 停止）。
  kill -9 はどこにも引っかからないので「開けた試行」証跡を UserDefaults に置く
  （`presentationFunnelAttempted`）。実証: kill -9 後 flag=1 / SIGTERM 後 flag=0。
  次回 GUI 起動時に警告 + 「reset する」ボタン（`tailscale funnel --reset` を実行して証跡消去）
- **LSUIElement アプリはメインメニューが無く、テキストフィールドで ⌘C/⌘V が効かない（実測）**。
  設定の base URL にコピペできず不便だった。`NSApp.mainMenu` に最小限の編集メニュー
  （undo:/redo:/cut:/copy:/paste:/selectAll: を target nil = レスポンダチェーン）を置く
- **メニュー項目に状態行・警告文を出すと横長爆発（実測画像）**。「稼働中 :8787 base …」や
  ts.net 警告がメニュー幅を決めてしまった。メニューは**短文の操作項目だけ**。
  状態・URL・警告は**起動時ダイアログ**（NSAlert）でまとめて教える。司会 URL は出さない
- **autosave は GUI から撤退（ユーザー決定）**: 60 秒ごとタイマーと設定スイッチを削除。
  保存はメニュー「保存」と停止時のみ。CLI `--lt-serve` の 60 秒 autosave は
  検査契約（check-start）なのでそのまま
- **NSMenuItem の二重追加は NSException でメニューが途中崩壊（実測）**:
  `menu.addItem(withTitle:...)` は「追加済み」で返す。それを `menu.addItem(item)` で再追加すると
  例外が飛んで `refresh()` がそこで中断し、1 項目だけのメニューとして表示された。
  項目を生成するヘルパーは `NSMenuItem(title:action:keyEquivalent:)` で**作るだけ**にし、
  追加は呼び出し側 1 回に限定する（headless でも `swiftc` scratch で再現確認できる）

## 11. tailscale 1.52+ で funnel の CLI が別物に（2026-12-22・1.106 実測 + 公式ドキュメント確認）

- **`tailscale funnel <port>` は foreground**。返ってこない（`Press Ctrl+C to exit`）。
  旧 LT-System / 旧実装は「即戻って URL を印字」を前提にしていたので、1.106 では
  ハング → タイムアウト kill → 「開けませんでした」の嘘 + funnel は一瞬開いて閉じる
  （ユーザー実測の不具合の正体）。正しくは **`tailscale funnel --bg <port>`**（即戻り・永続）
- **`--reset` フラグは消えた**。`flag provided but not defined: -reset`（実測）。
  閉じるのは **`tailscale funnel reset`** サブコマンド。旧実装の閉じる処理は
  新しい tailscale では毎回黙って失敗していた = 「kill しても funnel されたまま」の真犯人
- **`funnel reset` は全 serve config を消す**（実測: 「funnel config only」のはずが
  tailnet-only の serve ハンドラー 5 個が消えた。ドキュメントより荒い）。
  他ツールが serve を使っているマシンでは無差別に叩いてはいけない
  → **開く前に `serve status --json` をスナップショットし、閉じるとき
  `serve set-config` で戻す**方式へ移行中（テストマシンで消した場合の復元は
  `tailscale serve --bg [--https=<port>] <target>` で可能。今回の再縮退もそれで復元した）
- **funnel の listen は 443 / 8443 / 10000 のいずれか**。既存の serve が 443 を使っていると
  `listener already exists for port 443` で開けない（失敗理由を UI に出す直至らなかった）
- **GUI 起動（`open`）の app には PATH が無い**: 既定は `/usr/bin:/bin:/usr/sbin:/sbin` だけで
  tailscale のある `/usr/local/bin`・`/opt/homebrew/bin` が見えない → `which` が
  最小 PATH のときだけこの 2 ディレクトリを足す（PATH を差し替える検査は不変）

## 12. 実環境 funnel 実測と検査台本の機械依存（2026-12-22・M21・serve 設定空 + tailscale GUI 1.106.7 の実機）

**実 funnel 全循環 green**（Swift 版初）: `--lt-serve --funnel` の `funnel --bg` は ~1 秒で即戻り、
banner に funnel URL。public 経路で healthz `ok konpetools (swift)`・参加者ページ 200、
`serve status` に `Funnel on → proxy http://127.0.0.1:<port>`。SSE の `snapshot` が ts.net edge
経由で到着。SIGINT → ~3 秒で「funnel を閉じた」、serve status は `No serve config` に戻る
（= 事前 `{}` と同値。この環境では reset の巻き込みゼロ）、public 経路死亡・残プロセス無し。
30 分の SSE ソークは別項目のまま残。

- **ユーザー設定（UserDefaults）が CLI 検査を汚す**: `--lt-serve` も設定タブの
  `presentationBaseURL` を読む。開発機に base が入っていると「env 空 → 自動 LAN IP」検査が
  機械依存で落ちる（実測）。**HOME 隔離は効かない** — cfprefsd は UID+bundle ID で cache するため
  `HOME=/tmp/fakehome` でも実設定が読めた（実測）。正解は **UserDefaults の argument domain**:
  `KonpeTools --lt-serve -presentationBaseURL ""`（`-key value` は standard domain より優先）。
  アプリ無修正で検査だけ隔離できる。check-start の `boot()` と check-browser の起動手順に採用
- **headless Chrome の `el.click()`（synthetic）は user activation を作らない**:
  `Browser.grantPermissions clipboardReadWrite` 済みでも `clipboard.writeText` が
  NotAllowedError になり、コピー検査が「長押しでコピー」に落ちた（実測）。
  CDP `Input.dispatchMouseEvent`（mouseMoved/mousePressed/mouseReleased）の trusted クリックに
  変えて write/read とも green。activation window（数秒）内の別 evaluate で readText も通る
- **check-browser の行 index 漂移**: P22 のマイク行追加でモーダルが 4 行
  （参加者/上映/マイク/司会）になり、司会行の `[2]` 依存が「表示ボタン undefined」でクラッシュ
  → ラベル先頭一致（`司会`）で特定するよう修正。行数・トグル後行数の期待も 4 に
- **banner の由来ラベル偽表示（実測→修正）**: env 空で設定値にフォールバックしたときも
  `← 環境変数 の PUBLIC_BASE_URL` と表示していた（トラブル時のにせ原因になる）。
  `resolveBase` に `origin` を渡して「設定タブの base URL」を表示するようにした
- **check-start の一時揺れ**: 1 回だけ 45/4 を観測（SIGINT 待ち合わせのタイミングとみられる）。
  再実行で 49/0 に戻る。同じ形が頻発するなら SIGINT 後の待ちを待つ対象付きに変える
- **資源実測（idle / SSE 30 本・各 5 分・正式 build 品 `--lt-serve`・5 秒間隔サンプリング）**:
  idle RSS 10,080KB・CPU 合計 60ms・スレッド 4。SSE 30 接続で RSS +0.8MB
  （**約 27KB/本**）・5 分で CPU +40ms（heartbeats 込み avg 0.00%）・**スレッド増なし**
  （NWListener のイベント駆動。接続数に対してスレッドは増えない）。5 分間フラットでリーク兆しなし、
  終了は autosave 経路込みで正常。200 接続でも +5.5MB 程度の外挿 → サーバ側資源は実用上無問題。
  未測: 実イベント量（投稿/拍手の符号化）、tailscale edge 越し、App Nap（GUI モード固有）
- **GUI モード + funnel 経由の実測（2026-12-22・メニュートグル ON + funnel on + SSE 30 本
  （funnel URL 経由）+ 画面共有 live・304 秒）**: KonpeTools（アプリ全体）RSS 147.6→147.9MB の
  **+224KB のみでフラット**・CPU +5.1s（avg 1.66%・max 8%）。**ただし 144MB/1.66% は常駐モジュール
  （クリップボード/タイリング等）+ AppKit 込みのアプリ全体の値**でプレゼン単体の寄与ではない
  （headless 単体は 10MB/0.0%）。tailscaled は 15.2MB フラット・CPU +0.08s（0.03%）で
  **funnel edge のコストは実質ゼロ**。画面共有はサーバ側シグナリングのみで媒体はブラウザ P2P、
  コストは Safari の WebContent（符号化 ~3% + 受信 ~3%）に出る → 会場 Mac の資源心配は不要、
  共有の電池食いは「司会 Mac で長時間 ON にしない」の話。
  注: この方式ではスレッド数と GUI アイドルベースライン（トグル OFF 比較）は未取得

## 13. R7 レビュー修正で確定した実装契約（2026-12-22・`doc/plan-lt-review-fixes.md` #1〜#11）

- **HTTP パーサは本文スライス「前」に Content-Length を検証する**: `buf.count >= bodyStart + cl` の
  比較と `subdata(in: bodyStart..<bodyStart+cl)` は cl が負だと不正 Range・cl が巨大だと
  `bodyStart + cl` の**加算そのものが overflow trap**。`isFinite` や後段の max チェックでは守れない
  （crash 経路が防御より先）。RFC の「400 で返して閉じる」を `.malformed` 分岐で受ける形にした
  （読み足し継続は成立しない待ちなので不可）。回帰検査は raw socket（curl は不正 CL を送れない）
- **`NWListener(using:on:)` はバインド失敗を throw しない**: 失敗は `stateUpdateHandler(.failed)` の
  **非同期到着**。`try` を囲んだ `do/catch` のエラー文（「ポートを取れません」）は実質死んでいて、
  「動いていないのに稼働中」表示が残った。`onListenFailure` を Runtime に配線し、
  stop() と同じ契約（保存→funnel 確認→アラート）で回収する
- **tailscale の「閉じた」は文字列確認まで含めてから証跡を消す**: exit 0 嘘問題（§3/§11）と同じ根。
  `closeFunnel()` を `(closed, report)` の構造化返却にして、stop / toggleFunnel /
  clearFunnelAttempt / CLI installShutdown の 4 経路すべて「closed が true のときだけ
  markFunnelAttempt(false)」。閉じ損ないで証跡を消すと、開いたままの funnel が
  **唯一の公共安全装置（次回起動警告）から消える**。試みていない回の残骸証跡にも触らない
- **funnel 閉じの `usleep` ポーリング（20s+grace 2s）をメインで待つと ~22s フリーズ**:
  funnel トグルは非同期化したのに stop() だけ同期残留していた（kb §10 の続き）。
  通常 stop は funnel 閉じを opQueue に投げ、**終了フックだけ同期**（`closeFunnel(timeout: 5)` で
  有界化。20s のままだと OS に kill される）の 2 経路。
  順序契約「保存 → 外部公開を閉じる」は保たれる（サーバ停止済みの funnel に届くものはない）
- **PresentationState の読み取りも server.queue 経由**: 「キューからだけ触る」不変条件は
  書き込みだけでなく **`autosaveJSON()`・メニュー表示のセッション読み**にも必要
  （CoW String をメインで読んでいては競合 crash がありうる）。`snapshotSync`（有界な queue.sync）と
  funnel 状態のロックで閉じた。`queue.sync` のデッドロック点検は「キューがメインを待たない」確認
- **検査の偽陽性は「測っていない緑」**: 外部 `timeout` コマンドは macOS 素の環境に無い。
  不在時 curl は走らず `grep -c` が空に 0 を返し**期待値 0 と一致して素通り**した（check-api の
  SSE 圧縮検査）。curl 内蔵 `--max-time` を使う。同じ類で、LOG の前回残骸は古いトークンで
  全検査 404 の謎全崩れになるので preflight（healthz + LOG トークン実効性）で止める

## 14. R8 bind 失敗の握りつぶしと初回状態待ち（2026-12-22・`doc/plan-lt-bind-race.md`）

- **NWListener はバインド失敗を throw しない**（おさらい）。レビュー#3 で `onListenFailure`
  コールバックを受けたが、**代入が `start()` の後**だったため EADDRINUSE の `.failed` が
  server.queue 上で先へ走ると callback が nil で握りつぶされ、**死んだサーバが running のまま
  残留**した。以後 `start()` は `guard server == nil` で成功扱いの no-op を返し、
  ポートが空いても永久に起動できない（ユーザー実測「1 回ポート競合すると次から起動失敗」）
- 根治は **bind 失敗を同期 throw に変える**こと: `stateUpdateHandler` で
  **初回状態イベント（ready/waiting/failed）を有界 2s で待ち**、failed なら `stop()` で
  rollback して `start()` が `NWError` を throw。EADDRINUSE は実測 ~100ms で着くので
  メイン待ち受けは体感なし。`.waiting` はリトライ待ちであって失敗ではない（成功通し。
  死ねば後の `.failed` 保険が拾う）。callback 代入も `start()` の前へ（順序の穴を両方塞ぐ）
- **CLI の挙動が「生きていて動かない」→「exit(1)」に変わった**。bind 失敗で stderr だけ出して
  dispatchMain で生き続けるのは、外からは起動成功に見えて最悪（check-start に回帰 3 項目追加）
- **副次落とし穴: UserDefaults argument domain は String 進入**。`-presentationPort 18787` は
  引数ドメインに**文字列**で入り、`object(forKey:) as? Int` が失敗して**黙って無視**される。
  CLI 検査は `PORT` env を使うこと（check-start はそれでisolated）。デバッグの初手で
  はまったので記録（実機デバッグのポート切り替えも同じ穴に注意）
- **無署名 CLI バイナリでは NWListener が `.failed(EINVAL)` で起動不能**（swiftc 直接実行品で実測）。
  Network.framework はコードしぐさを見るらしい。**ad-hoc `codesign -s -` を足すと素直に動く**。
  presentation のListener挙動を単体で確かめる harness は「本物の Sources を symlink した
  SwiftPM 実行物 + codesign + ファイルシグナルでの決定的タイミング」で作るのが速い
  （占有者 kill のタイミングを sleep で合わせると必ず競合する。`dead.flag` のような
  観測可能イベントで待たせる）
