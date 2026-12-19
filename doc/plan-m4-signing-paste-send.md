# 計画: M4 正式署名・⌘V 自動送出・初回権限誘導・常駐実測

## 目的

- 正式署名（個人 team `5VYPKFVQYU`）へ切り替え、以降の権限の起点にする（D-2 / D-10 の約束）
- ⌘V 自動送出（CGEvent）で「選べばそのまま入る」体験を完成（D-10 の M4 分）
- アクセシビリティ権限の初回誘導（取れた時のみ動作、無ければ従来どおり手動 ⌘V の fallback）
- 常駐リソース（メモリ/CPU）の実測を kb に残す（「軽量」の裏取り）

## 前提のブロッカー（ユーザー操作・2026-12-18 判明）

- この機械のログイン鍵束に **「Apple Development」証明書は有るが秘密鍵が未対**
  （identities 0・private key 0 件。証明書だけ浮いている状態）
- → Xcode → Settings → Accounts → Manage Certificates → 「+」Apple Development で
  **新規証明書（鍵と対）を作る**。既存の浮き証明書は使わない（鍵が無いので無理）
- 完成まで、コード側は ad-hoc のまま先行実装する。**権限（アクセシビリティ）は
  正式署名 builds で取る**（AGENTS.md。ad-hoc で促すと切替時に消えてやり直し）

## 手順

1. （ユーザー）Xcode で Apple Development 証明書新規作成 → 鍵束に identity が出る
2. pbxproj 署名切替: `CODE_SIGN_IDENTITY = "Apple Development"` /
   `CODE_SIGN_STYLE = Automatic` / `DEVELOPMENT_TEAM = 5VYPKFVQYU`（Debug/Release 両方）。
   `codesign -dv` で `TeamIdentifier=5VYPKFVQYU` を機械確認
3. シェル `PasteEngine` 拡張: 選択→戻し→panel 閉じ後、権限があれば CGEvent で ⌘V を
   送出（keyDown+keyUp、cmd flag、送出は panel 閉じ確定後の小遅延 ~60ms）。
   **権限が無ければ送出せず手動 ⌘V に委ねる（fallback、動作は M3 までと同じ）**
4. 初回権限誘導: 送出 needed の瞬間に未許可なら `AXIsProcessTrustedWithOptions(prompt)` を
   1 セッション 1 回。メニューに常設「貼付権限: 許可済/未許可（クリックで設定）」—
   クリックで促し + システム設定のアクセシビリティpane へ誘導
5. 常駐実測: 通常運用 1 時間程度後の RSS/CPU を `ps` で取り `doc/kb-residency.md` に記録
6. README / DESIGN 権限節を実装状態に更新（D-10「M4 に实施」→ 実施済）

## 完了条件

- [x] codesign が正式 team を示す（機械確認: TeamIdentifier=5VYPKFVQYU / --verify OK）
- [x] `swift test` 緑 / `xcodebuild -scheme` 成功
- [x] 実機: 許可後、パネルで選ぶ→**自分で ⌘V を打たずに**入力欄へ入る（**ユーザー確認 2026-12-19**）
- [x] 実機: 未許可時は従来動作 + 初回ダイアログ誘導（許可する過程で確認）
- [x] 常駐実測を kb に記録（`doc/kb-residency.md`: RSS 約95MB / CPU 0.0%）、PROGRESS から参照

## リスク・落とし穴

- **権限起点のズレ**: 正式署名で許可を取った後、再度 ad-hoc ビルドを同じ bundle ID で
  実行すると権限が効かず「効いたり効かなかったり」に見える。以後この機械では
  **正式署名のみを運用ビルド**にする（ad-hoc へ戻さない）
- CGEvent の ⌘V は panel が閉じきる前や、フォーカス移動の確定前に打つと空振りする。
  小遅延 + nonactivating panel でフォーカスは元アプリに残っている前提（M2 実証済）
- AXIsProcessTrusted の許可は「アプリを追加」してもトグルが ON でないと無効。
  メニューの権限表示はトグル実態までは読めないので「未許可」が続いたら ON を促す文言
- 許可後、一部のアプリでは即反映されず再起動が必要なものがある（その場合は終了→起動）
- TCC エントリは正式版作成後に **ad-hoc 時代の残骸があれば削除**してから許可する
  （M0-M3 で権限を取っていないので普通は無いが、確認して消す）
- 常駐実測は LaunchAgent 起動（Aqua domain・ユーザー環境）で測ること。
  開発シェルからの起動は System domain で環境が違う（kb-xcodeproj）
