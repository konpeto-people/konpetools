#!/usr/bin/env bash
# デモ ④（HTTP エコー）検証: ビルド → self-check 実行 → serve 起動 → 外部 curl → 終了 → ログ。
# 使い方: bash Kmp/bind/scripts/demo-http.sh   （Kmp/ からの相対でも、どこからでも可）
# 注意: kexe の stdout はリダイレクト時ブロック-buffered。デモ側で fflush 済みのため
#       このスクリプトでは無干渉。ログは bind/build/p1-logs/ に積む（build 配下=成果物扱い）。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"   # Kmp/bind
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"                          # Kmp
KEXE="$BIND_DIR/build/bin/macosArm64/bindHttpDemoDebugExecutable/bindHttpDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-http.log"
PORT="${BIND_HTTP_PORT:-39873}"
mkdir -p "$LOG_DIR"
: >"$LOG"

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindHttpDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== 1) in-process self-check (kexe -> kexe) =="
"$KEXE" 2>&1 | tee -a "$LOG"

log ""
log "== 2) serve mode + external curl (port $PORT) =="
"$KEXE" serve "$PORT" >>"$LOG" 2>&1 &
SRV=$!
trap 'kill "$SRV" 2>/dev/null || true' EXIT

# LISTENING が出るまで待機（失敗=进程死亡なら即失敗）
ready=0
for _ in $(seq 1 50); do
  if curl -s -o /dev/null --max-time 2 "http://127.0.0.1:$PORT/ping" 2>/dev/null; then
    ready=1
    break
  fi
  kill -0 "$SRV" 2>/dev/null || { echo "serve died"; exit 1; }
  sleep 0.1
done
[ "$ready" = 1 ] || { echo "server not ready"; exit 1; }

curl -sS -i --max-time 5 "http://127.0.0.1:$PORT/hello?from=curl" | tee -a "$LOG"
echo "" | tee -a "$LOG"
curl -s -o /dev/null -w "curl http_code=%{http_code}\n" --max-time 5 "http://127.0.0.1:$PORT/hello?from=curl" | tee -a "$LOG"

kill "$SRV"; wait "$SRV" 2>/dev/null || true
trap - EXIT

log ""
log "RESULT: see $LOG (serve リクエストログは上の bind-http-demo serve REQ# 行)"
grep -q "bind-http-demo selfcheck PASS" "$LOG" && grep -q "HTTP/1.1 200 OK" "$LOG" &&
  grep -q "curl http_code=200" "$LOG" && { log "demo-http: GREEN"; exit 0; }
log "demo-http: RED"; exit 1
