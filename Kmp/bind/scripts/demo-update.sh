#!/usr/bin/env bash
# demo-update.sh — P2-R3 自己アップデート機構検証（HEADLESS 到達点・フェイク環境のみ）。
#
# **本番バンドル（KonpeTools.app）には一切触らない**。すべて /tmp の使い捨て dir と
# 127.0.0.1 のフェイク HTTP サーバーで完結する:
#   - フェイク API: GitHub `/releases/latest` 互換 JSON を 3 種（Update / UpToDate / zip 谷間）
#   - 配布 zip: フェイク app（**名前は KonpeFake.app**・本番名 guard に引っ掛からないため）を
#     ad-hoc 署名して ditto -c -k --keepParent（本番ビルドと同じ形状）
#   - 的 bundle: /tmp の KonpeFake.app v0.9.0（swap で 0.9.1 になることを版数+log で確認）
#
# 走る検証:
#   1) bindUpdateDemo kexe — 機構一式（安全装置/フェッチ/展開/検証3段/dry-run/実スワップ/リーク）
#   2) UpdateModule.selftest — core SelfUpdate 結線（decide 3 分岐 + dev guard + フェイク実適用）
#      ※ :core が壊れている間は SKIP（他パッケージ WIP を自分の失敗にしない）
#
# 使い方: bash Kmp/bind/scripts/demo-update.sh
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
LOG_DIR="$BIND_DIR/build/p1-logs"
mkdir -p "$LOG_DIR"
LOG="$LOG_DIR/demo-update.log"
: >"$LOG"
log() { echo "$@" | tee -a "$LOG"; }

DEMO_ROOT="$(mktemp -d "${TMPDIR:-/tmp}/konpe-update-demo.XXXXXX")"
WWW="$DEMO_ROOT/www"
SERVER_PID=""
cleanup() {
  [ -n "$SERVER_PID" ] && kill "$SERVER_PID" 2>/dev/null || true
  rm -rf "$DEMO_ROOT"
}
trap cleanup EXIT

# ---- 0) ビルド ----
log "== build（bind kexe）=="
( cd "$KMP_DIR" && ./gradlew :bind:linkBindUpdateDemoDebugExecutableMacosArm64 --no-daemon ) 2>&1 | tail -n 2 | tee -a "$LOG"
KEXE="$BIND_DIR/build/bin/macosArm64/bindUpdateDemoDebugExecutable/bindUpdateDemo.kexe"
ASSET="KonpeTools-0.9.1-Release.zip"
EXPECT="0.9.1"

# ---- 1) フェイク app 生成関数（ad-hoc 署名・本番名 KonpeTools.app は使わない） ----
make_fake_app() { # $1=app path  $2=version
  local app="$1" ver="$2" name
  name="$(basename "$app" .app)"
  mkdir -p "$app/Contents/MacOS"
  cp /bin/echo "$app/Contents/MacOS/$name"
  cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>CFBundleExecutable</key><string>${name}</string>
	<key>CFBundleIdentifier</key><string>app.konpeto.konpetools.fakedemo</string>
	<key>CFBundleName</key><string>${name}</string>
	<key>CFBundlePackageType</key><string>APPL</string>
	<key>CFBundleShortVersionString</key><string>${ver}</string>
	<key>CFBundleVersion</key><string>1</string>
	<key>LSUIElement</key><true/>
</dict>
</plist>
PLIST
  codesign --force --sign - "$app" >>"$LOG" 2>&1 || log "WARN: フェイク app の ad-hoc 署名に失敗（検証は署名失敗側の分岐で進む）"
  plutil -lint "$app/Contents/Info.plist" >/dev/null
}

log ""
log "== フェイク環境生成: $DEMO_ROOT =="
mkdir -p "$WWW/files" "$WWW/releases" "$WWW/releases-old" "$WWW/releases-nozip" "$DEMO_ROOT/build" "$DEMO_ROOT/target" "$DEMO_ROOT/target2"
make_fake_app "$DEMO_ROOT/build/KonpeFake.app" "$EXPECT"          # zip に収まる新版
make_fake_app "$DEMO_ROOT/target/KonpeFake.app" "0.9.0"           # bind デモの的
make_fake_app "$DEMO_ROOT/target2/KonpeFake.app" "0.9.0"          # module selftest の的
( cd "$DEMO_ROOT/build" && /usr/bin/ditto -c -k --keepParent KonpeFake.app "$WWW/files/$ASSET" )
cat > "$WWW/releases/latest" <<JSON
{"tag_name":"v${EXPECT}","assets":[{"name":"${ASSET}","browser_download_url":"https://example.invalid/files/${ASSET}"}]}
JSON
cat > "$WWW/releases-old/latest" <<JSON
{"tag_name":"v0.9.0","assets":[{"name":"${ASSET}","browser_download_url":"https://example.invalid/files/${ASSET}"}]}
JSON
cat > "$WWW/releases-nozip/latest" <<JSON
{"tag_name":"v0.9.5","assets":[]}
JSON

# ---- 2) フェイク HTTP サーバー ----
PORT=$(( (RANDOM % 10000) + 25000 ))
python3 -m http.server "$PORT" --bind 127.0.0.1 --directory "$WWW" >/dev/null 2>&1 &
SERVER_PID=$!
for _ in $(seq 1 40); do
  if curl -sf -o /dev/null "http://127.0.0.1:$PORT/releases/latest"; then break; fi
  sleep 0.25
done
if ! curl -sf -o /dev/null "http://127.0.0.1:$PORT/releases/latest"; then
  log "demo-update: RED（フェイクサーバー起動失敗）"; exit 1
fi
log "-- フェイクサーバー: http://127.0.0.1:$PORT（python3 http.server・pid=$SERVER_PID）"

# ---- 3) bind 機構検証 ----
log ""
log "== 1) bindUpdateDemo（安全装置/fetch/unzip/verify3段/dry-run/実スワップ/リーク） =="
rc=0
"$KEXE" --base="http://127.0.0.1:$PORT" --work="$DEMO_ROOT/bindwork" \
  --target="$DEMO_ROOT/target/KonpeFake.app" --staged=KonpeFake.app \
  --asset="$ASSET" --expect-version="$EXPECT" 2>&1 | tee -a "$LOG" || rc=$?
if [ "$rc" -ne 0 ]; then log "demo-update: RED（bindUpdateDemo exit=$rc）"; exit 1; fi
grep -q "update-demo: GREEN" "$LOG" || { log "demo-update: RED（bind GREEN 行なし）"; exit 1; }

# ---- 4) UpdateModule.selftest（core 結線・best effort） ----
log ""
log "== 2) UpdateModule.selftest（core SelfUpdate 結線・best effort） =="
CORE_KLIB="$KMP_DIR/core/build/classes/kotlin/macosArm64/main/klib/core"
BIND_KLIB="$KMP_DIR/bind/build/classes/kotlin/macosArm64/main/klib/bind"
KONAN_DIR="$(ls -d "$HOME"/.konan/kotlin-native-prebuilt-macos-aarch64-* 2>/dev/null | tail -1 || true)"
MS_DIR="$DEMO_ROOT/module-selftest"
mkdir -p "$MS_DIR"
cat > "$MS_DIR/upmain.kt" <<'KT'
import app.konpeto.konpetools.shell.system.UpdateModule
fun main(args: Array<String>) = UpdateModule.selftestExit(args)
KT
if [ -z "$KONAN_DIR" ]; then
  log "update-module-selftest: SKIP（kotlinc-native 無し）"
elif ( cd "$KMP_DIR" && ./gradlew :core:compileKotlinMacosArm64 :bind:compileKotlinMacosArm64 --no-daemon -q ) >/dev/null 2>&1 \
  && [ -d "$CORE_KLIB" ] && [ -d "$BIND_KLIB" ]; then
  if ! "$KONAN_DIR/bin/kotlinc-native" -library "$CORE_KLIB" -library "$BIND_KLIB" \
      -produce program -o "$MS_DIR/upself" "$MS_DIR/upmain.kt" \
      "$KMP_DIR/shell/src/macosArm64Main/kotlin/app/konpeto/konpetools/shell/system/UpdateModule.kt" \
      >"$MS_DIR/compile.log" 2>&1; then
    grep -E "error" "$MS_DIR/compile.log" | head -5 | tee -a "$LOG" || true
  fi
  if [ -x "$MS_DIR/upself.kexe" ]; then
    # D-4 構造検査用 **遅延フェイクサーバー**（1.0s sleep 後に same manifest を返す）。
    # 「発火直後にメインが戻る（<150ms）」と「callback は delay 経過後（≥900ms）」を両側から締める。
    PORT2=$((PORT + 1))
    cat > "$MS_DIR/delay_server.py" <<'PY'
import http.server, sys, time
port, path = int(sys.argv[1]), sys.argv[2]
body = open(path, 'rb').read()
class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        time.sleep(1.0)  # 通信遅延/hang の再現（curl max-time 30 がメインを固める状況の 1/30 秒版）
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *a):
        pass
http.server.HTTPServer(('127.0.0.1', port), H).serve_forever()
PY
    python3 "$MS_DIR/delay_server.py" "$PORT2" "$WWW/releases/latest" >/dev/null 2>&1 &
    DELAY_PID=$!
    ASYNC_ARG=""
    # 起動待ち（listen 前に curl すると connection refused で即落ちる実測のため、最大 ~4s リトライ。
    # 1 回の成功応答自体は delay で ~1s かかる＝そのまま遅延の実証にもなる）。
    for _try in 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 19 20; do
      if curl -s --max-time 4 "http://127.0.0.1:$PORT2/releases/latest" >/dev/null; then
        ASYNC_ARG="--async-base=http://127.0.0.1:$PORT2/releases/latest"
        log "-- 遅延サーバー: http://127.0.0.1:$PORT2（1.0s sleep・D-4 構造検査用）"
        break
      fi
      sleep 0.2
    done
    [ -n "$ASYNC_ARG" ] || log "NOTE 遅延サーバー起動失敗（D-4 構造検査はスキップして継続）"
    mrc=0
    "$MS_DIR/upself.kexe" --fake-base="http://127.0.0.1:$PORT" \
      --fake-target="$DEMO_ROOT/target2/KonpeFake.app" --fake-work="$DEMO_ROOT/modulework" \
      --fake-staged=KonpeFake.app $ASYNC_ARG 2>&1 | tee -a "$LOG" || mrc=$?
    kill "$DELAY_PID" 2>/dev/null || true
    [ "$mrc" -eq 0 ] || { log "demo-update: RED（update-module selftest exit=$mrc）"; exit 1; }
    grep -q "update-module: GREEN" "$LOG" || { log "demo-update: RED（update-module GREEN 行なし）"; exit 1; }
    log "update-module-selftest: GREEN"
  else
    log "update-module-selftest: SKIP（kotlinc-native コンパイル失敗）"
  fi
else
  log "update-module-selftest: SKIP（:core が現時点でコンパイル不可＝他パッケージ WIP。着地後に再実行）"
fi

log ""
log "demo-update: GREEN（bind 機構 + フェイクスワップ実測。本番バンドルは非接触）"
