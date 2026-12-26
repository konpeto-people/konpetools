# KonpeTools 進捗

macOS 常駐の自前ユーティリティ・スイーツアプリ（メニューバー 1 個・権限 1 セット）。
当面のモジュールはクリップボード履歴とウィンドウタイル。
設計と選定判断（`D-*`）は `doc/DESIGN.md`。

## 関連ドキュメント

- `doc/DESIGN.md` — 設計・選定記録（D-1〜D-18）・iPadOS の現実
- `doc/feasibility-window-tiling.md` — ウィンドウタイルの実現可能性調査（macOS / iPadOS）
- `doc/feasibility-kotlin-native.md` — Kotlin/Native（macosArm64 単一ターゲット）再構築試算：48/48 ファイル Kotlin 化可・工数 3〜5 人月・Footprint +1.5〜2 倍
- `doc/plan-kotlin-native-migration.md` — Kotlin/Native 再構築のサブエージェント 3 体並列 plan（P0 足場→P1 3 体並列→P2 結合→P3 切替）
- `doc/kb-kotlin-native.md` — Kotlin/Native（Kmp/）ビルド土台の落とし穴（entryPoint 2.4 変更・成果物レイアウト・テスト実行口・common stdlib 欠落・cinterop 陷阱 §7）
- `doc/kb-kotlin-native-appkit.md` — Kotlin/Native × AppKit interop の落とし穴（target-action は class_addMethod+trampoline・bundle 化/署名・P2 shell 雛形）
- `doc/kb-xcodeproj.md` — 手書き pbxproj / xcodebuild 運用の知見（scheme 必須・成果物パス・リンク構造）
- `doc/kb-crash-triage.md` — クラッシュログ（.ips）の読み方と IUO 初回表示クラッシュの落とし穴
- `doc/kb-signing-tcc.md` — 署名・鍵束・TCC の制約と**他 Mac への配布（公証なし）**
- `doc/kb-residency.md` — 常駐リソース実測（M4: RSS 約95MB / v0.3.0 再測: Footprint 12MB・RSS 44MB・CPU 0.03%、`scripts/measure-load.sh`）
- `doc/kb-clipboard.md` — クリップボード記録とペースト（Concealed/Transient・自書き込み目印・CGEvent 送出）
- `doc/kb-launchagent.md` — LaunchAgent 常駐化（launchctl 運用・ドメインの話）
- `doc/kb-window-tiling.md` — ウィンドウタイルの落とし穴（**AX 座標は左上原点**で NSScreen と逆 等）
- `doc/kb-hotkey-recorder.md` — Carbon ホットキーとショートカット録音（録音中の退避・? 表示・clamp）
- `doc/kb-release-drafter.md` — release-drafter 採番の落とし穴（**main 直 push も外部変更で数えられる**・run ブロックは bash -n）
- `doc/kb-menu-icons.md` — メニュー項目アイコン（**macOS 27 SDK ビルドで既定で全隠し・preferredImageVisibility で出す**）
- `doc/kb-settings-ui.md` — 設定 window の UI（スクロールペインの形・レガシーバー常時表示・NSGridView 列ぞろえ）
- `doc/kb-refactoring.md` — ソース重複の調査と解消の運用（調査/修正分離・1 番号 1 コミット）
- `doc/kb-text-lang.md` — 文章への中国語混入の実態と修正技法（Unicode エスケープ置換・語彙スキャン）
- `doc/plan-r2-pr-labels-versioning.md` — R2 PR ラベル採番と pbxproj 自動 bump（D-14・進行中）
- `doc/plan-debug-log-toggle.md` — ヘルプ タブのデバッグログスイッチ diag.log（M11）
- `doc/kb-battery-menubar.md` — バッテリー情報取得の落とし穴（**Apple Silicon で IOPS が空**・BatteryInstalled 判定）
- `doc/plan-battery-menu-info.md` — バッテリークリックメニューの計画（最大容量・充電 W・M13）
- `doc/feasibility-self-update.md` — GitHub Release zip 感知の自己アップデート調査（**可能・障害は repo private のみ**。PAT か public 化が分岐）
- `doc/kb-presentation.md` — プレゼンツール（LT-System 移植）で Swift 実装に効く知見の集約（認可/SSE/funnel/終了/env）
- `doc/kb-swift64.md` — このツールチェーン（Swift 6.4.4 / macOS 27 SDK）の実測はまり所（配列 pattern の `_` 不可・Network `SendCompletion` 改版・Vision `payloadStringValue`）
- `doc/plan-lt-port.md` — LT-System 移植フェーズ A（リポジトリ同居・D-16）の計画。サーバ実装は次計画
- `doc/plan-presentation-server.md` — プレゼンツールサーバ実装と同居統合（M21・D-17/D-18）。仕様は LT-System の P23（`plan-swift-menubar.md`）が正
- `doc/plan-lt-review-fixes.md` — feature/lt-port 3並列レビュー指摘（Blocker1+Major10）の対処計画。1 指摘 1 コミット
- `doc/plan-lt-bind-race.md` — R8。bind 失敗が 1 回あると以後の起動が silent no-op になる問題の対処（bind 失敗の同期化）

> 完了済み plan md は知見を `kb-*.md` へ移管して都度削除する（2026-12-19・12-20 バッチ実施、
> 原本は git 履歴）。

## 進捗サマリ

| フェーズ | 詳細 | 状態 |
|---|---|---|
| M0 足場（リポジトリ + KonpeToolsCore + メニューバー skeleton） | kb-xcodeproj | ✅（2026-12-17 ユーザー実機確認 OK。ビルド / swift test / メニューバー表示と終了すべて通過。`-target` 不可で scheme 必須になった件は kb-xcodeproj） |
| M1 クリップボード: 履歴記録（`HistoryStore` + changeCount ポーリング） | kb-clipboard | ✅（2026-12-17 ユーザー実機確認 OK。コピー→記録・件数表示・重複スキップ・シークレット非記録すべて通過） |
| M2 クリップボード: ⌘⌥V 履歴パネルとペースト戻し（HotKeyCenter / HistoryPanel / PasteEngine） | kb-clipboard / kb-crash-triage | ✅（2026-12-17 ユーザー実機確認 OK。⌘⌥V 開閉・数字選択→⌘V・LRU 順序（B,A,C）確認。既定キー ⌘⇧V→⌘⌥V はユーザー希望。初回押下 IUO クラッシュ修正済） |
| M3 設定（ショートカット変更・LaunchAgent 常駐化・件数上限） | kb-launchagent / kb-hotkey-recorder | ✅（2026-12-17 ユーザー実機確認 OK。件数即反映・ショートカット変更/ロールバック・ログイン時起動・二重起動防止。下限クランプと外クリック閉じは実機指摘の修正） |
| M4 仕上げ（正式署名・初回権限誘導・⌘V 自動送出・常駐実測） | kb-signing-tcc / kb-clipboard / kb-residency | ✅（2026-12-19 ユーザー実機確認 OK。正式署名 TeamID=5VYPKFVQYU。⌘V 自動送出が動くことを確認） |
| R1 Release ビルドと他所の Mac へ配布 | kb-signing-tcc | ✅（2026-12-19 ユーザー実機確認 OK。zip 解凍後も署名保住。未公証なので配布経路は quarantine の付かない AirDrop/scp 限定） |
| M5 ウィンドウタイル（半分・4 隅・最大化・画面間・ドラッグで浮元へ） | kb-window-tiling / DESIGN D-13 | ✅（2026-12-19 ユーザー実機確認 OK。方向・一発適用・最大化↔復元・ドラッグ中即時復帰まで。ドラッグ復帰は実機 3 報で「即時」に改良。フルスクリーン no-op は安全側で明示未確認） |
| iPad キーボード拡張シェル（当機械スコープ外。D-7 の境界確保のみ） | 未作成 | ⬜ |
| M6 設定画面タブ化・タイルショートカット変更可能化 | kb-hotkey-recorder | ✅（2026-12-19 ユーザー実機確認 OK。タブ 2 枚・9 キー変更可・既定戻し・衝突ロールバック・再起動維持。録音中はグローバルホットキー退避。? 表示/レイアウト指摘は修正済） |
| R2 PR ラベル採番・pbxproj 自動 bump・zip 添付手順（D-14） | `doc/plan-r2-pr-labels-versioning.md` / kb-release-drafter | 🚧（GitHub 側実測緑: ラベル自動付与・check・bump commit・ドラフト v0.1.1 まで確認。残は Publish→ビルド→zip 添付のクローズ。ユーザー判断でリファクタリング後の v0.1.1 出時に実施） |
| R3 ソース重複の調査と解消（duplicate-code-cleanup） | kb-refactoring | ✅（2026-12-19 ユーザー実機確認 OK。一覧表 14 件中 11 件（#1〜3・5〜12）を修正、#4・13・14 は対象外指定。1 番号 1 コミット・各コミット build-check 緑・swift test 22 件緑。実機: メニュー・履歴パネル・録音・タイル変更/既定戻しまで確認） |
| R4 UI・コメント・doc の日本語修正（language-rules-jp） | kb-text-lang | ✅（2026-12-19 ユーザー確認 OK。混入をコード側 12 箇所・doc 側 7 箇所修正、再スキャン 0 件・検証緑。UI 文字列の変更はゼロ） |
| M7 タイル 1/3・2/3 とメニューバー グラフィカルタイルサブメニュー | D-15 / kb-menu-icons / kb-settings-ui / kb-window-tiling / kb-hotkey-recorder | ✅（2026-12-19 ユーザー実機確認 OK。1/3・2/3 の 5 タイル（既定キーなし）、メニュー最上位＋「その他…」の間取りミニ図、設定ヘルプタブ、タイルタブの GridView ぞろえ・スクロールバー常時表示まで。アイコン空白の真因は macOS 27 SDK の既定隠し＝kb-menu-icons） |
| M8 半分タイルの画面間巡回（⌘←/→ 連打でメイン右→サブ左/右→メイン左と周回） | kb-window-tiling | ✅（2026-12-19 ユーザー実機確認 OK。周回・逆行・巡回外フォールバック・⌃⌥⇧←/→ 削除（代替）・巡回後のドラッグ浮元復帰まで通過） |
| M9 タイル後クリックだけで浮元サイズへ戻る誤発火の修正 | kb-window-tiling | ✅（2026-12-20 ユーザー実機確認 OK。ドラッグ復帰の実測遷移（変位 171/495/265pt で確定→set→復帰完了・即時）と無操作 10s の誤発火なしを確認。真因 3 件はいずれも基準を実測着地値に変える収束 — 系譜は kb-window-tiling） |
| M10 ドラッグ時浮元サイズ復帰のオンオフチェックボックス（設定ウィンドウ） | kb-window-tiling | ✅（2026-12-20 ユーザー実機確認 OK。タイルタブ下部チェック・既定 ON。実測で off=アームしない/on=復帰、切り替え即反映を確認） |
| M11 ヘルプ タブのデバッグログスイッチ（diag.log） | `doc/plan-debug-log-toggle.md` / kb-window-tiling | 🚧（DiagLog を恒久化。ON 時だけ `~/Library/Application Support/KonpeTools/diag.log` に追記・既定 OFF。build-check 緑・swift test 緑。ユーザー実機確認待ち） |
| M12 バッテリー稼働時間メニューバー表示（設定タブ「メニューバー表示」→「バッテリー残量」） | kb-battery-menubar | ✅（2026-12-20 ユーザー実機確認 OK。表示・トグル・充電予測・電池マーク内 %・枠/バー一体化・縁の太さまで実機往復で確定。開発機はバッテリー無しのため確認は MacBook 実機基準。IOPS が空/通知不達・TimeRemaining 強気は kb-battery-menubar） |
| M13 バッテリーメニューバークリックメニュー（最大容量 %・充電中ワット数） | `doc/plan-battery-menu-info.md` / kb-battery-menubar | ✅（2026-12-20 ユーザー実機確認 OK。メニュー表示・最大容量がシステム情報と一致（system_profiler 直接取得）・充電 W 表示まで。87% vs 92% の切り分けと方針切替の経緯は kb-battery-menubar。残課題の ⚡ ラグは M14） |
| M14 充電中 ⚡ の表示ラグ改善（ポーリング 0.5s 化 + 無変化時の再描画ガード） | `doc/plan-battery-menu-info.md`（追記）/ kb-battery-menubar | ✅（2026-12-20 ユーザー実機確認 OK。その後の実機運用で「間隔はもう少し長くできる」との要望により 1s へ緩和（ラグ ≤1s・ウェイクアップ半減）。無変化時再描画ガードは維持） |
| M15 接続直後に ⚡ が出ない谷間の修正（AC 接続・満タン未満で ⚡） | `doc/plan-battery-menu-info.md`（追記 3）/ kb-battery-menubar | ✅（2026-12-20 ユーザー実機確認 OK。接続直後の谷間に ⚡ が出ることを確認） |
| R5 常駐負荷実測の更新（v0.3.0・`scripts/measure-load.sh` 追加） | `doc/plan-measure-load.md` / kb-residency | ✅（2026-12-20 ユーザー実測 OK。Release 0.3.0 全モジュール ON: CPU アイドル avg 0.03%/max 0.85%、コピー流入 avg 0.35%/max 0.97%、Footprint 12MB・RSS 44〜45MB 横ばい。コピー位はユーザーが GUI ターミナルで `measure-load.sh --copy` 実行。pbcopy 不達の落とし穴は kb-residency） |
| R6 自己アップデート（GitHub Release zip 感知 → 署名検証 → 差し替え → 再起動） | `doc/plan-self-update.md` / feasibility-self-update | ✅（2026-12-21 ユーザー実機確認 OK「とてもよい」。①メニュー手動確認で「最新です」②`MARKETING_VERSION=0.3.0` 装いビルドで v0.4.0 への更新フル経路 — 検出→確認→ダウンロード→検証→mv 差し替え→再起動、TCC 権限維持を実測。swift test 51 緑・build-check 緑） |
| M16 クリップボード履歴パネルの操作性向上（^J/^K 移動・検索欄・ホバー全文） | kb-clipboard | ✅（2026-12-23 ユーザー実機確認 OK。検索絞り込み・日本語変換確定 Enter の素通し・^J^K/矢印移動・ホバー全文まで実機往復で確定。フェード付き自作プレビューは作ってユーザー判断でツールチップへ戻し。検索欄・IME・プレビューの知見は kb-clipboard） |
| M17 タイル直後の自己収束移動をドラッグと誤認する誤復帰の修正（下 1/4 の縦が大きい） | kb-window-tiling | ✅（2026-12-21 ユーザー実機確認 OK。下 1/4 直貼り・上経由・半分・最大化↔復元・ドラッグ浮元復帰すべて正常。真因: 自己セットの収束引き戻しを変位ゲートがドラッグ誤認。系譜は kb-window-tiling。旧番号 M16 は 12-21 の R6 コミットでタスク行ごと誤削除して孤立していたため M17 に採番し直し） |
| M18 サイズ制約窓（Settings 等）の半分タイル巡回が画面を跨がない修正 | kb-window-tiling | ✅（2026-12-23 ユーザー実機確認 OK。Settings で ⌘→ 連打の画面跨ぎ周回が回り、連打時ちらつき（真因: 読み戻しリトライ旧連鎖の前タイル引き戻し）の解消まで確認。真因 2 件と教訓は kb-window-tiling） |
| M19 ⌘↑ 最大化復元が別ディスプレイへ窓をテレポートする修正 | kb-window-tiling | ✅（2026-12-24 ユーザー実機確認 OK。⌘↑ 再押下で最大化のまま留まる・画面テレポート無し・ドラッグ浮元復帰の回帰を確認。最終形は ⌘↑＝現在画面の最大化の冪等適用（復元経路廃止・ユーザー指定）。真因と系譜の詳細: kb-window-tiling） |
| M20 LT-System 移植 A: リポジトリ同居（フロントソース移植・成果物コミット・検査と知見の移管） | `doc/plan-lt-port.md` / D-16 | ✅（2026-12-22 ユーザー実機確認 OK。Debug .app の `Contents/Resources/PresentationWeb/` に 3 個が構造保持で入り、コミット済み成果物とハッシュ一致を実測。自動検証: bun build 3 個緑・build-check 緑・swift test 緑・`scripts/lt-check` を bun サーバに向けて流し check-api 176/0・check-start 50/skip1/0・kb-presentation.md 作成。旧番号 M16 は 12-24 合流で main 側 M16（クリップボード履歴パネル）と衝突のため M19、12-25 合流で main 側 M19（⌘↑ 最大化修正）と衝突のため M20 へ再採番し直し） |
| R7 feature/lt-port マルチレビュー指摘の対処（Blocker1+Major10・1 指摘 1 コミット） | `doc/plan-lt-review-fixes.md` / kb-presentation §13 | 🚧（#1〜#11 の修正**すべてコミット済み**・1 指摘 1 コミット。自動検証: `swift test` **123/0**・build-check 緑・check-api **180/0**（不正 Content-Length の回帰検査 4 本込み）・check-start **49/0**・check-web-artifact 差分ゼロ・check-interop は当機械に LT-System 無しで preflight exit 2（正直スキップ）。**ユーザー実機確認待ち**: メニュー停止のフリーズ解消 / bind 失敗時のアラート / funnel 閉じ損ないの警告と証跡保持。Minor/Nit は対象外（レビュー結果に保留）。**実機確認で新バグ判明 → R8 へ切り出し**（bind 失敗以後の起動不可）） |
| R8 bind 失敗が 1 回あると以後の起動が silent no-op になる問題（bind 失敗の同期化） | `doc/plan-lt-bind-race.md` / kb-presentation §14 | 🚧（実機フィードバック「ポート競合→相手を殺しても起動失敗が続く」を**再現確定**: NWListener の `.failed` が `onListenFailure` 代入前に発火して握りつぶされ、死んだ srv が running のまま残留。対処 = 初回状態イベントを待って bind 失敗を `start()` の同期 throw に変える + callback 代入順序修正。自動検証済（2026-12-22）: swift test **123/0**・build-check 緑・check-start **52/0**（回帰 3 項目追加: 競合→exit(1)→競合解消→再投入 OK）・check-api **180/0**・GUI 手順再現 harness で「占有中 start=即エラー文 / 競合消滅後 start=ready・HTTP 疎通」実測。**ユーザー実機確認待ち**: メニューでポート競合→相手終了→もう一度起動、で復活すること） |
| M21 プレゼンツールサーバ実装と同居統合（P23 の KonpeTools マッピング・LTCore→API→ライフサイクル→UI 統合→実働切替） | `doc/plan-presentation-server.md` / D-17 / D-18 / D-19 / LT-System `plan-swift-menubar.md`（P23） | ✅（2026-12-22 ユーザー実機確認 OK。**P-F も完了扱いとするユーザー判断**。P-A 済・QR extent 実測 PASS。P-B LTCore 済: `swift test` 113 個 0 失敗・autosave golden が TS と byte 一致（`kb-presentation.md` §7 §8）。P-C 済（自動検証・2026-12-22）: `--lt-serve` に `check-api.sh` **176/0 緑**（QR は Vision 復号 `check-qr-decode.swift`）。P-D 済（自動検証・2026-12-22）: ライフサイクル一式（base 自動解決/funnel/電源警告/autosave/resume/終了 1 経路/--open）で `check-start.ts` **49/0 緑** + 新 `check-interop.sh` **29/0 緑**（TS⇄Swift の autosave 往復・export form）。ターミナル QR は撤退（D-19）。P-E 済（自動検証・2026-12-22）: メニュー「プレゼンツール…」トグル + 設定タブ + localhost 自動 open + `THIRD-PARTY-NOTICES.md` 同梱（`PresentationRuntime`/`PresentationModule`。`check-browser.ts` を Swift 対象へ移植）。P-E 実機フィードバック 5 件対応済（funnel 非同期化・終了フック・autosave 撤退 D-20・メニュー短文化 + 起動ダイアログ化・コピペ修正。`kb-presentation.md` §10・再実機確認 OK）。ツールチェーンの罠は `kb-swift64.md`、往復検査の罠は `kb-presentation.md` §9。**実環境 funnel 全循環 green + 検査台本の機械依存修正済（2026-12-22・自動検証）**: serve 設定空 + tailscale GUI 1.106.7 の実機で実 funnel 開閉・public 疎通・SSE 初フレームまで実測。check-start 49/0（設定 UserDefaults を argument domain で隔離）・check-api 176/0・check-browser 24/0（trusted クリック化）。詳細 `kb-presentation.md` §12。残実測: 初回 listen のファイアウォール/ローカルネットワーク許可・実 funnel 30 分 SSE・App Nap・メニュー GUI 操作。次: P-F 実働切替。旧番号 M17 は 12-24 合流で main 側 M17（タイル誤認修正）と衝突のため M20、12-25 合流で LT 移植の M20 繰り上げに伴い M21 へ再採番し直し） |
| M22 Kotlin/Native 再構築（サブエージェント 3 体並列・macosArm64 単一ターゲット） | `doc/plan-kotlin-native-migration.md` / `doc/kb-kotlin-native.md` / feasibility-kotlin-native | 🚧（**P0 足場完了・自動検証 2026-12-25**: `scripts/kn-build.sh` 緑・stub 3 モジュール link 通る（posix/Foundation interop 含む）・`core/api` 契約スタブコンパイル可・kotlin.test スモーク 4 緑。kotlin 2.4.21 / gradle 9.8.2 / entryPoint は `Executable.entryPoint`（kb-kotlin-native）。P1 3 体並列進行中。**A 受入済（2026-12-25 司会レビュー）**: `:core:macosArm64Test` **124/0 緑**（swift 実測も 124・plan の 123 は試算数字）。司会契約裁定: `PresentationJSON.intValue` を `Long?` へ読み替え・core macosArm64Main の internal OS プリミティブ穴（HOME/posix IO/CSPRNG）承認。**B 受入済（同）**: ④ HTTP・③ IOPS は司会再実行で緑（curl 200・リーク検査 -144KB 増分なし）、① ホットキーは登録成功まで自動・発火ログは実機待ち、② AX は -25211（権限待ち）で API 経路まで緑。自作 cinterop は Carbon 1 個だけ（AX/IOKit は同梱 platform・kb-kotlin-native §7）。**C 受入済（同）**: `:ui:build` 緑・`--selftest` PASS・`kn-bundle.sh Debug adhoc`→GUI 窓表示→`terminate:` まで司会が 1 周再実測（bundle ID は demo 専用で本番 TCC 非干渉）。**P1 3 体受入完了**。→ **実機反馈ラウンド 2 修正済（2026-12-26・再確認待ち）**: B① ホットキーは NSApplication(.accessory) 経由に修正（純 CFRunLoop ではイベント投递されなかった・既定 30s 化）、B② `--prompt`（macOS 27 は＋ボタン廃止・アプリ側要求で一覧にエントリが出る方式）+ `demo-ax.sh --grant-help`、C 設定窓は GridView 全行 4 列統一+tab 内アンカーで崩れ解消、mojibake（⌥⌘U→「で発U」）は表示シンボルを `\uXXXX` 定数化+strcheck 常設検査。潜伏バグ訂正: `CFDictionaryRef as? NSDictionary` は常に null（kb §7 訂正）。再確認項目: **P1 実機項目すべてユーザー実機 OK（2026-12-26・オールグリーン）**✅ = ホットキー発火 / AX 許可（27.3 の「システムとアプリ保護のオーバーライド」で許可 → trusted=true + TextEdit フォーカス窓座標取得 + leakcheck PASS。**K/N 産 .app で TCC 取得可 = P3 前提証明済み**）/ 設定窓タブ見出し完全表示 + mojibake 解消。**→ P1 クローズ。P2 結合進行中（2026-12-26）**: 司会足場 :shell 緑 + R1 3 体受入済（A=--lt-serve 骨格・Swift golden byte 一致・core テスト **170/0** / B=bind facade 4 種・27.3 ターゲット単位 AX は自作 .def で可 / C=ui components 部品化 + SettingsModule 実 plist 結線）。司会結線で konpeShell 常駐 GUI 緑（メニュー+ホットキー+設定/履歴窓+バッテリー・selftest 8 項目 PASS）+ **クリップボード記録結線**（.app open 起動で changeCount 369→370・記録/自書き込みループ防止 実測 PASS。開発シェルは NSPasteboard が空セッションなので .app 必須 — kb §7）。C ラウンド2/3/4 で履歴窓を Swift 正のオーバーレイ形状（borderless nonactivating NSPanel・hudWindow ガラス）+ 検索欄 M16（開いて打鍵で絞り込み・数字 1-9・表示配列基準）に修正・選択→貼り出し結線済（onSelect→selectAndSend+⌘V 小遅延 150ms・`0b70761`）。B ラウンド2 で AX タイル（AxWindowHandle 書き込み・位置→サイズ順・二プロセス検証・**自己照射は 27.3 で SIGTRAP の陷阱実測**）コミット済（`c066f2b`・write 実測は KonpeTilingDemo のオーバーライド許可待ち）。**プレゼン R2 自動検証済（2026-12-26・A・司会再実測）**: POST 書き込み系一式（comments/questions/subtitle/topics CRUD/onair/control/theme/idle-note/to-topic/export/share）+QR SVG（CIQRCodeGenerator・expect/actual）+gzip（platform.zlib・Swift と同じ「膨らむなら無圧縮」）を移植。core テスト **211/0**、バンドル kexe の `--lt-serve` へ `check-api.sh` **180/0**、QR は Vision 復号 yes（上映/司会両口）、SIGTERM autosave 実測。**ユーザー実機 OK（2026-12-26）✅**: 履歴窓オーバーレイ+検索欄（開いて打鍵で絞り込み/該当なし/番号）、選択→貼り出し（Enter/ダブルクリックで閉じて載る）、ログイン時起動 ON→OFF（demo plist 実体化・本番 ID 非接触）の 1〜3 すべて。司会結線ラウンドでタイル 7 キー常駐登録 + autostart 実体化（selftest **10 項目** PASS・`a933eb7`）。**実機追加 OK（2026-12-26・ユーザー）✅**: ⌥⌘V からの貼り出し**自動 ⌘V 送出が実動作**（オーバーライド許可済環境）・**タイルショートカットで窓が実際に動く**（⌘←→↑・4 隅 = K/N 産 .app の AX **書き込み**実証。読み + .app で TCC 取得に続き P3 前提が書き込み側も証明。demo-tile.sh の二プロセス GREEN は KonpeTilingDemo 側許可待ちだが実機確認が代替済み）。C R5/R6 受入済（`3212453`/`2e899cf`）: 選択行の文字色反転（backgroundStyle を runtime 口で・Kotlin override は final で不可）+ resignKey で閉じる（観察者 strong 保持・冪等 orderOut）。gui-selftest `historyCellEmphasis`/`historyResignKey` 緑。**プレゼン R3 起動系 自動検証済（2026-12-26・A）**: `--funnel`（`funnel --bg` 起動・成功判定 exit0+URL 実在・旧 `--reset` へ文言フォールバック・開けなくても落とさない・終了時 reset と証跡 plist `presentationFunnelAttempted` を閉じた確認時のみ解放）+ 電源警告（pmset -g batt・AC 時無言）+ `--open`（司会 URL を localhost で開く・`--no-open` 優先）を移植。**本物 tailscale 実行 0 回**（この機械は tailscale serve 本番稼働中のため funnel 検証は sandbox PATH の偽バイナリ + `command -v` アサートで構造化・ガードは kb-kotlin-native §9）。core テスト **232/0**、check-api **180/0 回帰維持**、スタブ実走: `funnel --bg <port>`→「開いています」banner（参加者 URL が funnel ドメイン・`//p/` ゼロ）→SIGTERM で `funnel reset`→「funnel を閉じた」→証跡 1→0、失敗回は ENOENT 警告＋LAN IP 継続＋終了時「⚠ funnel を閉じられません」。B R3 受入済（`21ed1fd`）: Updater（dry-run 既定・本番名常時拒否・フェイク実スワップ 0.9.0→0.9.1 実測 21/0+12/0・**本番書き換え経路を作らない設計決定**=当面 Swift Updater 続投）。C R7 受入済（`a29eda1`）: MenuSubmenu/矢印 keyEquivalent(U+F702〜)/ライブ行自動 hidden（**macOS 27 の preferredImageVisibility は K/N 結線不能と実測確定**・アイコン非表示は正常）。司会結線（selftest **11 項目** PASS・open 実測）: メニューにタイル最上位 5（1/3・2/3）+「その他…」submenu 7（⌘キー表示・Swift D-15 構成）+ Updater Timer（10s+1 日・dev 版数は fetch 前 no-op）。新バンドルで check-api **180/0 再回帰**・clip-selftest PASS・SIGTERM autosave・**serve drift OK**（funnel 無傷）。**メニュー/履歴窓 R2 実機確認 ユーザー OK（2026-12-26）✅**: タイル最上位 5+「その他…」submenu 表示・クリックスワップ・選択行反転・外クリック閉じ・バッテリー行自動 hidden。**ただし① submenu の矢印 keyEquivalent 表示が誤り**（矢印以外の右/上が「F1」「▶」→ C の ArrowKeys マッピング bug。正: up=F700/down=F701/left=F702/right=F703・C の表は F702〜F705 で 1 ズレ。← だけ正しかった）→ 修正中。**② メニューアイコン（Swift の間取りミニ図/SF Symbol）は未移植 = 想定どおり**（macOS 27 の preferredImageVisibility が K/N 2.4.21 で結線不能の実測確定済み・MenuKit §16）。残: check-start 52 本/measure-load の向け替え・ドラッグ復帰 R4・実機確認（**再ビルドで ad-hoc 署名が変わったためタイル/⌘V 送出の再許可が必要かも**） |

> ✅ への更新はユーザーの実機確認 OK を受けてから行う（progress-flow / agents.md 実装フロー）。
> 新しいフェーズは着手前に `doc/plan-*.md` を作り、この表の「詳細」列に plan を張る
> （完了後、知見を kb-*.md へ移管して plan は削除してよい — plan-docs-cleanup）。
