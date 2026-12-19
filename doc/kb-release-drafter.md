# 知見: release-drafter による PR ラベル採番（R2・GitHub Actions）

konpetomoide から移植し、konpetools で 2026-12-19 に実測した制約と落とし穴。
運用の正は AGENTS.md「リリース」、判断は DESIGN D-14。

## main 直 push も採番に数えられる【実測】

- release-drafter は「どの PR にも属さない main のコミット」を**外部変更**として
  compare 範囲に含める。catch-all（`when` 無し）カテゴリが受け皿なので
  直 push だけで **patch 採番が進む**（実測: R2 設定の main 直 push から 23 秒後に
  bot が v0.1.1 を bump した。当時 PR は 1 本も存在せず）
- 「直 push は無視」ではない。changelog には素のコミットとして出て見栄えが悪いので
  原則 PR に乗せる、が正しい運用
- 採番は「対象範囲の最高 increment 1 個」であって変更数ではない
  （patch が 5 本でも 0.1.0 → 0.1.1 に 1 上がりのだけ）

## ワークフローの落とし穴（konpetomoide 実測の継承 + 今回分）

- **`run:` ブロックは shell**。YAML 構文としては通るので YAML チェックを黙って通過する。
  `fi` 1 行のポート漏れが runner の `syntax error: unexpected end of file` になった（実測）。
  移植時は YAML 展開後の run ブロックに `bash -n` を当てること
- **リポジトリラベルは事前作成が必須**。API はラベルを作らないので存在しない名前への
  付与は 422 で autolabeler ジョブが赤くなる
- ジョブ単位の `permissions` は workflow レベルの**置換**（加算ではない）。
  `pull-requests: write` だけ書くと `contents: read` が消えて設定ファイルを読めない
- autolabeler の branch マッチャは正規表現リテラル（`'/^fix\/.+$/'`）。末尾 `/` 忘れは
  文字列部分一致に化けて警告も無く二度と当たらない
- `GITHUB_TOKEN` 起源の push/ラベル操作はワークフローを再発火しない（再帰防止）。
  「labeled が走ってあとで緑に戻る」は起きない。bump の main push も再発火しないので
  `[skip ci]` は PAT に替えたときのための保険
- check-pr はイベント payload のラベル snapshot しか見ない。同じ run で autolabeler が
  付けたラベルは output 経由で受け取って自分で数える

## pbxproj bump の安全装置（konpetools の追加）

- sed 前に「`MARKETING_VERSION = ` の出現がちょうど 2 箇所（Debug/Release）」を gate、
  sed 後に「diff が +2/-2 のみ」を機械検証してから push（手書き pbxproj を機械が触るための歯止め）
- bump commit の親は workflow の checkout 時点の main。マージと bump が競合すると
  「マージコミットの第一親が bump」Graph になる（13:01 bump → 13:08 merge の実測で確認。壊れてはいない）
