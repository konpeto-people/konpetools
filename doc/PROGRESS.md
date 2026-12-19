# KonpeTools 進捗

macOS 常駐の自前ユーティリティ・スイーツアプリ（メニューバー 1 個・権限 1 セット）。
当面のモジュールはクリップボード履歴とウィンドウタイル。
設計と選定判断（`D-*`）は `doc/DESIGN.md`。

## 関連ドキュメント

- `doc/DESIGN.md` — 設計・選定記録（D-1〜D-9）・iPadOS の現実
- `doc/feasibility-window-tiling.md` — ウィンドウタイルの実現可能性調査（macOS / iPadOS）
- `doc/plan-m0-foundation.md` — M0 足場の計画
- `doc/kb-xcodeproj.md` — 手書き pbxproj / xcodebuild 運用の知見（scheme 必須・产物パス・リンク構造）
- `doc/kb-crash-triage.md` — クラッシュログ（.ips）の読み方と IUO 初回表示クラッシュの落とし穴
- `doc/kb-signing-tcc.md` — 署名・鍵束・TCC の制約（開発シェルは login 鍵束を使えない 等）
- `doc/kb-residency.md` — 常駐リソース実測（RSS 約95MB / CPU 0.0%、Debug・アイドル時）
- `doc/kb-window-tiling.md` — ウィンドウタイルの落とし穴（**AX 座標は左上原点**で NSScreen と逆 等）
- `doc/plan-m1-clipboard-history.md` — M1 クリップボード履歴記録の計画
- `doc/plan-m2-history-panel.md` — M2 ⌘⌥V 履歴パネルの計画（⌘V 送出は D-10 により M4）
- `doc/plan-m3-settings-launchagent.md` — M3 設定と LaunchAgent 常駐化の計画（D-11 / D-12）
- `doc/plan-m4-signing-paste-send.md` — M4 正式署名・⌘V 自動送出・権限誘導・常駐実測の計画
- `doc/plan-r1-release-portable.md` — R1 Release ビルドと他所の Mac へ配布する計画（公証なし運用）
- `doc/plan-m5-window-tiling.md` — M5 ウィンドウタイルの計画（半分・4 隅・最大化・画面間・ドラッグ復帰）
- `doc/plan-m6-settings-tabs-tiling-shortcuts.md` — M6 設定タブ化とタイルショートカット変更可能化の計画

## 進捗サマリ

| フェーズ | 計画 md | 状態 |
|---|---|---|
| M0 足場（リポジトリ + KonpeToolsCore + メニューバー skeleton） | `doc/plan-m0-foundation.md` | ✅（2026-12-17 ユーザー実機確認 OK。ビルド / swift test / メニューバー表示と終了すべて通過。`-target` 不可で scheme 必須になった件は `doc/kb-xcodeproj.md`） |
| M1 クリップボード: 履歴記録（`HistoryStore` + changeCount ポーリング） | `doc/plan-m1-clipboard-history.md` | ✅（2026-12-17 ユーザー実機確認 OK。コピー→記録・件数表示・重複スキップ・シークレット非記録すべて通過） |
| M2 クリップボード: ⌘⌥V 履歴パネルとペースト送出（HotKeyCenter / HistoryPanel / PasteEngine） | `doc/plan-m2-history-panel.md` | ✅（2026-12-17 ユーザー実機確認 OK。⌘⌥V 開閉・数字選択→⌘V・LRU 順序（B,A,C）確認。⌘V 自動送出は D-10 により M4。既定キー ⌘⇧V→⌘⌥V はユーザー希望。初回押下 IUO クラッシュ修正済: kb-crash-triage） |
| M3 設定（ショートカット変更・LaunchAgent 常駐化・件数上限） | `doc/plan-m3-settings-launchagent.md` | ✅（2026-12-17 ユーザー実機確認 OK。件数即反映・ショートカット変更/ロールバック・ログイン時起動・二重起動防止。下限クランプ 10→1 と外クリック閉じは実機指摘の修正） |
| M4 仕上げ（正式署名・初回権限誘導・常駐リソース実測） | `doc/plan-m4-signing-paste-send.md` | ✅（2026-12-19 ユーザー実機確認 OK。正式署名 TeamID=5VYPKFVQYU。⌘V 自動送出が動くことを確認。常駐実測 kb-residency。署名・鍵束の制約は kb-signing-tcc） |
| R1 Release ビルドと他所の Mac へ配布（M5 の前に挟んだ小タスク） | `doc/plan-r1-release-portable.md` | ✅（2026-12-19 ユーザー実機確認 OK。dist zip 解凍後も署名保住を機械確認。未公証なので配布経路は quarantine の付かない AirDrop/scp 限定） |
| M5 ウィンドウタイル（半分・4 隅・最大化・画面間・ドラッグで浮元へ） | `doc/plan-m5-window-tiling.md` | ✅（2026-12-19 ユーザー実機確認 OK。方向・一発適用・最大化↔復元・ドラッグ中即時復帰まで。ドラッグ復帰は実機 3 報で「即時」に改良。フルスクリーン no-op は設計上の安全側で明示未確認。キー配線の代償は D-13、落とし穴は kb-window-tiling） |
| iPad キーボード拡張シェル（当機械スコープ外。D-7 の境界確保のみ） | 未作成 | ⬜ |
| M6 設定画面タブ化・タイルショートカット変更可能化 | `doc/plan-m6-settings-tabs-tiling-shortcuts.md` | ✅（2026-12-19 ユーザー実機確認 OK。タブ 2 枚・9 キー変更可・既定戻し・衝突ロールバック・再起動維持。録音中は全局キー退避。実機指摘の ? 表示/レイアウトは修正済） |

> ✅ への更新はユーザーの実機確認 OK を受けてから行う（progress-flow / agents.md 実装フロー）。
