#!/usr/bin/env bash
# デモ ③（IOKit 電源情報）検証: ビルド → 1 回読み + 1000 回リークループ → ログ。
# 使い方: bash Kmp/bind/scripts/demo-ps.sh
# 本機（Apple Silicon デスクトップ）はバッテリー非搭載 → 「list 空・estimate<0」が正常系。
# バッテリー搭載機では source[...] 行に Name/CurrentCapacity/MaxCapacity/TimeRemaining が出る。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindPsDemoDebugExecutable/bindPsDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-ps.log"
mkdir -p "$LOG_DIR"
: >"$LOG"

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindPsDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== IOPS 読み + リーク検査（1000 回） =="
"$KEXE" 1000 2>&1 | tee -a "$LOG"

log ""
grep -q "iops calls ok=true" "$LOG" && grep -q "leakcheck PASS" "$LOG" &&
  { log "demo-ps: GREEN"; exit 0; }
log "demo-ps: RED"; exit 1
