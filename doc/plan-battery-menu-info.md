# plan: バッテリーメニューバークリックメニュー（最大容量・充電 W）（M13）

## 目的

バッテリー残量メニューバーアイテムを**クリックしたときにメニュー**を開き、
情報行として出す（ユーザー要望 2026-12-20）:

1. バッテリーの**最大容量**（macOS の設定が表示する %。経年劣化後の満充電容量 ÷ 設計容量）
2. **充電中なら充電ワット数**（バッテリーへ流れ込んでいる実power）

メニューは情報表示のみ（操作項目は求められていない。追加しない）。

## 調査で分かったこと（2026-12-20 ネット調査。開発機はバッテリー無しで実測不能）

- macOS 設定の「最大容量」は **`NominalChargeCapacity / DesignCapacity`** を丸めた値に
  一致するという実測報告が複数（`AppleRawMaxCapacity` は未平滑で数 % 低めに出る）。
  → 優先順 `NominalChargeCapacity` → `AppleRawMaxCapacity` → `FullChargeCapacity`。
  **`MaxCapacity` は Apple Silicon では常に 100 の正規化値で健康度ではない**（既存コードの
  残量計算では使っているが、健康度の分子に使うと 1% 台になる事故の報告あり。使わない）
- **容量キーの位置が OS/機種で動く**: 旧来は `AppleSmartBattery` top-level、
  macOS 26 以降は `BatteryData` 辞書内、macOS 27 では `BatteryData` 自体が配下の
  `AppleSmartBatteryPack` ノードへ移ったという報告（Stats/osquery の修正issueと同報告）。
  → top-level → BatteryData → Pack の順に探す
- 充電 power = **`Voltage`(mV) × `Amperage`(mA) / 1e6**。`Amperage` は負値が
  **2 の補数の UInt64 で保存**（kb-battery-menubar にも既記。M12 で既に見ている癖）。
  `as? Int` は桁あふれで nil になるので **NSNumber の uint64Value を bitcast** して戻す

## 手順

1. **Core `BatteryDisplay` に純関数を追加**（表示規則は Core の方針どおり）:
   `menuInfo(healthPercent:isCharging:voltageMillivolts:amperageMilliamps:) -> MenuInfo`。
   - 行テキストを作る: `最大容量 94%` / `充電中 27.4 W`（ワットは 0.1 位、`%.1f`）
   - 不明入力は対応行 nil。charging で power ≤ 0 や非常識域は行なし
   - `Core/Tests` に `menuInfo` のテスト追加（ワット計算・nil 分岐）
2. **シェル `BatteryCenter`**:
   - `Reading` に `healthPercent / voltageMillivolts / amperageMilliamps` を追加
   - registry 読みを `registryProps(className)` ヘルパーに切り出し
     （`AppleSmartBattery` と `AppleSmartBatteryPack` の 2 サービス）。
     容量キーは top-level → `BatteryData` dict の順に探す `intProp` ヘルパー
   - 健康度: `(Nominal→RawMax→FullCharge) × 100 ÷ DesignCapacity`（四捨五入・100 上限）。
     `Amperage` は bitcast で符号復帰
   - **メニューは `item.menu` を start 時に 1 回だけ付ける**。refresh では
     **NSMenuItem の title / isHidden の書き換えのみ**（refresh 毎に menu を作り直すと
     開いているメニューが閉じる）。項目は action なし＝自動でグレーのインフォ行
   - IOPS 経路が成功した場合も補助項目（health/V/A）は registry からマージする
     （IOPS 辞書には無い）。registry 読み 1 件は常駐コスト無視できる（kb 実測済）

## 完了条件

- `swift test --package-path Core` 緑（menuInfo のテスト含む）
- 開発シェル build-check 緑
- **ユーザー MacBook 実機**: アイテムクリックでメニューが開く・「最大容量」行が
  macOS 設定の表示と（±1 程度で）一致・充電中に「充電中 x.x W」行が出て
  プラグ抜差しで行が消える → OK が出てから ✅

## リスク

- **キー位置の推定が外れる**: 開発機では検証不能（バッテリー無し）なので、実機で
  「最大容量」行が出なければ `ioreg -rn AppleSmartBattery -a` の dump を貰って
  Pack ノード名/階層を確定する（`ponytail:` をコードに置く）
- 設定の「最大容量」と ±1% ずれる可能性がある（macOS 側の平滑化と更新タイミング。
  完全一致は約束しない）
- macOS 設定の「最大容量」との一致報告は Apple Silicon 中心。Intel 機での分子候補の
  挙動は未確認（当該機がなければ対応しない）

## 追記（実機往復 2026-12-20・実装後）

- 実機（MacBook Air）で registry 割算値 87% に対しシステム情報 92%。**92% はどの
  フィールドの割り算でもない**ことが実数で判明（詳細・教訓は kb-battery-menubar）。
  → ユーザー承認のもと方針変更: 「最大容量」行は `system_profiler SPPowerDataType -json`
  の表示値そのものを優先（起動時 + 10 分・`defaultBatteryHealthRefreshInterval`。
  取得失敗中は registry 割算値で繋ぐ）。上の「±1% ずれ」リスクは解消、代わりに
  SP のキー名非公開リスクを宽容マッチで吸収（ponytail コメント箇所）

## 追記 2（M14・⚡ ラグ改善。M13 完了後のユーザー指摘 2026-12-20）

- **症状**: 充電開始/終了からメニューバーの ⚡ 切り替わりまで体感で遅い（ラグ）
- **原因**: Apple Silicon で IOPS 通知がサードパーティに実質飛ばない（M12 実測）ため、
  実際は 5s フォールバックポーリング頼み = 最大 5s ラグが仕様になっていた
- **方針**: 再挑戦のイベント駆動は却下 — 分散通知は IOPS の基盤と同系統で期待薄、
  IOReport は非公開 API + 非公開 summary 解析で重い（YAGNI）。
  **ポーリングをクリップボードと同じ 0.5s に下げる**（registry 辞書 1 件読みは
  クリップボード 0.5s より安いと kb 実測済み。ラグ ≤0.5s で体感即時）
- **セットで必要**: 0.5s ごとにアイコン画像を再生成すると無駄（かつメニューバーの
  実体交換が続く）。表示内容（テキスト・%・充電中）が無変化なら**再描画をスキップ**
- 完了条件: 実機でプラグ抜差しの ⚡ 切り替わりが体感即時。R5 の計測方法で CPU が
  目に見えて動かないこと（動くなら間隔を見直す）

## 追記 3（M15・⚡ が「立たない時間」の実機報告 2026-12-20）

- 実機観測: ① 未接続で残り時間表示 → ② **接続直後は時間も ⚡ も出ない** → ③ 少し後に
  ⚡ + 充電予測。②が M14 のラグではなく**状態遷移の谷間**: `ExternalConnected` は即 true に
  なるが `IsCharging` は数秒後に立つ（アダプタ Negotiation/PMU 設定待ち）。うちは ⚡ を
  `IsCharging` 一本で出していたので谷間が「AC 接続・非充電」分岐に落ち、何も出なかった
- **対処**: 接続中かつ満タン未満なら ⚡ を出す（Apple のメニューバーと同じ建て方）。
  「充電中」フラグの立ち上がりを待たない。谷間のワット行は電流実測（V×A）がそのまま
  出るのでむしろ即出る
- 副作用の許容: オプティマイズド充電で「充電していません」保留中の時も ⚡ が出る。
  Apple のメニューバーも接続中バッジの建て方は同系統なので許容（ワット行は電流 0 で
  自然に出ない）。実機で「保留中に ⚡ はおかしい」となったら `Amperage < 0` 条件を足す
- 完了条件: 実機で ② の谷間に ⚡ が出る。100% 接続時は ⚡ が出ない（従来どおり）

## 追記 4（2026-12-20・M14/M15 実機 OK 後の微調整）

- M15 まで入った状態でユーザー要望によりポーリング間隔を 0.5s → 1s に緩和
  （ラグ ≤1s・ウェイクアップ半減。`defaultBatteryPollInterval` のみ変更、他そのまま）
