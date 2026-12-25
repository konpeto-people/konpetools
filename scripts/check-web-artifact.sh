#!/usr/bin/env bash
# コミット済みフロント成果物の再ビルド検証（レビュー#9 / plan-lt-review-fixes.md）。
#
# `Resources/PresentationWeb`（.app に同梱される実体）は**コミットされたビルド成果物**で、
# ソースとのズレを守ってきたのは「ビルドしてここにコピーする」という人力運用だけだった。
# このスクリプトはソースからクリーンにビルドし直し、コミット済み成果物と差分を取る。
# 依存は exact 固定（package.json）+ bun.lock で、どの機械で再実行しても同じ成果物が
# 出る前提。差分が出たら**勝手に上書きせず**、なぜズレたかをレビューすること
# （成果物コミットの来歴SOURCE.txtが崩れている）。
#
# 実行: bash scripts/check-web-artifact.sh   （bun が必要。署名不要なので CI の Linux でも可）
set -euo pipefail
cd "$(dirname "$0")/.."
command -v bun >/dev/null || { echo "bun が見つからない（brew install bun）"; exit 2; }
cd Web/presentation
bun install --frozen-lockfile
STABLE_ASSET_NAMES=1 bun run build
# SOURCE.txt は来歴メモでビルド成果物ではないので diff から除外
if diff -r --exclude=SOURCE.txt dist ../../Resources/PresentationWeb; then
  echo "OK: コミット済み成果物はソースのビルドと一致（依存は bun.lock に固定済み）"
else
  echo "不一致: Resources/PresentationWeb がソースのビルド結果と違う。"
  echo "上書きする前にズレの理由を確認すること（Web/presentation の変更に対する再ビルド漏れか、"
  echo "依存漂移。SOURCE.txt の来歴を更新して再コミット）"
  exit 1
fi
