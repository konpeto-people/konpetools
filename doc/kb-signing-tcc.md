# 知見: 署名・鍵束・権限（M4 で確定した制約）

## 開発シェル（launchd System domain）はログイン鍵束を使えない【構造制約】

- 開発シェルは launchd **System domain**。`security` 系コマンドから見て:
  - 鍵束検索リスト（`security list-keychains -d user -s ...` で直しても）**検索経由では
    login 鍵束のアイテムが空に見える**（ファイルパス明示の find-certificate だけが読める）
  - `security import` は鍵束アンロックの GUI ダイアログが出せず
    **`User interaction is not allowed`** で失敗する
- 結果: **正式署名ビルドは GUI セッション（Terminal.app）で実行するのが正**
  （`xcodebuild`/`codesign` が鍵を使えるのは Aqua セッション側）。開発シェルからの
  ビルドは ad-hoc 署名のままになる
- 同じ制約は **`gh` の認証にも効く**（2026-12-20 実測）: 開発シェルでは
  `gh pr create` が 401（hosts.yml にトークン無く、鍵束検索から見えない）。
  PR 作成・release アップロード等の `gh` 運用は GUI ターミナルで。
  開発シェルから Aqua に届くのは **SSH の git push と `open` だけ**
- Xcode の「Manage Certificates」で作った鍵は、状況により **Data Protection 鍵束側に
  行くと CLI だけ使えない**（Xcode GUI ビルドは通る）。「Not in Keychain」でなく
  「作れたのに CLI で no identity found」ならこれを疑う
- 回避: Manage Certificates → 右クリック **Export…（.p12）** → **GUI セッションで**
  `security import key.p12 -k ~/Library/Keychains/login.keychain-db -P <pw> -A`
  （または Finder で p12 をダブルクリック）→ ログイン鍵束に鍵と対で入り CLI から見える

## 浮き証明書

- 別 Mac で作られた証明書だけが残ると「Not in Keychain」の行として残り、
  codesign の候補選択時に紛らわしい。使わないなら削除する（キーチェーンアクセスで）

## TCC 権限の起点（D-2 / D-10）

- アクセシビリティ権限は **正式署名ビルドで初めて取ってよい**（ad-hoc で取ると
  署名切替時に消える）。M0-M3 は権限 0 個だったので消えるものは無い
- 許可は bundle ID + 署名 ID（TeamID）紐付。team `5VYPKFVQYU` で許可を取ったら
  以降この team で署名し続ける（ad-hoc ビルドで上書き運用しない）
- 許可後、ad-hoc 時代の TCC 残骸（同じ bundle ID の古いエントリ）があれば消してから許可する

## 他 Mac への配布（公証なし・R1 実測 2026-12-19）

- **非 sandbox + Apple Development 署名**なら、provisioning 無しで**どの Mac でも起動できる**。
  ヒンジは非 sandbox。将来 App Sandbox を足すとこの口は壊れる（そのとき Developer ID を再考）
- **Apple Development では公証（notarization）できない**（公証は Developer ID が必要）。
  自前機械間は公証なし運用でよい:
  - **quarantine の付かない経路**で渡す: AirDrop / scp / rsync。
    ブラウザ DL・メール添付は未公証なので Gatekeeper に弾かれる。
    「破損している」と出たら `xattr -dr com.apple.quarantine <app>`
  - `spctl --assess` が未公証を rejectするのは仕様。機械検証は
    `codesign -dv`（TeamIdentifier 確認）と `codesign --verify`（鍵不要でどのシェルでも可）
- 配布 zip は **`ditto -c -k --keepParent`**（署名・メタデータを保持）。
  zip コマンドや Finder 圧縮は署名を壊すことがある。解凍後に `codesign --verify` で保住を確認
- 権限は機械単位（TCC）: 配布先では必ず改めてアクセシビリティを許可する。
  bundle ID + 署名 ID が同じなので「許可の型」はどの機械でも同じ手順
- 一般配布したくなったら Developer ID 証明書 + notarytool を別計画に起こす
