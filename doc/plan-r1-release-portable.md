# 計画: R1 Release ビルドと他所の Mac へ配布（M5 の前に入れた小タスク）

## 目的

- Release 構成で正式署名ビルドし、zip に固めて**他の Mac でも使える**ようにする
- 配布先の権限（アクセシビリティ）は**その機械で一度だけ**取ればよいと明文化する

## 実態（先に確認した前提）

- App Sandbox 未使用（entitlements 無し）→ Apple Development 署名のまま
  **provisioning 無しで他 Mac で起動可**。ヒンジはここ。将来 sandbox を足すと壊れる
- hardened runtime ON のままできちん動く（⌘V 送出・AX・Carbon は全て権限内）
- 未公証（notarization 無し）。公証には Developer ID 証明書が要る（今の Apple Development では不可）
  → **自前機械间配布は公証なしで十分**（後述の回避手順あり）。一般配布したくなったら
  Developer ID + notarytool を別計画に起こす

## 手順

1. `scripts/build.sh` を設定引数対応に拡張（既定 Debug は従来どおり）。
   Release のとき `dist/KonpeTools-<version>-Release.zip` を `ditto -c -k --keepParent`
   で生成（ditto は署名・メタデータ保持。Finder 圧縮や zip コマンドだと壊れることがある）
2. （ユーザー・GUI Terminal）`./scripts/build.sh Release` 実行
3. こちらで機械検証: TeamIdentifier・--verify、zip 解凍後に再検証
4. 配布先へのコピーは **quarantine が付かない経路**（AirDrop / scp / rsync）で
   `/Applications` へ。起動 → メニューバーに出る → 「貼付権限: 未許可」クリックで
   アクセシビリティ許可 → 設定からログイン時起動 ON（LaunchAgent はその機械の
   .app のパスで書き込まれる）
5. 実機（配布先）確認 → PROGRESS 更新

## 完了条件

- [x] Release ビルドが TeamID 5VYPKFVQYU / codesign --verify OK（機械確認）
- [x] dist zip を解凍しても署名が保住すること（機械確認: ditto 解凍後 --verify OK。spctl rejected は未公証なので仕様。quarantine が無ければ起動可）
- [x] 実機: 起動して動いた（ユーザー確認 2026-12-19）

## リスク・落とし穴

- **quarantine**: ブラウザ DL / メールの添付で持っていくと Gatekeeper に弾かれる
  （未公証なので）。「破損している」と出たら `xattr -dr com.apple.quarantine <app>`。
  AirDrop / scp なら付かない
- **権限は機械単位（TCC）**: 配布先では必ず改めてアクセシビリティ許可が必要。
  bundle ID + 署名 ID が同じなので「許可の型」は同じ手順で済む
- Release 成果物は `build/Build/Products/Release/`。Debug（運用中）とは別物なので
  開発機の LaunchAgent が Release を指すように切り替えないこと（指すと ad-hoc 事故と
  同じ類の紛らわしさ。運用は Debug のまま、配るのは zip だけ）
- 配布先に古い実験ビルド（別署名）が既にあったら消してから入れる（TCC 残骸対策）
