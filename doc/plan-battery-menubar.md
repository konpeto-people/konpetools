# M12 バッテリー稼働時間メニューバー表示（plan）

## 目的

- メニューバーにバッテリーの**稼働時間**（残り使用可能時間）を常時表示する
  （サブステータスアイテム 1 個。バッテリーアイコン + `2:05` 形式の残り時間）。
- KonpeTools のメニューに「**メニューバー表示**」チェック項目を作り、
  そこで表示/非表示をトグルする（変更即保存・UserDefaults 記憶）。

## 前提の実機状況（2026-12-20 開発機）

- `hw.model = Mac17,14` / `AppleSmartBattery: BatteryInstalled = No` /
  `IOPSCopyPowerSourcesList` が **空**（= この機械にはバッテリーがない）。
- 「バッテリーなし → 常に非表示」が表示ルールに入る。開発機では表示を確認できない
  （バッテリー実装機での実機確認が必要）。

## 手順

1. **Core（純ロジック・テスト可能）**: `BatteryDisplay.swift` 新設。
   `(hasBattery, isOnBattery, isCharging, percent, remainingMinutes)` を受けて
   「表示テキスト + バッテリー残量レベル」を返す純関数。バッテリーなしは nil（非表示）。
   表示規則:
   - 充電中 → `充電中`
   - バッテリー駆動で残り時間不明 → `87%`（パーセント代替）
   - バッテリー駆動で残り時間あり → `2:05`（h:mm。30 分 → `0:30`）
   - AC 接続・非充電 → `100%`（実質満充電）
   - 残量レベル（アイコン段階）は 5 段階。しきい値は SF Symbols の段階描画に寄せた概算。
2. **AppSettings**: `batteryMenuBarEnabled`（既定 true）追加。キーと既定値は集約場所に。
3. **シェル**: `BatteryCenter.swift` 新設（`Utility` 実装・id `battery-menubar`）。
   - `IOPSCopyPowerSourcesInfo` / `IOPSGetPowerSourceDescription` で internal 電源を
     読む（`TimeRemaining` 分・`CurrentCapacity/MaxCapacity`・`IsCharging`・`PowerSourceState`）。
   - 更新は `IOPSNotificationCreateRunLoopSource` の**イベント駆動**（ポーリングしない）。
     プラグ/チャージ/分刻みの推定更新で飛ぶ。起動時にも 1 回読む。
   - サブ NSStatusItem（variableLength）に template 画像（SF Symbols `battery.*`）+
     テキストを出す。バッテリーなし／設定 OFF なら `isVisible = false`。
4. **AppDelegate**: モジュール登録（`utilities` 追加）+ メニューに「メニューバー表示」
   チェック項目（即トグル・`menuNeedsUpdate` で状態同期）。
5. コアテスト `BatteryDisplayTests` 追加 → `swift test` / build-check 緑。

## 完了条件

- `swift test --package-path Core` 緑（表示規則の分岐をテーブルテストで押さえる）
- build-check 緑
- 実機（バッテリー搭載機）: メニューバーにアイコン+残り時間。AC で `充電中`/`100%`、
  バッテリー駆動で `h:mm`。メニュー「メニューバー表示」OFF でアイテム消え、
  再起動後も状態が維持される。開発機（バッテリーなし）では何も出ないこと。

## リスク

- **TimeRemaining が -1（未計算）の機ことがある** → パーセント代替で対処済み。
- **IOPS は 10.10 で deprecated 扱い**（ヘッダに deprecated 指定はなく動作する）。
  廃止されたら AppleSmartBattery IORegistry 直接読み（AvgTimeToEmpty 等）へ移行。
- **通知が来ず表示が古くなる可能性** → そのとき 60s タイマー併設（いまは作らない）。
- 開発機にバッテリーがなく実機確認はユーザーのバッテリー搭載機頼み。

## 追記（2026-12-20 ユーザー実機フィードバック）

1. **バッテリー搭載 MacBook で何も出ない**（トグル ON でも表示なし）。
   原因（推定・kb-battery-menubar）: Apple Silicon では旧電源 API
   （`IOPSCopyPowerSourcesList`）が空 / 通知が飛ぶ保証がない。
   → **AppleSmartBattery IORegistry 直接読みの二段フォールバック**と
   **60s フォールバックポーリング**を追加（予定していたリスクが早期に顕在化した）。
2. **UI 変更（ユーザー指示）**: ステータスメニューの「メニューバー表示」項目は廃し、
   設定ウィンドウにタブ「**メニューバー表示**」を新設、その中のチェックボックス
   「**バッテリー残量**」でオンオフする。
3. **実機確認（2026-12-20）**: バッテリー搭載 MacBook で表示 OK。ただし
   - 設定ウィンドウの横幅が狭く 4 タブがタブとして読めない → **幅を広げる**
   - **充電中は充電完了予測を出す**（IOPS `TimeToFull` / AppleSmartBattery
     `AvgTimeToFull`。単位・妥当性は実機確認前提、不明なら従来どおり `充電中`）
   - **電池マークの中にパーセントを描く**（数字入りバッテリーは SF Symbols に
     無いので自作 template 画像。tileDiagram の drawingHandler 前例どおり）。
     パーセントはアイコンが担うため、テキスト側は残り時間 / `充電中 h:mm` のみに
     なる（AC 時はテキストなし・アイコンのみ）。
4. **実機フィードバック第 3 弾（2026-12-20）**:
   - 初版アイコン（16pt 台・8pt の枠）は「数字が全く読めない」→ 枠 26×15・数字 太字
     10-11pt（34×20 キャンバス）に作り直し。
   - **残り時間が `pmset -g batt` と約 1 時間ズレた**（うち 4:53 / pmset 3:47）。
     registry/IOPS の素の `TimeRemaining` は強気側の値。システム統一推定
     `IOPSGetTimeRemainingEstimate()`（分。負値=不明）を優先し、素値は不明時のみ使用。
     ※ この統一推定が Apple Silicon で unknown を返す場合は従来どおり素値にフォールバック
       （ズレが残るなら次は Amperage×容量からの計算か — kb-battery-menubar）。
5. **実機フィードバック第 4 弾（2026-12-20）**: 数字は読めるようになったが薄塗りバーが
   見えない → 公式風に見えるた目を寄せる（枠=太い濃線・内側左から**濃い塗り**で残量、
   余白は空／塗り端は角丸）。数字は一回り大きい字形で背景を抜くハローを敷いてから描き、
   濃い塗りの上でも読ませる。
 6. **第 5 弾（2026-12-20）**: 枠線とバーの間の隙間 → バーを枠線ストロークの半分下まで
    伸ばし、**バーを先に塗って枠線を後からなぞる**順にして境目を一体化。
 7. **第 6・7 弾（2026-12-20）**: 数字のハロー縁を太く（+3→+5）。充電中はテキストを
    完了予測 `1:20` のみに（未推定ならテキストなし）し、**充電状態なら常に ⚡** を
    電池マーク左に描く（SF `bolt.fill`。状態バッジなので推定有無に関係ない）。
 8. **第 8 弾（2026-12-20・最終）**:
    - 充電開始音から ⚡ まで最大 1 分遅れた（IOPS 通知不達で 60s ポー頼み）→
      フォールバックポーリングを **5s** に（`defaultBatteryPollInterval`）。
    - 濃色バー+ハロー版は「数字が見づらい」との最終指摘 → **薄塗りバー＋素描き数字**
      （第 4 弾以前の見た目）に戻す。バーの視認性は数字優先で弃てる判断。⚡ は維持。
