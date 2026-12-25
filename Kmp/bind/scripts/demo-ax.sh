#!/usr/bin/env bash
# デモ ②（AX focused window）検証: ビルド → TextEdit 起動 → frontmost / TextEdit 宛て読み取り → ログ。
# 使い方: bash Kmp/bind/scripts/demo-ax.sh
#
# 権限の扱い（重要）: AX 読み取りには「アクセシビリティ」権限が必要。未署名 kexe は単体では
# 許可できないが、TCC は**起動した親（ターミナル）の権限**を参照する挙動があるため、
# 「ターミナルアプリ自体にアクセシビリティ許可」を出すとこの kexe でも通る。
# 手順（ユーザー実機）:
#   1. システム設定 → プライバシーとセキュリティ → アクセシビリティ →
#      このスクリプトを実行するターミナル（Terminal.app 等）を ON
#   2. 本スクリプト再実行 → "focused window (AX 左上原点)" 行が出れば緑
# 権限なしでも -25211 (kAXErrorAPIDisabled) が正しく出れば「権限待ちの正常経路」として exit 0。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindAxDemoDebugExecutable/bindAxDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-ax.log"
mkdir -p "$LOG_DIR"
: >"$LOG"

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindAxDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

# TextEdit を前面に出さず起動（既に起動済みならそのまま・-g で裏起動）。
log ""
log "== open -g -a TextEdit =="
open -g -a TextEdit 2>&1 | tee -a "$LOG" || log "TextEdit 起動できず（この環境に無い？）— frontmost のみで続行"
sleep 1

log ""
log "== 1) frontmost 宛て =="
"$KEXE" leaks:200 2>&1 | tee -a "$LOG"

log ""
log "== 2) TextEdit 宛て（bundle id 名指し） =="
"$KEXE" app:com.apple.TextEdit leaks:200 2>&1 | tee -a "$LOG"

log ""
if grep -q "focused window (AX 左上原点)" "$LOG"; then
  log "demo-ax: GREEN（座標取得できた）"
  exit 0
elif grep -q "kAXErrorAPIDisabled" "$LOG"; then
  log "demo-ax: PERMISSION-PENDING（-25211 = 権限なしの正常経路。上の手順でターミナルに許可を出して再実行）"
  exit 0
else
  log "demo-ax: RED（想定外の結果。ログを確認）"
  exit 1
fi
