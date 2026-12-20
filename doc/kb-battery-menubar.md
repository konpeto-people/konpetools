# kb: バッテリー情報取得（メニューバー表示）

出典タスク: M12（`doc/plan-battery-menubar.md`）

## 実測（開発機 Mac17,14・バッテリー無し・2026-12-20）

- `AppleSmartBattery` ノードはデスクトップ相当機にも**存在する**（`BatteryInstalled = No`、
  `CurrentCapacity/MaxCapacity/TimeRemaining = 0`）。ノードの有無だけではバッテリー有無を
  判定できない。**`BatteryInstalled` を見る**。
- 旧電源 API `IOPSCopyPowerSourcesList` は**空配列**（sources: 0）。クラッシュはしない。

## ユーザー実報（バッテリー搭載 MacBook・2026-12-20）

- IOPS 一本（通知 + internal 電源検索）の実装では**何も表示されなかった**。
- 推定原因: Apple Silicon では旧電源 API のリストが空 / 通知が飛ぶ保証がない
  （コミュニティでも同種の問題が報告されるパターン）。

## 対処（M12 改修）

- 読み取りを**二段構え**にした（`BatteryCenter.read()`）:
  1. IOPS（internal 電源 `__PSInternalPowerSource`）
  2. 無ければ `AppleSmartBattery` IORegistry 直接読み（`BatteryInstalled` / `IsCharging` /
     `ExternalConnected` / `CurrentCapacity`÷`MaxCapacity` / `TimeRemaining`）
- 更新は IOPS 通知 **+ 60s フォールバックポーリング**（`AppSettings.defaultBatteryPollInterval`）。
  - **60s は遅かった**（2026-12-20 実測: 充電開始のシステム音から ⚡ まで最大 1 分）。
    Apple Silicon では IOPS 通知が実質飛ばないと見てフォールバックを **5s** に短縮。
    IORegistry 辞書 1 件の読み取りなので常駐コストは無視できる（クリップボード 0.5s より安い）。
- `TimeRemaining` は 0 / -1 を「不明」としてパーセント代替に回す。

## 雑記

- Intel の `CurrentCapacity` は mAh・Apple Silicon は %（`MaxCapacity=100`）。
  割算式にしておけば両方でパーセントになる。
- SF Symbols `battery.0/25/50/75/100/100.bolt` は macOS 27 SDK でも解決確認ずみ。
  ただし **数字を焼いた電池マークは SF に存在しない**ため、メニューバーの
  パーセント表示は自作 template 画像（`BatteryCenter.icon(percent:)`・drawingHandler 方式）。
- 充電完了予測: IOPS 側は `TimeToFull`（分）。IORegistry 側は `AvgTimeToFull` だが
  **単位・妥当性が機種でブレるため 1...360 分を超えたら不明扱い**にしている。
  充電開始直後はどちらも未計算のことが多く、その間は `充電中` だけ見える（仕様）。

## 残り時間のズレ（実測 2026-12-20・バッテリー搭載 MacBook）

- 同じ瞬間で **うち 4:53 / `pmset -g batt` 3:47**（約 66 分、素の `TimeRemaining` が強気）。
- 対処: `IOPSGetTimeRemainingEstimate()`（システム統一推定・分。開発機 AC で -2 確認）を
  バッテリー駆動中は優先。unknown（負値）の時だけ素の `TimeRemaining` にフォールバック。
- **まだ素値にフォールバックしているなら**（Apple Silicon で unknown の可能性）、次は
  `Amperage`（AS では負値が 2 の補数の癖あり）×残容量からの自前計算を検討すること。
