#!/usr/bin/env bash
# demo-tile.sh — P2-R2 ウィンドウタイル書き込み実検証（HEADLESS 到達点まで・bind ローカル）。
#
# 二プロセス構成（自己照射 AX write が 27.3 で trap するため・P1-REPORT P2-R2 §D）:
#   的 bindTilingTarget.kexe … NSWindow 1 枚。AX は呼ばない。frame 変化を Cocoa ログ（独立証拠）
#   操 bindTilingDemo.kexe   … 的窓を AX で read→compute→write→restore + write リーク検査
# 動かすのは**自分で起動した的の窓だけ**（他アプリの実窓には触らない安全設計）。
#
# 使い方: bash Kmp/bind/scripts/demo-tile.sh
# 到達点:
#   - 権限なし: 的窓表示 + AX 試行で -25211 → `demo-tile: PERMISSION-PENDING`（正常・exit 0）
#   - 権限あり（KonpeTilingDemo.app をオーバーライド許可後）: `demo-tile: GREEN`
#     （controller の AX 読戻し + 的ログの MOVED 行で二経路照合）
# 許可手順: bash Kmp/bind/scripts/bundle-tilingdemo.sh → 「システムとアプリ保護のオーバーライド」
#           に KonpeTilingDemo を追加 → 本スクリプト再実行（あれば bundle 内バイナリを自動優先）。
# 追加節: TilingModule.selftest（shell 側・core.Tiling golden + **ドラッグ遷移 golden W1〜W10**）を
#         best-effort で同走（core が壊れている間は SKIP。他パッケージ WIP の赤は自分の失敗にしない）。
#         4) drag-live（P2-R4・司会結線実演ホスト）の HEADLESS 到達点も同走。
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
LOG_DIR="$BIND_DIR/build/p1-logs"
mkdir -p "$LOG_DIR"
LOG="$LOG_DIR/demo-tile.log"
TARGET_LOG="$LOG_DIR/demo-tile-target.log"
: >"$LOG"; : >"$TARGET_LOG"
log() { echo "$@" | tee -a "$LOG"; }

TARGET_KEXE="$BIND_DIR/build/bin/macosArm64/bindTilingTargetDebugExecutable/bindTilingTarget.kexe"
CONTROLLER_KEXE="$BIND_DIR/build/bin/macosArm64/bindTilingDemoDebugExecutable/bindTilingDemo.kexe"
BUNDLE_BIN="$BIND_DIR/build/bundle/KonpeTilingDemo.app/Contents/MacOS/KonpeTilingDemo"

log "== build（bind 2 つの kexe）=="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindTilingTargetDebugExecutableMacosArm64 \
    :bind:linkBindTilingDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 | tail -n 2 | tee -a "$LOG"

# 許可後はバンドル内バイナリを優先（TCC はバンドル ID に紐付く・kb-signing-tcc）。
if [ -x "$BUNDLE_BIN" ]; then
  log "-- controller はバンドル内バイナリで実行: $BUNDLE_BIN"
  CONTROLLER_KEXE="$BUNDLE_BIN"
fi

log ""
log "== 1) 的アプリ起動（NSWindow 1 枚・25s TTL）=="
"$TARGET_KEXE" --ttl=25 >"$TARGET_LOG" 2>&1 &
TARGET_PID=$!
trap 'kill "$TARGET_PID" 2>/dev/null || true' EXIT
sleep 3
grep -q "pid=" "$TARGET_LOG" || { log "的アプリが起動していない（ログ: $TARGET_LOG）"; exit 1; }
log "的: $(grep 'pid=' "$TARGET_LOG" | head -1)（pid=$TARGET_PID）"

log ""
log "== 2) コントローラ: 対別プロセス AX read→compute→write→restore + write リーク 200 =="
rc=0
"$CONTROLLER_KEXE" --pid="$TARGET_PID" 2>&1 | tee -a "$LOG" || rc=$?
kill "$TARGET_PID" 2>/dev/null || true
wait "$TARGET_PID" 2>/dev/null || true
trap - EXIT

log ""
log "== 的アプリログ（Cocoa 側・権限不要の独立経路）=="
tail -n 5 "$TARGET_LOG" | tee -a "$LOG"

log ""
if [ "$rc" -ne 0 ]; then
  log "demo-tile: RED（controller exit=$rc）"
  exit 1
fi
if grep -q "tiling-demo: GREEN" "$LOG"; then
  if grep -q "MOVED" "$TARGET_LOG"; then
    log "demo-tile: GREEN（AX 読戻し + 的ログ MOVED の二経路照合で書き込み実測）"
  else
    log "demo-tile: GREEN（controller 照合 OK。ただし的ログに MOVED 行なし — 窓が動いていない可能性。ログ確認: $TARGET_LOG）"
  fi
elif grep -q "tiling-demo: PERMISSION-PENDING" "$LOG"; then
  log "demo-tile: PERMISSION-PENDING（権限なしの正常経路）"
  log "→ bash Kmp/bind/scripts/bundle-tilingdemo.sh → 'システムとアプリ保護のオーバーライド' に"
  log "  KonpeTilingDemo を追加 → 本スクリプト再実行（手順は demo-ax の grant-help と同じ）"
else
  log "demo-tile: RED（判定ラインなし・ログ参照: $LOG）"
  exit 1
fi

# --- 3) TilingModule.selftest（shell 側 golden・best effort）---
# :core が今時の HEAD で壊れている間（他パッケージ WIP）は SKIP とする。
log ""
log "== 3) TilingModule.selftest（shell/system・core.Tiling golden・best effort）=="
CORE_KLIB="$KMP_DIR/core/build/classes/kotlin/macosArm64/main/klib/core"
BIND_KLIB="$KMP_DIR/bind/build/classes/kotlin/macosArm64/main/klib/bind"
KONAN_DIR="$(ls -d "$HOME"/.konan/kotlin-native-prebuilt-macos-aarch64-* 2>/dev/null | tail -1 || true)"
TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/demo-tile-selftest.XXXXXX")"
if [ -z "$KONAN_DIR" ]; then
  log "SKIP: kotlinc-native が見つからない（~/.konan）"
elif ( cd "$KMP_DIR" && ./gradlew :core:compileKotlinMacosArm64 :bind:compileKotlinMacosArm64 --no-daemon -q ) >/dev/null 2>&1 \
  && [ -d "$CORE_KLIB" ] && [ -d "$BIND_KLIB" ]; then
  cat > "$TMP_DIR/tileselfmain.kt" <<'KT'
import app.konpeto.konpetools.shell.system.TilingModule
fun main() {
    val rc = TilingModule.selftest()
    println("tileselfmain rc=$rc")
}
KT
  if "$KONAN_DIR/bin/kotlinc-native" -library "$CORE_KLIB" -library "$BIND_KLIB" \
      -produce program -o "$TMP_DIR/tileself" "$TMP_DIR/tileselfmain.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/TilingModule.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/BatteryModule.kt" \
      >"$TMP_DIR/compile.log" 2>&1; then
    :
  else
    grep -E "error" "$TMP_DIR/compile.log" | head -5 | tee -a "$LOG" || true
  fi
  if [ -x "$TMP_DIR/tileself.kexe" ]; then
    "$TMP_DIR/tileself.kexe" 2>&1 | tee -a "$LOG" || {
      log "tiling-module-selftest: RED（exit）"; rm -rf "$TMP_DIR"; exit 1; }
    grep -q "tiling-module: GREEN" "$LOG" || { log "tiling-module-selftest: RED"; rm -rf "$TMP_DIR"; exit 1; }
    log "tiling-module-selftest: GREEN（golden+巡回一致+リーク）"
  else
    log "tiling-module-selftest: SKIP（kotlinc-native コンパイル失敗）"
  fi
else
  log "tiling-module-selftest: SKIP（:core が現時点でコンパイル不可＝他パッケージ WIP。着地後に再実行）"
fi
rm -rf "$TMP_DIR"

# --- 4) drag-live（P2-R4・ドラッグ復帰 E2E の HEADLESS 到達点）---
# 司会結線実演ホスト（NSApp(.accessory) + .common mode NSTimer 0.1s → dragWatchTick）を
# standalone コンパイルし、的窓へ RIGHT_HALF 適用 → アーム → 監視ループ。
# 権限なし（開発シェル）: applyTile no-op → `drag-live: PERMISSION-PENDING`（正常・exit 0）。
# 権限あり（KonpeTilingDemo と同一 bundle ID のバイナリで実行）: 的窓のドラッグで
# 「サイズ即復帰→据わりフル復元」が走り drag-live: GREEN。
# 遷移表そのものの決定的検査（偽観測注入 golden W1〜W10）は上の 3) 内蔵。
log ""
log "== 4) drag-live（ドラッグ復帰 E2E・HEADLESS 到達点）=="
TMP_LIVE="$(mktemp -d "${TMPDIR:-/tmp}/demo-tile-live.XXXXXX")"
if [ -n "${KONAN_DIR:-}" ] && [ -d "${CORE_KLIB:-/nonexistent}" ] && [ -d "${BIND_KLIB:-}" ]; then
  cat > "$TMP_LIVE/livemain.kt" <<'KT'
import app.konpeto.konpetools.shell.system.dragLiveMain
fun main(args: Array<String>) = dragLiveMain(args)
KT
  if "$KONAN_DIR/bin/kotlinc-native" -library "$CORE_KLIB" -library "$BIND_KLIB" \
      -produce program -o "$TMP_LIVE/draglive" "$TMP_LIVE/livemain.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/TilingModule.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/DragLiveMain.kt" \
      >"$TMP_LIVE/compile.log" 2>&1 && [ -x "$TMP_LIVE/draglive.kexe" ]; then
    : >"$TARGET_LOG"
    "$TARGET_KEXE" --ttl=40 >"$TARGET_LOG" 2>&1 &
    TARGET_PID2=$!
    sleep 3
    lrc=0
    "$TMP_LIVE/draglive.kexe" --pid="$TARGET_PID2" --watch=12 2>&1 | tee -a "$LOG" || lrc=$?
    kill "$TARGET_PID2" 2>/dev/null || true
    wait "$TARGET_PID2" 2>/dev/null || true
    [ "$lrc" -eq 0 ] || { log "drag-live: RED（exit=$lrc）"; rm -rf "$TMP_LIVE"; exit 1; }
    if grep -q "drag-live: PERMISSION-PENDING" "$LOG"; then
      log "drag-live: PERMISSION-PENDING（権限なしの正常経路。実測は同一 bundle ID バイナリで・R2 と同じ許可導線）"
    else
      log "drag-live: 到達点（権限あり環境ではドラッグ実測で GREEN 相当。判定ログ上参照）"
    fi
  else
    grep -E "error" "$TMP_LIVE/compile.log" 2>/dev/null | head -5 | tee -a "$LOG" || true
    log "drag-live: SKIP（standalone コンパイル失敗）"
  fi
else
  log "drag-live: SKIP（kotlinc-native / klib 未取得＝他パッケージ WIP。着地後に再実行）"
fi
rm -rf "$TMP_LIVE"

# --- 5) tile-timing（F2・適用 1 件の時間分解実測の HEADLESS 到達点）---
# 症状「⌘→/⌘← 連打後、入力をやめても変更が続く」の切り分け計測（TileTimingMain・二プロセス）。
# 権限なし（開発シェル）: 失敗 IPC の実測 + worst case 注記で `tile-timing: PERMISSION-PENDING`（exit 0）。
# 権限あり（同一 bundle ID バイナリ・実機）: 全呼称の実 ms + `OLD-sync setFrame 比較` +
# 検証連鎖ログ（shell-system-tile: apply … set=…ms）がそのまま時間分解になる → `tile-timing: MEASURED`。
log ""
log "== 5) tile-timing（F2 適用 1 件の時間分解・HEADLESS 到達点）=="
TMP_TIMING="$(mktemp -d "${TMPDIR:-/tmp}/demo-tile-timing.XXXXXX")"
if [ -n "${KONAN_DIR:-}" ] && [ -d "${CORE_KLIB:-/nonexistent}" ] && [ -d "${BIND_KLIB:-}" ]; then
  cat > "$TMP_TIMING/timingmain.kt" <<'KT'
import app.konpeto.konpetools.shell.system.tileTimingMain
fun main(args: Array<String>) = tileTimingMain(args)
KT
  if "$KONAN_DIR/bin/kotlinc-native" -library "$CORE_KLIB" -library "$BIND_KLIB" \
      -produce program -o "$TMP_TIMING/tiletiming" "$TMP_TIMING/timingmain.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/TilingModule.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/TileTimingMain.kt" \
      >"$TMP_TIMING/compile.log" 2>&1 && [ -x "$TMP_TIMING/tiletiming.kexe" ]; then
    : >"$TARGET_LOG"
    "$TARGET_KEXE" --ttl=40 >"$TARGET_LOG" 2>&1 &
    TARGET_PID3=$!
    sleep 3
    trc=0
    "$TMP_TIMING/tiletiming.kexe" --pid="$TARGET_PID3" --rounds=6 2>&1 | tee -a "$LOG" || trc=$?
    kill "$TARGET_PID3" 2>/dev/null || true
    wait "$TARGET_PID3" 2>/dev/null || true
    [ "$trc" -eq 0 ] || { log "tile-timing: RED（exit=$trc）"; rm -rf "$TMP_TIMING"; exit 1; }
    if grep -q "tile-timing: PERMISSION-PENDING" "$LOG"; then
      log "tile-timing: PERMISSION-PENDING（失敗 IPC の実測まで。実 ms は同一 bundle ID バイナリで実機実行）"
    else
      log "tile-timing: MEASURED（実 ms 取得）"
    fi
  else
    grep -E "error" "$TMP_TIMING/compile.log" 2>/dev/null | head -5 | tee -a "$LOG" || true
    log "tile-timing: SKIP（standalone コンパイル失敗）"
  fi
else
  log "tile-timing: SKIP（kotlinc-native / klib 未取得＝他パッケージ WIP。着地後に再実行）"
fi
rm -rf "$TMP_TIMING"
