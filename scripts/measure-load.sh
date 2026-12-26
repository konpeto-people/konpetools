#!/usr/bin/env bash
# KonpeTools.app（または K/N の KonpeShell.app）の常駐負荷（CPU% / RSS）を秒間隔でサンプリングする。
#
# 使い方:
#   ./scripts/measure-load.sh [秒数=30] [--copy] [ラベル]
#     --copy : サンプリング中 0.6s 間隔で pbcopy を打ち、クリップボード履歴モジュール
#              （0.5s ポーリング + 記録 + JSON 保存）を実際に働かせた値を取る
#     ラベル : 結果行に付ける識別子（例 "idle" "copy" "release"）。レポートの照合用
#
# 測り方の要点:
#   - CPU% は `ps -o cputime=`（起動からの累積 CPU 秒）の **差分 / 実時間差分**。
#     `ps` の %cpu 列はプロセス生存時間の平均なので、常駐アプリの「今の区間」を測れない
#   - メモリは `ps -o rss=`（resident set size）。パネル初表示後に分だけ増える性質がある
set -euo pipefail

DURATION=30
COPY=0
LABEL="-"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --copy) COPY=1; shift ;;
    *)
      if [[ "$1" =~ ^[0-9]+$ ]]; then DURATION="$1"; else LABEL="$1"; fi
      shift ;;
  esac
done

# PID: 既定は Swift KonpeTools。K/N KonpeShell（P2 向け替え検査）も自動認識する
#   （両方立っているときは Swift 優先 — 併走は history.json/⌥⌘V 衝突で禁止されているため通常起きない）。
PID="$(pgrep -x KonpeTools || pgrep -x KonpeShell || true)"
if [[ -z "$PID" ]]; then
  echo "KonpeTools / KonpeShell が起動していません。先に起動してください:" >&2
  echo "  open build/Build/Products/Debug/KonpeTools.app                     # Swift" >&2
  echo "  open Kmp/shell/build/bundle/KonpeShell.app                         # K/N" >&2
  exit 1
fi

# 高精度タイムスタンプ（macOS の date に %N は無い。perl は常に有る）
now() { perl -MTime::HiRes=time -e 'printf "%.3f", time'; }
# cputime "[:HH]MM:SS.hh" を秒へ
to_sec() { awk -F: '{s=0; for(i=1;i<=NF;i++) s=s*60+$i; print s}' <<<"$1"; }

# クリップボード流入ドライバー（履歴モジュールを起こすための負荷源）
COPY_PID=""
if [[ $COPY -eq 1 ]]; then
  (
    i=0
    while :; do
      i=$((i + 1))
      printf 'load-probe-%s-%s' "$(date +%s)" "$i" | pbcopy
      sleep 0.6
    done
  ) &
  COPY_PID=$!
  trap 'kill "$COPY_PID" 2>/dev/null || true' EXIT
fi

echo "# label=$LABEL pid=$PID duration=${DURATION}s copy=$COPY"
echo "# t,cpu_pct,rss_mb"

SUM_CPU=0; MAX_CPU="0"; SUM_RSS=0; MAX_RSS=0; MIN_RSS=99999999; N=0
t0="$(now)"
read -r _ CT RSS < <(ps -o state=,cputime=,rss= -p "$PID")
CT="$(to_sec "$CT")"
i=0
while (( i < DURATION )); do
  sleep 1
  i=$((i + 1))
  LINE="$(ps -o state=,cputime=,rss= -p "$PID" 2>/dev/null)" || {
    echo "計測中にプロセスが消えました（終了されたかクラッシュ）" >&2; exit 1; }
  read -r _ CT2 RSS2 <<<"$LINE"
  CT2="$(to_sec "$CT2")"
  t1="$(now)"
  CPU="$(awk -v a="$CT" -v b="$CT2" -v t0="$t0" -v t1="$t1" \
    'BEGIN { dt = t1 - t0; printf "%.2f", (dt > 0 ? (b - a) / dt * 100 : 0) }')"
  RSSMB="$(awk -v k="$RSS2" 'BEGIN { printf "%.1f", k / 1024 }')"
  echo "$i,$CPU,$RSSMB"
  t0="$t1"; CT="$CT2"
  read -r SUM_CPU MAX_CPU SUM_RSS MAX_RSS MIN_RSS < <(awk \
    -v sc="$SUM_CPU" -v mc="$MAX_CPU" -v sr="$SUM_RSS" -v mr="$MAX_RSS" -v nr="$MIN_RSS" \
    -v c="$CPU" -v m="$RSSMB" \
    'BEGIN { sc += c; sr += m; if (c > mc) mc = c; if (m > mr) mr = m; if (m < nr) nr = m;
       print sc, mc, sr, mr, nr }')
  N=$i
done

awk -v n="$N" -v sc="$SUM_CPU" -v mc="$MAX_CPU" -v sr="$SUM_RSS" \
    -v mr="$MAX_RSS" -v nr="$MIN_RSS" -v label="$LABEL" \
  'END { printf "SUMMARY,%s,cpu_avg=%.2f%%,cpu_max=%.2f%%,rss_avg=%.1fMB,rss_min=%.1fMB,rss_max=%.1fMB,samples=%d\n",
    label, sc / n, mc, sr / n, nr, mr, n }' </dev/null
