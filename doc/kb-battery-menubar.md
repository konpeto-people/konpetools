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
- 更新は IOPS 通知 **+ 60s フォールバックポーリング**（`AppSettings.defaultBatteryPollInterval`。
  通知が飛ぶ環境で確認できたら外してよい — `ponytail:` コメントあり）。
- `TimeRemaining` は 0 / -1 を「不明」としてパーセント代替に回す。

## 雑記

- Intel の `CurrentCapacity` は mAh・Apple Silicon は %（`MaxCapacity=100`）。
  割算式にしておけば両方でパーセントになる。
- SF Symbols `battery.0/25/50/75/100/100.bolt` は macOS 27 SDK でも解決確認ずみ。
