#!/usr/bin/env bash
# デモ ②（AX focused window・ラウンド2）検証: ビルド → TextEdit 起動 → frontmost / TextEdit
# 宛て読み取り → ログ。
#
# 使い方:
#   bash Kmp/bind/scripts/demo-ax.sh              # 通常検証（権限があれば座標、無ければ -25211 の正常経路）
#   bash Kmp/bind/scripts/demo-ax.sh --grant-help # 許可の出し方を表示 + 設定ペインを開く（実行はしない）
#
# ★必ず **Terminal.app などの GUI ターミナルから実行**すること。
#   TCC のエントリは「実行主体（ターミナルアプリ）の bundle ID + 署名」に紐付く
#   （kb-signing-tcc と同じ壁）。開発シェル直実行は責任親が不定で許可が出ない。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindAxDemoDebugExecutable/bindAxDemo.kexe"
LOG_DIR="$BIND_DIR/build/p1-logs"
LOG="$LOG_DIR/demo-ax.log"

# ---- --grant-help: 許可出し手順（macOS 27 実機判明版）----
# 現行 macOS のアクセシビリティ設定ペインには **「＋ボタンが無く」**、
# 「アクセスを要求したアプリ」だけがリストに出る仕様。したがって
# **まずアプリ側に要求（AXIsProcessTrustedWithOptions prompt=true）を出させて
# エントリを生やす**のが正しい手順（既存 KonpeTools もこの経路で許可済み）。
if [ "${1:-}" = "--grant-help" ]; then
  echo "■ アクセシビリティ許可の出し方（macOS 27 実機判明・＋ボタン無し仕様）"
  echo ""
  echo "  1. **このスクリプトを実行しているのと同じ Terminal.app** で次を実行（要求プロンプトを出す）:"
  echo "       (cd Kmp && ./gradlew :bind:linkBindAxDemoDebugExecutableMacosArm64 --no-daemon)  # 未ビルドなら"
  echo "       Kmp/bind/build/bin/macosArm64/bindAxDemoDebugExecutable/bindAxDemo.kexe --prompt"
  echo "     → TCC に「アクセスを要求したアプリ」としてエントリが生える（プロンプトに"
  echo "       『システム設定を開く』が出ればそこから、出なければ下記の深いリンクへ）"
  echo "  2. システム設定 → プライバシーとセキュリティ → アクセシビリティ →"
  echo "     一覧に出た **Terminal.app（ターミナルアプリ）** のトグルを ON"
  echo "  3. ターミナルアプリを**終了して再起動**（既存プロセスは古い判定を引きずる）"
  echo "  4. 再実行: bash Kmp/bind/scripts/demo-ax.sh"
  echo "     → 'focused window (AX 左上原点): ...' 行が出れば緑"
  echo ""
  echo "  ※ TCC は実行主体（ターミナル）の bundle ID + 署名に紐付く。開発シェル直実行は不可。"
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
  log "demo-ax: PERMISSION-PENDING（-25211 = 権限なしの正常経路）"
  log "  → 許可出しは 'bash Kmp/bind/scripts/demo-ax.sh --grant-help'（まず --prompt で要求 → トグル ON → ターミナル再起動）"
  exit 0
else
  log "demo-ax: RED（想定外の結果。ログを確認）"
  exit 1
fi
