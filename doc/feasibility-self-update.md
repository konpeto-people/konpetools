# 調査: GitHub Release の dist zip を感知して自己アップデートできるか（2026-12-20）

**結論: 可能。障害は「当リポジトリが private」の 1 個だけ。**
Sparkle 等の外部依存は入れず、自作で足りる（推定 200 行未満）。

## 感知: Releases API の poll のみ（webhook は届かない）

- デスクトップ常駐アプリに webhook は届けられないので、
  `GET /repos/konpeto-people/konpetools/releases/latest` のポーリングが唯一の現実解。
  間隔は 1 日 1 回 + メニューからの手動確認で十分。
- タグ `vX.Y.Z` と `CFBundleShortVersionString` を比較する。
- **アセット `KonpeTools-X.Y.Z-Release.zip` の存在を必須条件にする**こと。
  現在のリリースフロー（D-14）は「Publish でタグ確定 → 人がビルドして
  `gh release upload`」なので、その間に「最新版はあるが zip がまだ無い」谷間がある。
  アセット存在チェックがそのまま「dist zip アップロード済み」の感知になり、
  谷間は次回 poll まで自然に後回しになる。draft は認証なし API から見えないので誤検知しない。
- ETag 付き conditional GET（304）ならレート制限の実質消費ゼロ。

## 障害: リポジトリが private（2026-12-20 実測）

- 認証なしでは `api.github.com/repos/konpeto-people/konpetools` も
  `releases.atom` も **404**（非公開なので当然）。
- 対策は 2 択（実装時にユーザー判断）:
  1. **Contents 読み取り専用の fine-grained PAT** を `Authorization` ヘッダで使う。
     保存先はログイン鍵束。アプリは GUI セッション（ユーザー LaunchAgent）で動くので
     鍵束は使える — `kb-signing-tcc.md` の「鍵束が使えない」は開発シェル
     （launchd System domain）の制約で、常駐アプリ本体には無関係。
  2. リポジトリを public にする（トークン管理が消えて一番怠惰）。

## 更新の安全: 署名がそのまま完全性検証になる

- zip の SHA256 を別途添付・照合する必要は無い。展開後に
  `codesign --verify --strict` + `TeamIdentifier == 5VYPKFVQYU` を確認すれば、
  それが改ざん検出を兼ねる（機械検証手順は `kb-signing-tcc.md` と同じ。
  `spctl --assess` は未公証なので使わない）。
- **TCC が消えない**: 差し替え後も bundle ID + TeamID が同じなので
  アクセシビリティ許可は維持される（D-2 / D-9 の「同じ team で署名し続ける」が
  自己アップデートの成立条件そのもの）。TeamID 不一致のバンドルは必ず弾く。
- **quarantine が付かない**: アプリ自身の URLSession ダウンロードには
  `com.apple.quarantine` が付かないので、未公証でも Gatekeeper に弾かれない。
  R1 の配布が AirDrop / scp 限定だった経路制約（`kb-signing-tcc.md`）が、
  自己アップデート経由では解消される。

## 適用手順

1. zip を temp にダウンロード → `ditto -x -k` で展開 → 上記の署名検証
2. 検証 OK なら切り離した補助スクリプトへ引き継ぐ:
   `親プロセスの終了待ち → ditto で Bundle.main.bundleURL を差し替え → open で再起動`
   （実行中 bundle の直接上書きを避ける。LaunchAgent の `RunAtLoad` で復帰する）
3. 現在の LaunchAgent はリポジトリ内 `build/Build/Products/Release/` を直接指すため
   書き込み権限の問題は無い。配布先機械でも `Bundle.main.bundleURL` 基準なら同じ手順で動くはず
   （未実測）

## 配置（実装時の前提）

- semver 比較と releases JSON のパースは **Core**（`swift test` の口で検証可能）。
  ダウンロードと bundle 差し替えは macOS シェル側（D-7 の依存方向に従う）。
- **Sparkle は不採用**: 外部依存禁止（D-1 系の方針）+ appcast ホストが必要。
  必要機能は上記だけで足りる。

## 実測（2026-12-21・R6 実機確認）

- `MARKETING_VERSION=0.3.0` 装いビルドで v0.4.0 zip への更新フル経路 OK。
  差し替え・再起動後にアクセシビリティ権限が維持されること（bundleID+TeamID 不変の読み）を実測。
  URLSession ダウンロードに quarantine が付かず未公証でも起動する読みも実測で妥当だった

## 省いたもの（必要になったら足す）

- delta アップデート / 強制更新 / stage rollout
- poll 間隔の設定 UI（既定 1 日固定で足りるはず）
