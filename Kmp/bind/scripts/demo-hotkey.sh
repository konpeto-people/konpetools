#!/usr/bin/env bash
# デモ ①（Carbon ホットキー・ラウンド2）検証: ビルド → NSApp（Accessory）起動 →
# 登録 + ハンドラ生存 + 30s 発火待ち（自動終了）→ 結果判定。
#
# 使い方:
#   bash Kmp/bind/scripts/demo-hotkey.sh              # 自動検証（既定 30s。押さなければ HEADLESS-GREEN）
#   実機発火テスト（ユーザー・**Terminal.app で実行**）:
#     1. このスクリプトを実行（ビルド後に kexe が起動し「30 秒以内に ⌥⌘⇧H を押してください」と出る）
#     2. 30 秒以内に **⌥⌘⇧H** を押す → "HOTKEY FIRED" → `demo-hotkey: GREEN/FIRED`
#   ※ ラウンド1で「5s では押し切れず発火確認不能」だったため既定 30s。追加時間は
#     KEXE に `wait:<秒>` を渡す（例: bash demo-hotkey.sh wait:60 → 下の RUN_ARGS 経由）。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindHotKeyDemoDebugExecutable/bindHotKeyDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-hotkey.log"
mkdir -p "$LOG_DIR"
: >"$LOG"

# 第1引数が wait:<秒> のときはそのまま kexe へ渡す。無ければ既定 30s。
RUN_ARGS=()
if [ $# -ge 1 ] && [[ "$1" == wait:* ]]; then RUN_ARGS+=("$1"); else RUN_ARGS+=("wait:30"); fi

log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindHotKeyDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

log ""
log "== NSApp（Accessory）起動 + 登録 + 発火待ち（${RUN_ARGS[0]}） =="
"$KEXE" "${RUN_ARGS[@]}" 2>&1 | tee -a "$LOG"

log ""
# 発火マーカーは "HOTKEY FIRED count="（案内文の "HOTKEY FIRED" 語との混同回避）。
if grep -q "HOTKEY FIRED count=" "$LOG"; then
  log "demo-hotkey: GREEN/FIRED（発火確認・緑確定）"
elif grep -q "REGISTERED" "$LOG" && grep -q "handlerRef=true" "$LOG" && grep -q "NSApp launched" "$LOG"; then
  log "demo-hotkey: HEADLESS-GREEN（NSApp 起動 + 登録成功 + ハンドラ生存。発火は実行中に ⌥⌘⇧H を押して GREEN/FIRED に）"
else
  log "demo-hotkey: RED（NSApp 起動 or 登録が失敗。ログの FAIL 行を参照・GUI セッション外かキー衝突を疑う）"
  exit 1
fi
