#!/usr/bin/env bash
# デモ ②（AX・ラウンド3）検証: **.app バンドル経由（既定）** / kexe 直実行（フォールバック）。
#
# 使い方:
#   bash Kmp/bind/scripts/demo-ax.sh              # 既定: KonpeAxDemo.app を open して --prompt+読み取り
#   bash Kmp/bind/scripts/demo-ax.sh --grant-help # 許可出し手順表示 + 設定ペインを開く（実行しない）
#   bash Kmp/bind/scripts/demo-ax.sh --kexe       # kexe 直実行フォールバック（ラウンド2までの形）
#
# ★必ず **Terminal.app などの GUI ターミナルから実行**すること（kb-signing-tcc と同じ壁）。
#
# ラウンド3の要点: kexe 直実行では TCC が要求主体を登録できない（実機反馈の最有力）。
# KonpeAxDemo.app（bundle ID app.konpeto.konpetools.axdemo・LSUIElement・ad-hoc 署名）を
# `open --args --prompt` で起動し、要求を TCC に出す。open 起動は stdout が取れないため、
# アプリは ~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log へ自己ログする（このスクリプトが検査）。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindAxDemoDebugExecutable/bindAxDemo.kexe"
APP="$BIND_DIR/build/bundle/KonpeAxDemo.app"
APP_LOG="$HOME/Library/Logs/KonpeAxDemo/KonpeAxDemo.log"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-ax.log"

MODE="app"
if [ "${1:-}" = "--grant-help" ]; then MODE="help"; fi
if [ "${1:-}" = "--kexe" ]; then MODE="kexe"; fi

# ---- --grant-help: 許可出し手順（ラウンド3・.app 要求先出しフロー）----
if [ "$MODE" = "help" ]; then
  echo "■ アクセシビリティ許可の出し方（ラウンド3・.app 経由）"
  echo ""
  echo "  macOS 27 の設定ペインに＋ボタンは無い。「アクセスを要求したアプリ」だけが一覧に出る。"
  echo "  kexe 直実行では TCC が要求主体を登録できないため、**.app として要求を出す**。"
  echo ""
  echo "  1. **Terminal.app** でバンドル作成（未作成なら）:"
  echo "       bash Kmp/bind/scripts/bundle-axdemo.sh"
  echo "  2. 要求を出す（LSUIElement なので Dock にも出ず自動終了する）:"
  echo "       open Kmp/bind/build/bundle/KonpeAxDemo.app --args --prompt"
  echo "       tail -5 ~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log   # trusted=false と出れば要求は出た"
  echo "  3. システム設定 → プライバシーとセキュリティ → アクセシビリティ →"
  echo "     一覧に出た **KonpeAxDemo** のトグルを ON"
  echo "     （※一覧に出るか自体が本次数の実機検証対象。出なければ下記ログと bundle ID/署名を確認）"
  echo "  4. 再起動不要（アプリは毎回起動し直す形）。再実行:"
  echo "       bash Kmp/bind/scripts/demo-ax.sh"
  echo "     → ログに 'focused window (AX 左上原点): ...' 行が出れば緑"
  echo ""
  echo "  ※ TCC はアプリの bundle ID + 署名 ID に紐付く（app.konpeto.konpetools.axdemo・ad-hoc）。"
  echo "    本番 ID app.konpeto.konpetools は流用禁止（許可が壊れる・kb-signing-tcc/D-2）。"
  echo "  ※ 設定ペインを開きます..."
  open "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility" || true
  exit 0
fi

mkdir -p "$LOG_DIR"
: >"$LOG"
log() { echo "$@" | tee -a "$LOG"; }

log "== build =="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindAxDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 |
  tail -n 3 | tee -a "$LOG"

# TextEdit を裏起動（読み取り対象。起動済みならそのまま）。
open -g -a TextEdit 2>/dev/null || log "TextEdit 起動できず — frontmost のみで続行"
sleep 1

# 判定関数: 指定ログテキストを見て GREEN / PERMISSION-PENDING / RED を出す。
verdict() {
  local src="$1"
  if grep -q "focused window (AX 左上原点)" "$src"; then
    log "demo-ax: GREEN（座標取得できた）"
    return 0
  elif grep -q "trusted=false" "$src" || grep -q "kAXErrorAPIDisabled" "$src"; then
    log "demo-ax: PERMISSION-PENDING（要求はエラーなく出た／権限なしの正常経路）"
    log "  → 一覧に **KonpeAxDemo** が出たかは**実機確認待ち**。出していれば 'bash Kmp/bind/scripts/demo-ax.sh --grant-help' の 3→4 へ"
    return 0
  else
    log "demo-ax: RED（想定外の結果。ログを確認）"
    return 1
  fi
}

if [ "$MODE" = "app" ]; then
  # ---- .app 経由（既定）----
  if [ ! -d "$APP" ]; then
    log "-- KonpeAxDemo.app が無いので bundle-axdemo.sh で作成"
    bash "$BIND_DIR/scripts/bundle-axdemo.sh" 2>&1 | tail -n 4 | tee -a "$LOG"
  fi

  # 今回の run だけを切り出すため、起動前の行数を覚えておく（ログは追記式・未作成時は 0）。
  BEFORE=$( (wc -l <"$APP_LOG") 2>/dev/null || echo 0)
  log ""
  log "== open KonpeAxDemo.app --args --prompt app:com.apple.TextEdit leaks:200 =="
  open "$APP" --args --prompt app:com.apple.TextEdit leaks:200

  # アプリは自分でログを書いて終了する（LSUIElement・NSApp.run なし）。完了を最大 120s 待つ。
  for _ in $(seq 1 60); do
    sleep 2
    if ! pgrep -x KonpeAxDemo >/dev/null 2>&1; then break; fi
  done
  tail -n +"$((BEFORE + 1))" "$APP_LOG" >>"$LOG" 2>/dev/null || log "アプリログが未作成（アプリが起動できていない？）"
  log ""
  verdict "$LOG"
else
  # ---- kexe 直実行（フォールバック・ラウンド2まで形）----
  log ""
  log "== kexe 直実行 1) frontmost 宛て =="
  "$KEXE" leaks:200 2>&1 | tee -a "$LOG"
  log ""
  log "== kexe 直実行 2) TextEdit 宛て（bundle id 名指し） =="
  "$KEXE" app:com.apple.TextEdit leaks:200 2>&1 | tee -a "$LOG"
  log ""
  verdict "$LOG"
fi
