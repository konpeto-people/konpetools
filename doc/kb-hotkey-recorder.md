# 知見: Carbon ホットキーとショートカット録音（M2/M3/M6）

## 登録と管理（HotKeyCenter）

- Carbon `RegisterEventHotKey` は権限不要で安定だが、**衝突時は静かに失敗する**。
  エラーコードを見て failedIDs に持ち、メニューで可視化する（D-6・一元管理）
- `UnregisterEventHotKey(ref)` すると ref で再登録はできない。
  suspend/resume や変更ロールバックには **keyCode/modifiers を per-id で保持**しておく
  （HotKeyCenter.Entry）
- **同一プロセスで同じ keyCode+modifiers を二重登録するのは挙動保証外**。
  設定画面では「他機能の実効キーと同一なら弾く」（2026-12-19）

## 録音（ShortcutRecorder）

- local monitor 方式は権限不要だが、**設定 window が前面の時だけ**キーを拾う
- **Carbon ホットキーはキーウィンドウより手前の層で消費される**。
  KonpeTools 自身が登録済みのキー（例 ⌘←）を録音しようとすると、
  録音コントロールに届かず、かつ既存の動作（タイル）が発火する。
  → **録音中は全ホットキーを unregister（suspendAll）、
  終了/中止/Esc/設定 window 閉じで再登録（resumeAll）**（M6 実機要望・根治）。
  「無視フラグ」だけでは不十分 — 無視する前にキーが食べられている
- 録音は**同時 1 本**。2 つの local monitor が同じキー入力を二度食べると
  1 回の録音で 2 機能が動く（別レコーダ開始で旧中止）
- 矢印キー等の `charactersIgnoringModifiers` は**私的領域コード**
  （0xF700 ↑ / 0xF701 ↓ / 0xF702 ← / 0xF703 → / 0xF728 ⌦）。
  そのまま表示するとグリフが無く「?」になる（M6 実測）→ 記号マップを持つ
- 採否: modifier 単体押下は無視。command/option/control のいずれかと組むこと（shift は単独不可・併用可）

## 設定画面の落とし穴（M3/M6）

- **clamp 境界と UI の受容範囲の不一致**が実機報告 2 回出た:
  件数上限の下限 10 で「5 に変更しても反映されない」（2026-12-17 → 1 に）、
  Enter 時クランプだけ `max(10, ...)` の残骸（2026-12-19）。
  clamp の下限/上限を直すときは**全経路（入力中・Enter 時・stepper）**を数えること
- per-id のショートカット保存は `shortcut.<id>.keyCode/modifiers/display` の
  **3 値揃って初めて「設定済み」**。欠け・負数・型違いは未設定（= シェルの既定）扱いで救う（D-11）
- 設定 window の固定サイズは行数を実数で計算して決める（タイル 9 行ぶんに足りず
  最下行が枠外へ出て警告ラベルと重なる事故・2026-12-19。tabView 340 / window 420）
