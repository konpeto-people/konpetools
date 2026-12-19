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

## 未 Publish のドラフトが溜まると bump が「緑で止まる」【実測 2026-12-19・v0.2.0】

- 採番の基準は**最後に published された Release（タグ）**。ドラフトは基準にならない。
  未 Publish のまま次の PR をマージすると、解決版は前回と同じ版のまま
  （`RESOLVED == pbxproj 現値` → gate が「現状維持・bump せず」で**成功終了**。
  run は緑なので失敗に見えない。実測: v0.2.0 を Publish せず PR #4 をマージ →
  run #5・#6 とも緑で bump コミットなし）
- **救い: ドラフト更新は毎回走る**。gate を通る限り step 4 がドラフトを毎回
  最新 main で更新するので、後から Publish したタグは取りこぼしなく最新機能込みになる
  （実測: v0.2.0 タグ = 227a289 = PR #4 マージ後の main。M8 入りで Publish できた）
- **Publish はワークフローを再発火しない**（`on: push: [main]` のみ）。
  Publish 直後は再採番されていないので、次の bump は次の main push まで来ない。
  「Publish したのに次版ドラフトが出ていない」は正常
- 教訓: **マージしたらなるべく早く Publish する**。滞留すると採番が止まるだけでなく
  「bump が動かない＝壊れた？」と誤診する。診断は run の
  `Validate resolved version` ログ 1 行目（解決結果: 版数 / (なし) / 現状維持）で即わかる
- **ドキュメント等の小さな main 直 push を.workflow に走らせたくないときは
  コミットメッセージに `[skip ci]`** を入れる（GitHub が push 由来の run を作らない）。
  ラベルの無い直 push は catch-all patch を踏むので、そのまま走らせると 0.2.1 みたいな
  半端なドラフトが生まれる（上の「直 push も数えられる」と同じ根）

## pbxproj bump の安全装置（konpetools の追加）

- sed 前に「`MARKETING_VERSION = ` の出現がちょうど 2 箇所（Debug/Release）」を gate、
  sed 後に「diff が +2/-2 のみ」を機械検証してから push（手書き pbxproj を機械が触るための歯止め）
- bump commit の親は workflow の checkout 時点の main。マージと bump が競合すると
  「マージコミットの第一親が bump」Graph になる（13:01 bump → 13:08 merge の実測で確認。壊れてはいない）
