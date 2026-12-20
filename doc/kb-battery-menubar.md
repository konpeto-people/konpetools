# kb: バッテリー情報取得（メニューバー表示）

出典タスク: M12（plan は知見移管済み・削除、原本は git 履歴）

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

- メニューバーアイコンの**ピクセル単位の背景追従**（本家風「濃い背景では白・薄い背景では黒」）は
  サードパーティには不可能: AppKit に NSImage のブレンドモード API は**存在しない**
  （27.3 SDK ヘッダ grep で確認。`NSVisualEffectBlendingMode` は自ウィンドウ内 material 用のみ）。
  本家見かけの正体は「メニューバー material が読むのに十分な地色を作る + template の明暗自動反転」。
  自作アイコンは template + 抜き描画で十分同じ構造になる（2026-12-20 実験で放棄）
- 自作バッテリーアイコンへの数字重畳: **濃色バー + 数字ハロー（背景抜き）版は実機で
  「数字が見づらい」**。薄塗りバー（最終 alpha 0.45・枠線ストローク半分下まで伸ばして
  先塗り→枠線後なぞりで余白なし）+ 素描き数字が最終採用（2026-12-20 実機往復）
- 充電バッジ ⚡（SF `bolt.fill`）は**完了推定の有無に関わらず充電状態なら常に描画**
  （ユーザー指示 2026-12-20。推定待ちで ⚡ を出さない設計に「整理」しないこと）。
  テキストは推定 `h:mm` のみで「充電中」接頭辞は付けない（同上）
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
  → M13 で `Amperage` 実利用化。`NSNumber.uint64Value` を `Int(truncatingIfNeeded:)` で
  そのままのビットパターンで符号付きへ戻して abs 使用（`as? Int` は桁あふれ nil。
  `Int(bitPattern:)` は NSNumber 由来 UInt64 と no exact match で通らなかった・2026-12-20）

## 最大容量（健康度）と充電ワット数のキー（M13・2026-12-20 ネット調査。開発機バッテリー無しで未実測）

- macOS 設定の「最大容量」は **`NominalChargeCapacity ÷ DesignCapacity`** の丸めに一致するという
  実測報告が複数（M4 Pro / macOS 26 ほか）。`AppleRawMaxCapacity` は未平滑で数 % 低め。
  フォールバック順 Nominal → AppleRawMax → FullCharge
- **`MaxCapacity` は Apple Silicon では常時 100 の正規化値**で健康度ではない。残量割算では
  使えるが健康度の分子に使うと 1% 台になる事故の公開報告あり（Stats）。使わない
- **容量キーの位置が OS/機種で引っ越し回る**: 旧 top-level → `BatteryData` 辞書内 →
  macOS 27 では `BatteryData` が配下 `AppleSmartBatteryPack` ノードへ（Stats / osquery の
  修正 issue と同報告）。`registryProps` で 2 サービス引き、top-level → BatteryData の順に探す
- 充電 power = `Voltage`(mV) × `Amperage`(mA) / 1e6。Core 側で 0.05〜250 W 以外の非常識値は
  行を出さない

## Apple の「最大容量」は IOKit の割り算で再現できない（M13 実機実測・2026-12-20・MacBook Air bq40z651）

- 同一機同時刻: `NominalChargeCapacity 3961 / DesignCapacity 4563` = **86.8% → 87%**、
  `AppleRawMaxCapacity = FullChargeCapacity = 3834` → 84.0%、**システム情報の「最大容量」は 92%**。
  どの分子/分母の組合せでも 92% にならず、このゲージには `FccComp1/FccComp2` も存在しない
  → Apple の表示値は**公開フィールド外の内部平滑化推定**。一致を狙うのは放棄し、
  **表示値そのものを `system_profiler SPPowerDataType -json` から拾う**方針にした
  （10 分間隔・`defaultBatteryHealthRefreshInterval`。registry 割算値は取得までの繋ぎ）
- `system_profiler` の実体は **`/usr/sbin`**（`/usr/bin` 版は存在しない・開発機実測）
- SP の JSON は **配列でネスト**する（`SPPowerDataType` の値が配列）。再帰走査は dict だけ
  潜る実装だと黙って nil になる（使い捨てスクリプトの合成 JSON で捕捉。本番前に似た
  パーサを書くときの教訓）
- SP JSON のキーはロケール非依存の英語固定だが正式名は非公開。`maximum_capacity` /
  `Maximum Capacity`（正規化照合）・値は数値/`"92"`/`"92%"` 許容の宽容マッチにし、
  1...100 範囲外は不採用（誤キー防御）

## ⚡ 表示ラグ（M14・2026-12-20）

- AS で IOPS 通知が不達なため **5s フォールバックポーリングのラグがそのまま体感ラグ**に
  なっていた（プラグ抜差し → ⚡ まで最大 5s）。ユーザー指摘で 0.5s に短縮
  （クリップボード 0.5s の前例。registry 辞書 1 件読みはそれより安い）
- 短縮とセットで**無変化時の再描画ガード**が要る: 0.5s ごとに `icon()` を再生成すると
  メニューバーアイコンの実体交換が延々と続く。表示内容キー
  （`テキスト|percent|充電中`）が無変化なら button への反映をスキップ。
  非表示時にキーを空欄へ（再表示時に必ず一度描く）
- イベント駆動の再挑戦は却下: 分散通知（`com.apple.system.powersources.source` 等）は
  IOPS 通知の基盤と同系統で不達期待、IOReport は非公開 API + 非公開 summary 解析で重い
- **R5 の `scripts/measure-load.sh` で CPU が動いた場合は間隔を見直すこと**
- 0.5s 化の実機運用後、「もう少し長くできる」との要望で **1s に緩和**（2026-12-20・M15 と
  同着）。M15 の「接続中・満タン未満で ⚡」建て方ならラグ ≤1s で体感ラグなし

## ⚡ が立たない谷間（M15・2026-12-20 実機報告）

- プラグ接続直後、**`ExternalConnected` は即 true になるが `IsCharging` は数秒後に立つ**
  （アダプタネゴシエーション/PMU 設定待ち）。⚡ を `IsCharging` 一本で出していた実装では
  この谷間が「AC 接続・非充電」分岐に落ちて**時間も ⚡ も出ない**状態になった
- 対処: **接続中かつ満タン未満で ⚡**（Apple のメニューバーと同じ建て方）。谷間でも即 ⚡。
  ワット行は電流実測（V×A）がそのまま使うので谷間でも自然に出る
- 副作用: オプティマイズド充電の「充電していません」保留中も ⚡ が出る（建て方として許容。
  不満が出たら `Amperage < 0` 条件を足す）
