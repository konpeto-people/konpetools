#!/usr/bin/env bash
# P2-R1 製品化 facade 自己検証: bindFacadeSelfTest（hotkey 2登録+衝突+全解除 / 電源 reader /
# AX 再読 / LaunchAgent 校验）+ demo label plist の plutil lint（実ファイル往返・最後に削除）。
#
# 使い方: bash Kmp/bind/scripts/demo-facade.sh
# 注意: demo plist（label app.konpeto.konpetools.axdemo）は書くが **launchctl 登録はしない**
#       （bootstrap しないので常駐化しない。検証後に必ず削除して片付ける）。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindFacadeSelfTestDebugExecutable/bindFacadeSelfTest.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-facade.log"
DEMO_PLIST="$HOME/Library/LaunchAgents/app.konpeto.konpetools.axdemo.plist"
mkdir -p "$LOG_DIR"
: >"$LOG"
log() { echo "$@" | tee -a "$LOG"; }

# 何かあっても demo plist を残さない
trap 'rm -f "$DEMO_PLIST" 2>/dev/null || true' EXIT

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindFacadeSelfTestDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== facade selftest（hotkey/電源/AX/LA 校验・dry-run） =="
"$KEXE" 2>&1 | tee -a "$LOG"

log ""
log "== LaunchAgent demo plist 実ファイル往復（dry-run 既定の逆向き確認 + plutil lint） =="
"$KEXE" --write-demo-plist 2>&1 | tee -a "$LOG"
if [ -f "$DEMO_PLIST" ]; then
  plutil -lint "$DEMO_PLIST" | tee -a "$LOG"
else
  log "demo plist が書かれていない（FAIL）"
  exit 1
fi
"$KEXE" --uninstall-demo-plist 2>&1 | tee -a "$LOG"
if [ -e "$DEMO_PLIST" ]; then
  log "demo plist が消えていない（FAIL・手で消すこと: $DEMO_PLIST）"
  exit 1
fi

log ""
if grep -q "bind-facade: GREEN" "$LOG" && grep -q ": OK" "$LOG"; then
  log "demo-facade: GREEN（facade 4 項目 + plist lint + 往復削除）"
else
  log "demo-facade: RED（ログ参照）"
  exit 1
fi
