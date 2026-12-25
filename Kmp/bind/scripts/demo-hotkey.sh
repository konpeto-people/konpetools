#!/usr/bin/env bash
# デモ ①（Carbon ホットキー）検証: ビルド → 登録 + ハンドラ生存 + 5s 発火待ち → ログ。
# 使い方:
#   bash Kmp/bind/scripts/demo-hotkey.sh          # 自動検証（登録+生存まで。発火なしでも HEADLESS-GREEN）
#   実機発火テスト（ユーザー）:
#   Kmp/bind/build/bin/macosArm64/bindHotKeyDemoDebugExecutable/bindHotKeyDemo.kexe wait:30
#   → 30s 以内に ⌘⌥⇧H を押す → "HOTKEY FIRED" 行が出る（この行が P1 の発火ログ提出物）。
# 注意: kexe は GUI セッション（ターミナル等）から実行すること。HotKeyCenter のCarbonと同一経路。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindHotKeyDemoDebugExecutable/bindHotKeyDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-hotkey.log"
mkdir -p "$LOG_DIR"
: >"$LOG"

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindHotKeyDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== 登録 + 発火待ち（5s） =="
"$KEXE" 2>&1 | tee -a "$LOG"

log ""
if grep -q "HOTKEY FIRED" "$LOG"; then
  log "demo-hotkey: GREEN（発火確認済み）"
elif grep -q "REGISTERED" "$LOG" && grep -q "handlerRef=true" "$LOG"; then
  log "demo-hotkey: HEADLESS-GREEN（登録成功＋ハンドラ生存。発火ログは wait:30 で ⌘⌥⇧H を押して提出）"
else
  log "demo-hotkey: RED（登録かハンドラ失敗。ログ参照・GUI セッション外かキー衝突を疑う）"
  exit 1
fi
