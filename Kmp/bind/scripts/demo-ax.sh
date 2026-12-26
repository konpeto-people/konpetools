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
# ラウンド4要点（macOS 27.3 で許可モデル分割）: 一般 AX アプリの許可先は「アクセシビリティ」
# ではなく **「システムとアプリ保護のオーバーライド」**。--prompt の要求は Recently Requested に
# 記録されるだけ（ダイアログは出ない）。.app 化（bundle-axdemo.sh）は依然前提。
# アプリは ~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log へ自己ログする（open 起動で stdout が
# 取れないため。このスクリプトが行番号スライスで今回の run だけを検査する）。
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

# ---- --grant-help: 許可出し手順（ラウンド4・macOS 27.3 正解フロー）----
# 27.3 で AX 許可が分割された（司会調査・kb-kotlin-native.md）:
#   「アクセシビリティ」= 支援技術専用（一般 AX アプリは要求しても一切出ない）
#   「システムとアプリ保護のオーバーライド」= 一般 AX アプリの許可先（Add App 可・scoped）
# prompt=true のダイアログは 27.3 では出ない。要求は Recently Requested に記録されるだけ。
if [ "$MODE" = "help" ]; then
  echo "■ AX 許可の出し方（macOS 27.3・System & App Protection Override 経由）"
  echo ""
  echo "  27.3 で許可先が分割された。**「アクセシビリティ」ペインは支援技術専用**で、"
  echo "  ウィンドウマネージャ等の一般 AX アプリは要求してもあの一覧に一切出ない"
  echo "  （これまで「一覧に出ない」の真因。コード/バンドルのバグではなかった）。"
  echo "  許可先は **「システムとアプリ保護のオーバーライド」**（英語: System & App Protection Override）。"
  echo ""
  echo "  1. **Terminal.app** でバンドル作成（未作成なら）:"
  echo "       bash Kmp/bind/scripts/bundle-axdemo.sh"
  echo "  2. 要求を出す（27.3 では**ダイアログは出ない。要求が Recently Requested に記録されるだけ**で正常）:"
  echo "       open Kmp/bind/build/bundle/KonpeAxDemo.app --args --prompt"
  echo "       tail -3 ~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log   # trusted=false と出れば要求は記録された"
  echo "  3. オーバーライド設定を開く（下の open で自動で開きます。飛べなければ"
  echo "       システム設定 → プライバシーとセキュリティ →「システムとアプリ保護のオーバーライド」を手動で）:"
  echo "       ・**＋** ボタン → **Recently Requested** に KonpeAxDemo が出ていればそれを選択"
  echo "         （出ていなければ **Add App** で次を選択）:"
  echo "         $(cd "$BIND_DIR" && pwd)/build/bundle/KonpeAxDemo.app"
  echo "  4. 付与範囲を選ぶ（スコープはターゲット単位。デモの座標読みには TextEdit で十分）:"
  echo "       ・**Choose Apps**（推奨・最小権限）→ リストに「テキストエディット」を追加 →"
  echo "         各アプリのメニューを **At Any Time**（毎回許可作業をしたくなければ）→ 追加"
  echo "       ・広域（本番相当）は **Override System Protections / Bypass System Protections**"
  echo "         → 全カテゴリの OK を押して『Allow System & App Protection Override』→ パスワード認証"
  echo "  5. アプリは**起動し直す**と判定が通る（常駐しないので再起動作業は不要）。再実行:"
  echo "       bash Kmp/bind/scripts/demo-ax.sh"
  echo "     → ログに 'focused window (AX 左上原点): ...' 行が出れば緑"
  echo ""
  echo "  ※ TCC はアプリの bundle ID + 署名 ID に紐付く（app.konpeto.konpetools.axdemo・ad-hoc）。"
  echo "    本番 ID app.konpeto.konpetools は流用禁止（許可が壊れる・kb-signing-tcc/D-2）。"
  echo "    なお 27.3 の分割で**既存の許可はすべて保持**される（Apple 公式）。本番の既存許可は無事。"
  echo "  ※ 深いリンク: 27.3/26C62 実測レポート（WinPin）では下リンク1が Override ペインに"
  echo "    直行できると報告あり。飛べなければ手順 3 の手動移動へ（旧 Accessibility リンクは補足）:"
  echo "      1) x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_Accessibility"
  echo "      2) x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility（旧・着地は実機確認）"
  echo "  ※ 設定を開きます..."
  open "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_Accessibility" \
    || open "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility" || true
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
    log "  → macOS 27.3 では 'bash Kmp/bind/scripts/demo-ax.sh --grant-help' の 3〜4（**システムとアプリ保護のオーバーライド** ペインで ＋/Add App → Choose Apps）へ。'アクセシビリティ' ペインには出ません（支援技術専用）"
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
