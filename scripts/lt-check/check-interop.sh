#!/usr/bin/env bash
# TS バンク ⇄ Swift 往復検査（plan-presentation-server.md P-D / LT-System P23 §6）。
# autosave / resume / export が**相互に読める**こと = 乗り換えの安全証明。
# 流れ:
#   1. bun TS サーバで状態を作り SIGINT → autosave（TS が書く）
#   2. そのファイルを Swift（--lt-serve --resume）が読む → state が元の状態と一致
#   3. Swift にさらに投稿させ SIGTERM → autosave（Swift が書く）→ export が読める form
#   4. そのファイルを bun TS が --resume → state が一致
# 比較は d/state（上映側の実体）＋ h/state（topics / items はこっちに入っている）。
# LT-System の場所を LT_DIR、ビルドを KONPE_BIN、bun を BUN で指す（既定は PATH の bun）。
# 実行: bash scripts/lt-check/check-interop.sh   （LT-System と bun が必要。無い環境は走らない前提）
set -uo pipefail
LT_DIR=${LT_DIR:-$(cd "$(dirname "$0")/../../../LT-System" 2>/dev/null && pwd)}
KONPE=${KONPE_BIN:-$(cd "$(dirname "$0")/../.." && pwd)/build-check/Build/Products/Debug/KonpeTools.app/Contents/MacOS/KonpeTools}
# bun の所在をハードコードしない（Intel Mac の /usr/local/bin や pyenv/asdf 環境で死んだ — レビュー#11）。
# BUN 環境変数 > PATH 上の bun > homebrew 既定。無ければ後段の [ -x ] でエラー終了
BUN=${BUN:-$(command -v bun || echo /opt/homebrew/bin/bun)}
TMP=/tmp/rt-interop-$$
mkdir -p "$TMP"
pass=0; fail=0
check() { # check <名前> <期待> <実際>
  if [ "$2" = "$3" ]; then pass=$((pass + 1)); printf '  ok    %s\n' "$1"
  else fail=$((fail + 1)); printf '  FAIL  %s\n        期待 [%s]\n        実際 [%s]\n' "$1" "$2" "$3"; fi
}
# FIELD <ファイル> <a.b.0.c>: 辿れなければ MISS を返す。
# 前バージョンは python が例外で沈んで両側「空」になり、比較が空振りで ok になった（実測）
FIELD() { python3 -c 'import json,sys
try:
  d = json.load(open(sys.argv[1]))
  for k in sys.argv[2].split("."):
    d = d[int(k)] if isinstance(d, list) else d[k]
  print("MISS" if d is None else d)
except Exception:
  print("MISS")' "$1" "$2"; }
cleanup() { [ -n "${TS_PID:-}" ] && kill "$TS_PID" 2>/dev/null; [ -n "${SW_PID:-}" ] && kill "$SW_PID" 2>/dev/null; rm -rf "$TMP"; }
# サーバ停止: 既定 SIGINT で終了処理（autosave）を通す。旧プロセスが残っている回があるため待ちは有限で
stop() { local pid=$1 sig=${2:-INT} i
  [ -n "$pid" ] || return 0
  kill -"$sig" "$pid" 2>/dev/null
  for i in $(seq 30); do kill -0 "$pid" 2>/dev/null || return 0; sleep 0.25; done
  kill -9 "$pid" 2>/dev/null; return 0
}
trap cleanup EXIT
# 前の回で取り残したサーバにポートを取られると「失敗が別の意味」になるので先に掃き掃除
for p in 8792 8793 8794; do lsof -ti "tcp:$p" 2>/dev/null | xargs kill -9 2>/dev/null; done
wait_up() { # wait_up <port> <ログ>: healthz を待つ。立たなければそこで止める
  for _ in $(seq 40); do curl -s --max-time 10 -o /dev/null "http://localhost:$1/healthz" && return 0; sleep 0.25; done
  echo "サーバが立たない: port $1"; tail -5 "$2"; exit 1
}
tok() { grep -o "/$1/[A-Za-z0-9_-]\{22\}" "$2" | head -1 | cut -d/ -f3; } # tok <役割> <ログ>

[ -x "$KONPE" ] || { echo "検査対象が無い: $KONPE"; exit 2; }
[ -d "$LT_DIR" ] || { echo "LT-System が見つからない: ${LT_DIR:-（既定 ../../../LT-System に存在せず。LT_DIR=/path/to/LT-System で指定）}"; exit 2; }
[ -x "$BUN" ] || { echo "bun が見つからない: $BUN（brew install bun か BUN=/path/to/bun で指定）"; exit 2; }

echo "=== 1. TS サーバで状態を作る（port 8792）==="
# exec 付きサブシェル: これがないと $! がサブシェルの PID になり、SIGINT が bun まで届かず wait が固まる（実測）
(cd "$LT_DIR" && exec env PORT=8792 AUTOSAVE="$TMP/rt-ts.json" RESUME= RATE_LIMIT_PER_MIN=10000 "$BUN" apps/server/src/main.ts) > "$TMP/ts1.log" 2>&1 &
TS_PID=$!
wait_up 8792 "$TMP/ts1.log"
TP=$(tok p "$TMP/ts1.log"); TD=$(tok d "$TMP/ts1.log"); TH=$(tok h "$TMP/ts1.log")
B_TOPIC=$(python3 -c 'import json;print(json.dumps({"title":"相互運用の議題","detail":"Swift が読めるか"}))')
B_CMT=$(python3 -c 'import json;print(json.dumps({"text":"TS 側の投稿","nickname":"太郎"}))')
B_THEME=$(python3 -c 'import json;print(json.dumps({"theme":"light"}))')
check "議題追加が 201" "201" "$(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -X POST http://localhost:8792/api/h/topics -H "x-rt-token: $TH" -H 'content-type: application/json' --data-binary "$B_TOPIC")"
check "投稿が 201（TS 側）" "201" "$(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -X POST "http://localhost:8792/api/p/$TP/comments" -H 'content-type: application/json' --data-binary "$B_CMT")"
curl -s --max-time 10 -o /dev/null -X POST http://localhost:8792/api/h/theme -H "x-rt-token: $TH" -H 'content-type: application/json' --data-binary "$B_THEME"
curl -s --max-time 10 -H "x-rt-token: $TD" http://localhost:8792/api/d/state > "$TMP/ts-d.json"
curl -s --max-time 10 -H "x-rt-token: $TH" http://localhost:8792/api/h/state > "$TMP/ts-h.json"
stop "$TS_PID"; TS_PID=
check "TS autosave が書ける" "true" "$([ -f "$TMP/rt-ts.json" ] && echo true || echo false)"

echo "=== 2. Swift が TS の autosave を resume（port 8793）==="
PORT=8793 AUTOSAVE="$TMP/rt-sw.json" "$KONPE" --lt-serve --resume "$TMP/rt-ts.json" > "$TMP/sw.log" 2>&1 &
SW_PID=$!
wait_up 8793 "$TMP/sw.log"
check "★Swift が TS の JSON を resume できる（1 件復旧）" "true" \
  "$(grep -q 'resume:' "$TMP/sw.log" && grep -q 'items 1)' "$TMP/sw.log" && echo true || echo false)"
SP=$(tok p "$TMP/sw.log"); SD=$(tok d "$TMP/sw.log"); SH=$(tok h "$TMP/sw.log")
check "トークンは据え置き（base だけ今日の値へ）" "$TD" "$SD"
curl -s --max-time 10 -H "x-rt-token: $SD" http://localhost:8793/api/d/state > "$TMP/sw-d.json"
curl -s --max-time 10 -H "x-rt-token: $SH" http://localhost:8793/api/h/state > "$TMP/sw-h.json"
for f in seq theme idleNote share.state onair.kind; do
  check "resume 後の d/state.$f が一致" "$(FIELD "$TMP/ts-d.json" "$f")" "$(FIELD "$TMP/sw-d.json" "$f")"
done
for f in topics.0.title items.0.text items.0.nickname items.0.kind; do
  check "resume 後の h/state.$f が一致" "$(FIELD "$TMP/ts-h.json" "$f")" "$(FIELD "$TMP/sw-h.json" "$f")"
done

echo "=== 3. Swift に足して SIGTERM → Swift が autosave / export を書く ==="
B_CMT2=$(python3 -c 'import json;print(json.dumps({"text":"Swift 側の投稿","nickname":"花子"}))')
check "投稿が 201（Swift 側）" "201" "$(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -X POST "http://localhost:8793/api/p/$SP/comments" -H 'content-type: application/json' --data-binary "$B_CMT2")"
curl -s --max-time 10 -H "x-rt-token: $SD" http://localhost:8793/api/d/state > "$TMP/sw2-d.json"
curl -s --max-time 10 -H "x-rt-token: $SH" http://localhost:8793/api/h/state > "$TMP/sw2-h.json"
curl -s --max-time 10 -H "x-rt-token: $SH" http://localhost:8793/api/h/export > "$TMP/sw-export.json"
stop "$SW_PID" TERM; SW_PID=
check "SIGTERM でも autosave を書く（終了 1 経路）" "true" "$([ -f "$TMP/rt-sw.json" ] && echo true || echo false)"
check "★export が読める JSON（version/exportedAt/tokens.p）" "true,true,true" \
  "$(python3 -c 'import json;d=json.load(open("'"$TMP"'/sw-export.json"));print(",".join([str(d.get("version")==1).lower(),str(isinstance(d.get("exportedAt"),int)).lower(),str(bool(d.get("session",{}).get("tokens",{}).get("p"))).lower()]))' 2>/dev/null || echo ERR)"
check "export は 2 空格インデント（TS と同じ Pretty）" "true" "$(head -2 "$TMP/sw-export.json" | tail -1 | grep -q '^  "' && echo true || echo false)"

echo "=== 4. TS が Swift の autosave を resume（port 8794）==="
(cd "$LT_DIR" && exec env PORT=8794 AUTOSAVE=0 RESUME="$TMP/rt-sw.json" "$BUN" apps/server/src/main.ts) > "$TMP/ts2.log" 2>&1 &
TS_PID=$!
wait_up 8794 "$TMP/ts2.log"
check "★TS が Swift の JSON を resume できる（items 2 復旧）" "true" \
  "$(grep -q 'items 2)' "$TMP/ts2.log" && echo true || echo false)"
TD2=$(tok d "$TMP/ts2.log"); TH2=$(tok h "$TMP/ts2.log")
curl -s --max-time 10 -H "x-rt-token: $TD2" http://localhost:8794/api/d/state > "$TMP/ts2-d.json"
curl -s --max-time 10 -H "x-rt-token: $TH2" http://localhost:8794/api/h/state > "$TMP/ts2-h.json"
for f in seq theme idleNote share.state onair.kind; do
  check "TS resume 後の d/state.$f が一致" "$(FIELD "$TMP/sw2-d.json" "$f")" "$(FIELD "$TMP/ts2-d.json" "$f")"
done
for f in topics.0.title items.0.text items.1.text items.1.nickname items.1.kind; do
  check "TS resume 後の h/state.$f が一致" "$(FIELD "$TMP/sw2-h.json" "$f")" "$(FIELD "$TMP/ts2-h.json" "$f")"
done

echo
echo "pass=$pass fail=$fail"
[ "$fail" -eq 0 ] || exit 1
