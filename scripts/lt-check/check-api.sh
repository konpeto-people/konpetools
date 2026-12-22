#!/usr/bin/env bash
# API のブラックボックス検査（LT-System scripts/check-api.sh の移植・plan-lt-port.md 手順3）。
# 対象は KonpeTools（`--lt-serve`）。事前に起動しておく（**LOG は毎回新しいファイル**。
# 前回残骸だとトークン突合の preflight で即停止する — レビュー#10）:
#   LOG=/tmp/rt-$$.log
#   PORT=8791 AUTOSAVE=0 build-check/Build/Products/Debug/KonpeTools.app/Contents/MacOS/KonpeTools --lt-serve > "$LOG" 2>&1 &
#   BASE=http://localhost:8791 LOG="$LOG" bash scripts/lt-check/check-api.sh
# （旧 Phase A の bun 版: `cd ../LT-System && PORT=8791 AUTOSAVE=0 bun apps/server/src/main.ts` でも可）
# M17（plan-presentation-server.md P-C）で対象は KonpeTools（`--lt-serve`）へ切り替わった。
# QR の中身検査は npm qrcode との byte 一致をやめ、Vision 復号（check-qr-decode.swift）に差し替え済み（P23 §4.3）。
#
# ⚠ macOS の bash は 3.2 で、"$( ... )" の中で \" を扱うと本文が壊れる（実測済み・LT-System doc/kb-dev-loop.md）。
#    よって JSON 本文は必ず**行独立の代入**で変数に作り、検査には "$VAR" だけを渡す。
#    インラインで \" を書かないこと。
set -uo pipefail
BASE=${BASE:-http://localhost:8787}
LOG=${LOG:-/tmp/rt.log}

# ---- 事前チェック（レビュー#10）----
# LOG の**前回残骸**は古いトークンを含み、以後の検査が全部 404 で全崩れする
# （失败原因が「サーバ調べる」に見えて調査コストが高い）。BASE 生存と
# LOG 最新トークンの突合を先にやる。LOG は新しいファイルを使うのが安全
# （例: LOG=/tmp/rt-$$.log）
[ -f "$LOG" ] || { echo "起動ログが無い: $LOG（--lt-serve を起動して stdout をここへ）"; exit 1; }
curl -s --max-time 5 "$BASE/healthz" | grep -q konpetools || { echo "BASE=$BASE にサーバが居ない/応答が違う（--lt-serve を起動する。bun 版なら healthz 文言不一致）"; exit 1; }

PT=$(grep -o '/p/[A-Za-z0-9_-]\{22\}' "$LOG" | head -1 | cut -d/ -f3)
DT=$(grep -o '/d/[A-Za-z0-9_-]\{22\}' "$LOG" | head -1 | cut -d/ -f3)
HT=$(grep -o '/h/[A-Za-z0-9_-]\{22\}' "$LOG" | head -1 | cut -d/ -f3)
MT=$(grep -o '/m/[A-Za-z0-9_-]\{22\}' "$LOG" | head -1 | cut -d/ -f3)
FAKE=AAAAAAAAAAAAAAAAAAAAAA # 正しい形・違う値
if [ -z "$PT$DT$HT$MT" ]; then echo "トークンが見つからない: $LOG"; exit 1; fi
# ★残骸検知: LOG のトークンが今の BASE で実際に効くこと（死んだログで全検査を無駄撃ちしない）
DT_CODE=$(curl -s --max-time 10 -o /dev/null -w '%{http_code}' -H "x-rt-token: $DT" "$BASE/api/d/state")
[ "$DT_CODE" = "200" ] || { echo "LOG=$LOG のトークンが BASE=$BASE で効かない（code=$DT_CODE。前回の残骸ログでは？ LOG を新ファイルでやり直し）"; exit 1; }

pass=0
fail=0
check() { # check <名前> <期待> <実際>
  if [ "$2" = "$3" ]; then
    pass=$((pass + 1))
    printf '  ok    %s\n' "$1"
  else
    fail=$((fail + 1))
    printf '  FAIL  %s\n        期待 [%s]\n        実際 [%s]\n' "$1" "$2" "$3"
  fi
}
# ヘルパ curl には必ずタイムアウト（サーバが詰まったとき検査全体がハングする — レビュー#10。
# curl は -m が無いと無限に待つ。10 秒は「ローカルで正常応答の桁」に対する余裕）
get() { curl -s --max-time 10 -H "x-rt-token: $DT" "$BASE$1"; }
host() { curl -s --max-time 10 -H "x-rt-token: $HT" -H 'content-type: application/json' -X POST "$BASE$1" --data-binary "$2"; }
code() { curl -s --max-time 10 -o /dev/null -w '%{http_code}' "$@"; }
# localhost は「信頼できるプロキシ」扱いなので X-Forwarded-For が効く。レート制限のバケットを分ける
pad() { curl -s --max-time 10 -o /dev/null -w '%{http_code}' -X POST "$BASE/api/p/$PT/$1" -H "x-forwarded-for: $3" \
  -H 'content-type: application/json' --data-binary "$2"; }
padraw() { curl -s --max-time 10 -X POST "$BASE/api/p/$PT/$1" -H "x-forwarded-for: $3" -H 'content-type: application/json' --data-binary "$2"; }
# JSON の組み立てと解釈は python に持たせる（シェルの quotes 問題の根絶）
J_TEXT() { python3 -c 'import json,sys;print(json.dumps({"text":sys.argv[1]}))' "$1"; }
FIELD() { # FIELD onair.title（stdin の JSON から辿って印字。None は "None"）
  python3 -c 'import json,sys
d = json.load(sys.stdin)
for k in sys.argv[1].split("."):
  d = d[int(k)] if isinstance(d, list) else d[k]
print("None" if d is None else d)' "$1"
}
# CL_PROBE <content-length 値>: 生ソケットで POST を打ち応答 1 行目を出す（閉じられたら CLOSED）。
# curl は不正な Content-Length を弾いて送れないので raw socket（レビュー#1 の回帰検査用）
CL_PROBE() {
  python3 -c 'import socket,sys
from urllib.parse import urlparse
u = urlparse(sys.argv[1])
s = socket.create_connection((u.hostname, u.port or 80), timeout=5)
s.sendall(b"POST /api/p/x/comments HTTP/1.1\r\nhost: probe\r\ncontent-length: " + sys.argv[2].encode() + b"\r\ncontent-type: application/json\r\n\r\n")
try:
    d = s.recv(200)
except Exception:
    d = b""
print(d.split(b"\r\n")[0].decode(errors="replace") if d else "CLOSED")
s.close()' "$BASE" "$1"
}

IP_A=203.0.113.1 # 検証項目
IP_B=203.0.113.2 # onair の流れ
IP_C=203.0.113.3 # SSE
IP_R=203.0.113.99 # レート制限（11 件打つ）

echo "=== 認可と 404 同型 ==="
A=$(curl -s -D- "$BASE/" | tr -d '\r' | grep -Eiv '^(date|content-length)')
B=$(curl -s -D- "$BASE/h/$FAKE" | tr -d '\r' | grep -Eiv '^(date|content-length)')
check "/ と 誤トークン が同一応答" "$A" "$B"
check "誤トークンは 404" "404" "$(code "$BASE/h/$FAKE")"
check "短すぎるトークンも 404" "404" "$(code "$BASE/h/abc")"
BADROLE=$(python3 -c 'import json;print(json.dumps({"title":"x"}))')
check "参加者トークンで司会 API" "404" "$(code -X POST "$BASE/api/h/topics" -H "x-rt-token: $PT" -H 'content-type: application/json' --data-binary "$BADROLE")"
check "noindex" "noindex, nofollow" "$(curl -sI "$BASE/" | tr -d '\r' | grep -i '^x-robots-tag' | sed 's/^[^ ]* //')"
check "robots.txt" "Disallow: /" "$(curl -s "$BASE/robots.txt" | tail -1)"

echo "=== プロトコル堅牢性（Content-Length・レビュー#1） ==="
# 負値/巨大値/非数の CL が本文スライスまで進んだ旧実装は不正 Range / 加算 overflow で
# プロセスごと落ちた（認可前 1 パケットの remote crash）。400 で弾き、**その後も生存**していること
check "Content-Length: -1 は 400" "HTTP/1.1 400 Bad Request" "$(CL_PROBE -1)"
check "Content-Length: 非数は 400" "HTTP/1.1 400 Bad Request" "$(CL_PROBE notanumber)"
check "Content-Length: Int.max は 400" "HTTP/1.1 400 Bad Request" "$(CL_PROBE 9223372036854775807)"
check "★不正 Content-Length 後もサーバ生存（crash せず）" "200" "$(code "$BASE/healthz")"

echo "=== 参加者 POST（IP ${IP_A}） ==="
B_OK=$(python3 -c 'import json;print(json.dumps({"text":"hello","nickname":"太郎"}))')
B_31=$(python3 -c 'import json;print(json.dumps({"text":"あ"*31}))')
B_30=$(python3 -c 'import json;print(json.dumps({"text":"あ"*30}))')
B_EMPTY=$(J_TEXT "   ")
B_NICK=$(python3 -c 'import json;print(json.dumps({"text":"ok","nickname":"n"*13}))')
B_Q60=$(python3 -c 'import json;print(json.dumps({"text":"質"*60}))')
B_NL=$(python3 -c 'import json;print(json.dumps({"text":"改行\n区切り"}))')
B_Q=$(J_TEXT "質問です")

check "コメント 1 件" "201" "$(pad comments "$B_OK" $IP_A)"
check "31 字は 422" "422" "$(pad comments "$B_31" $IP_A)"
check "30 字は 201" "201" "$(pad comments "$B_30" $IP_A)"
check "空欄は 422" "422" "$(pad comments "$B_EMPTY" $IP_A)"
check "nickname 13 字は 422" "422" "$(pad comments "$B_NICK" $IP_A)"
check "nickname 無しは通る" "201" "$(pad comments "$B_30" $IP_A)"
check "質問 60 字は 201" "201" "$(pad questions "$B_Q60" $IP_A)"
check "壊れた JSON は 422" "422" "$(pad comments 'not json' $IP_A)"
check "onair 射影は seq と onair だけ" "['onair', 'seq']" "$(curl -s "$BASE/api/p/$PT/onair" | python3 -c 'import sys,json;print(sorted(json.load(sys.stdin).keys()))')"
check "改行は空白に直る" "改行 区切り" "$(pad comments "$B_NL" $IP_A >/dev/null; curl -s -H "x-rt-token: $HT" "$BASE/api/h/state" | python3 -c 'import sys,json;print(json.load(sys.stdin)["items"][-1]["text"])')"

echo "=== Cookie 昇格 ==="
HDR=$(curl -s -D- -o /dev/null "$BASE/d/$DT" | tr -d '\r')
check "/d/<D> が 302" "302" "$(echo "$HDR" | grep -i '^HTTP' | awk '{print $2}')"
check "/d へ転送" "/d" "$(echo "$HDR" | grep -i '^location' | awk '{print $2}')"
check "HttpOnly" "yes" "$(echo "$HDR" | grep -qiE 'set-cookie: rt_d=.*httponly' && echo yes)"
check "Cookie だけで /d が開く" "200" "$(code --cookie "rt_d=$DT" "$BASE/d")"
check "Cookie なし /d は 404" "404" "$(code "$BASE/d")"
check "司会 state" "200" "$(code -H "x-rt-token: $HT" "$BASE/api/h/state")"

echo "=== 司会: 議題と onair ==="
B_TOPIC=$(python3 -c 'import json;print(json.dumps({"title":"第1議題","detail":"テスト"}))')
TOPIC=$(host /api/h/topics "$B_TOPIC")
TID=$(echo "$TOPIC" | FIELD id)
check "議題作成" "t" "${TID:0:1}"
B_ONAIR=$(python3 -c 'import json,sys;print(json.dumps({"kind":"topic","id":sys.argv[1]}))' "$TID")
check "onair 設定" '{"ok":true}' "$(host /api/h/onair "$B_ONAIR")"
check "参加者に議題が伝わる" "第1議題" "$(curl -s "$BASE/api/p/$PT/onair" | FIELD onair.title)"
B_PATCH=$(python3 -c 'import json,sys;print(json.dumps({"title":sys.argv[1],"detail":"編集後の補足"}))' "第1議題直")
PATCHED=$(curl -s -H "x-rt-token: $HT" -H 'content-type: application/json' -X PATCH "$BASE/api/h/topics/$TID" --data-binary "$B_PATCH")
check "議題を編集（司会画面の ✎）" '{"ok":true}' "$PATCHED"
check "編集が上映タイトルに即反映" "第1議題直" "$(get /api/d/state | FIELD onair.title)"
check "編集した補足が上映へ届く" "編集後の補足" "$(get /api/d/state | FIELD onair.detail)"
B_NONE=$(python3 -c 'import json;print(json.dumps({"kind":"topic","id":"t_nope"}))')
check "存在しない onair は 404" "404" "$(code -X POST "$BASE/api/h/onair" -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_NONE")"
QID=$(padraw questions "$B_Q" $IP_B | FIELD id)
B_ONQ=$(python3 -c 'import json,sys;print(json.dumps({"kind":"question","id":sys.argv[1]}))' "$QID")
check "質問を onair（= 昇華）" '{"ok":true}' "$(host /api/h/onair "$B_ONQ")"
check "上映タイトルは質問本文" "質問です" "$(get /api/d/state | FIELD onair.title)"
PROMOTED=$(host "/api/h/questions/$QID/to-topic" '' | FIELD id)
check "議題登録した質問が上映中" "$PROMOTED" "$(get /api/d/state | FIELD onair.id)"
check "上映中の議題削除で待機に戻る" "None" "$(curl -s -X DELETE -H "x-rt-token: $HT" "$BASE/api/h/topics/$PROMOTED" >/dev/null; get /api/d/state | FIELD onair.kind)"
# P19 目次: `kind:"toc"` は id 不要。一覧は `onair.toc`（タイトルだけ）に載る ＝ 上映は topics を受け取らない
B_TOC=$(python3 -c 'import json;print(json.dumps({"kind":"toc"}))')
B_NULL=$(python3 -c 'import json;print(json.dumps({"kind":None}))')
check "目次を上映" '{"ok":true}' "$(host /api/h/onair "$B_TOC")"
check "配信画面の kind は toc" "toc" "$(get /api/d/state | FIELD onair.kind)"
check "目次はタイトルではなく一覧" "第1議題直" "$(get /api/d/state | FIELD onair.toc.0)"
check "目次に補足は載らない（タイトルだけ）" "0" "$(get /api/d/state | grep -c 編集後の補足)"
B_REN=$(python3 -c 'import json,sys;print(json.dumps({"title":sys.argv[1]}))' "目次の中身")
curl -s -H "x-rt-token: $HT" -H 'content-type: application/json' -X PATCH "$BASE/api/h/topics/$TID" --data-binary "$B_REN" >/dev/null
check "★目次を上映中の編集が配信へ即反映（topics ではなく onair で届く）" "目次の中身" "$(get /api/d/state | FIELD onair.toc.0)"
B_NONE_KIND=$(python3 -c 'import json;print(json.dumps({"kind":"nope"}))')
check "kind を間違えると 422" "422" "$(code -X POST "$BASE/api/h/onair" -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_NONE_KIND")"
host /api/h/onair "$B_NULL" >/dev/null
check "目次をやめると待機に戻る" "None" "$(get /api/d/state | FIELD onair.kind)"
B_PAUSE=$(python3 -c 'import json;print(json.dumps({"paused":True}))')
B_HIDE=$(python3 -c 'import json;print(json.dumps({"hide":"c_nope"}))')
check "control paused" "True" "$(host /api/h/control "$B_PAUSE" | FIELD paused)"
check "control hide" "True" "$(host /api/h/control "$B_HIDE" | FIELD ok)"
B_HIDEME=$(J_TEXT "隠す対象のコメント")
HIDEME=$(padraw comments "$B_HIDEME" $IP_B | FIELD id)
B_HIDEONE=$(python3 -c 'import json,sys;print(json.dumps({"hide":sys.argv[1]}))' "$HIDEME")
check "実在の 1 件を隠す" "True" "$(host /api/h/control "$B_HIDEONE" | FIELD ok)"
check "隠したことは記録に残る（items は消えない）" "True" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/state" | python3 -c 'import sys,json;d=json.load(sys.stdin);print(any(i["id"]==sys.argv[1] and i.get("hidden") is True for i in d["items"]))' "$HIDEME")"
check "export にも hidden が載る（議事録は嘘をつかない）" "True" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | python3 -c 'import sys,json;d=json.load(sys.stdin);print(any(i["id"]==sys.argv[1] and i.get("hidden") is True for i in d["session"]["items"]))' "$HIDEME")"
check "export は添付で落ちる" "yes" "$(curl -s -D- -o /dev/null -H "x-rt-token: $HT" "$BASE/api/h/export" | grep -qi 'content-disposition: attachment' && echo yes)"
check "export に全件入る" "yes" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | python3 -c 'import sys,json;d=json.load(sys.stdin);print("yes" if d["session"]["topics"] and d["session"]["items"] and d["version"]==1 else "no")')"
ENC=$(curl -s --compressed -o /dev/null -D - -H "x-rt-token: $HT" "$BASE/api/h/export" | tr -d '\r' | grep -i '^content-encoding' | cut -d' ' -f2)
check "JSON は gzip で飛ぶ（アセットも同じ経路）" "gzip" "${ENC}"
# SSE はヘッダだけ先に受け取って 3 秒で切る。**外部 `timeout` コマンドは使わない** —
# macOS 素の環境に無く、無い環境では curl が走らず grep -c が空に 0 を返して
# 「何も測らず緑」の偽陽性になっていた（レビュー#10）。--max-time は curl 内蔵
SSE_ENC=$(curl -sN --max-time 3 --compressed -o /dev/null -D - "$BASE/api/d/events?t=$DT" | tr -d '\r' | grep -ci '^content-encoding')
check "SSE は圧縮しない（gzip がフレームを溜めるのを防ぐ）" "0" "${SSE_ENC}"
check "QR は SVG" "image/svg+xml" "$(curl -sI -H "x-rt-token: $DT" "$BASE/api/d/qr.svg" | tr -d '\r' | grep -i '^content-type' | cut -d' ' -f2)"
check "QR は ?t= でも開く（<img> 用）" "image/svg+xml" "$(curl -sI "$BASE/api/d/qr.svg?t=$DT" | tr -d '\r' | grep -i '^content-type' | cut -d' ' -f2)"
check "QR に司会トークンは効かない" "404" "$(code "$BASE/api/d/qr.svg?t=$HT")"
check "?t= は配信と QR だけ（state は 404）" "404" "$(code "$BASE/api/h/state?t=$HT")"

echo "=== 拍手（P12: /api/h/control の clap） ==="
B_CLAP_ON=$(python3 -c 'import json;print(json.dumps({"clap":True}))')
B_CLAP_OFF=$(python3 -c 'import json;print(json.dumps({"clap":False}))')
B_CLAP_BAD=$(python3 -c 'import json;print(json.dumps({"clap":"yes"}))')
check "clap on（司会が押した）" "True" "$(host /api/h/control "$B_CLAP_ON" | FIELD clap)"
SEQ_CLAP=$(get /api/d/state | FIELD seq)
for _ in 1 2 3 4 5; do host /api/h/control "$B_CLAP_ON" > /dev/null; done # 押しっぱなしの更新 ping（1 秒ごと）
check "★更新 ping 5 回でも seq は進まない（ring 300 が ping で埋まらない）" "$SEQ_CLAP" "$(get /api/d/state | FIELD seq)"
CLAP_STREAM=/tmp/rt-clap.txt
: > "$CLAP_STREAM"
curl -sN --max-time 3 "$BASE/api/d/events?t=$DT&since=$((SEQ_CLAP - 1))" > "$CLAP_STREAM" 2>/dev/null
check "clap のフレームは on 1 個だけ（更新 ping は配信されない）" "1" "$(grep -c 'event: control' "$CLAP_STREAM")"
check "★拍手の「8」はサーバを流れない（export と band を汚さない）" "0" "$(grep -c '"text":"8' "$CLAP_STREAM")"
check "上映の state に clap が載る（F5 しても拍手が復旧する）" "True" "$(get /api/d/state | FIELD control.clap)"
ITEMS_BEFORE=$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | python3 -c 'import sys,json;print(len(json.load(sys.stdin)["session"]["items"]))')
check "export には拍手を残さない（再開後に止められない 8 が並び続ける）" "False" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | FIELD session.control.clap)"
check "clap off（離した）" "False" "$(host /api/h/control "$B_CLAP_OFF" | FIELD clap)"
check "拍手しても items が増えない（議事録に 8 が並ばない）" "$ITEMS_BEFORE" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | python3 -c 'import sys,json;print(len(json.load(sys.stdin)["session"]["items"]))')"
check "clap に boolean 以外は 422" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_CLAP_BAD" "$BASE/api/h/control")"
check "拍手は参加者に何もしない（onair と seq だけ）" "onair,seq" "$(curl -s -H "x-rt-token: $PT" "$BASE/api/p/$PT/onair" | python3 -c 'import sys,json;print(",".join(sorted(json.load(sys.stdin))))')"
host /api/h/control "$B_CLAP_ON" > /dev/null
sleep 5.5 # 更新 ping が止まった（= 司会タブが死んだ）状況。見張りは 1 秒周期 / lease 4 秒
check "★更新が止まったら自動停止（司会タブがクラッシュしても 8 が流れ続けない）" "False" "$(get /api/d/state | FIELD control.clap)"

echo "=== 背景（P20: 司会が切ると上映も従う。客席は端末のモード） ==="
B_THEME_LIGHT=$(python3 -c 'import json;print(json.dumps({"theme":"light"}))')
B_THEME_DARK=$(python3 -c 'import json;print(json.dumps({"theme":"dark"}))')
B_THEME_BAD=$(python3 -c 'import json;print(json.dumps({"theme":"white"}))')
B_THEME_NONE=$(python3 -c 'import json;print(json.dumps({}))')
SEQ_THEME=$(get /api/d/state | FIELD seq)
check "司会が ☀ を押す（theme light）" "light" "$(host /api/h/theme "$B_THEME_LIGHT" | FIELD theme)"
check "★司会と上映が同じ背景に従う" "light" "$(get /api/d/state | FIELD theme)"
check "司会自身の state も light（F5 しても戻る）" "light" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/state" | FIELD theme)"
check "★背景の変化が上映へ SSE で届く" "1" "$(curl -sN --max-time 2 "$BASE/api/d/events?t=$DT&since=$SEQ_THEME" | grep -c 'event: theme')"
check "客席には背景を流さない（参加者に SSE 経路が無い）" "404" "$(code "$BASE/api/p/$PT/events?t=$PT")"
check "参加者の射影に theme が載らない（自分の端末が真実）" "onair,seq" "$(curl -s "$BASE/api/p/$PT/onair" | python3 -c 'import sys,json;print(",".join(sorted(json.load(sys.stdin))))')"
check "theme は司会のみ（上映 404 同型）" "404" "$(code -X POST -H "x-rt-token: $DT" -H 'content-type: application/json' --data-binary "$B_THEME_LIGHT" "$BASE/api/h/theme")"
check "theme は司会のみ（参加者 404 同型）" "404" "$(code -X POST -H "x-rt-token: $PT" -H 'content-type: application/json' --data-binary "$B_THEME_LIGHT" "$BASE/api/h/theme")"
check "dark / light 以外は 422（auto = 端末追随は作らない）" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_THEME_BAD" "$BASE/api/h/theme")"
check "theme 無しは 422" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_THEME_NONE" "$BASE/api/h/theme")"
check "theme は ?t= を認めない（POST はヘッダで足りる）" "404" "$(code -X POST -H 'content-type: application/json' --data-binary "$B_THEME_LIGHT" "$BASE/api/h/theme?t=$HT")"
check "🌙 で黒背景へ戻す" "dark" "$(host /api/h/theme "$B_THEME_DARK" | FIELD theme)"
check "★同じ値を押し返しても seq は進まない（ring 300 が背景で埋まらない）" "$(get /api/d/state | FIELD seq)" "$(host /api/h/theme "$B_THEME_DARK" > /dev/null; get /api/d/state | FIELD seq)"
check "export に背景が残る（🌙 で戻した値がそのまま出る）" "dark" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | FIELD session.theme)"

echo "=== 待機中の注記（P21: 司会が変えると上映も従う。既定は「QR を読み込むと書き込めます」） ==="
B_NOTE=$(python3 -c 'import json;print(json.dumps({"note":"スキャンして書き込んでね"}))')
B_NOTE_BAD=$(python3 -c 'import json;print(json.dumps({"note":""}))')
SEQ_NOTE=$(get /api/d/state | FIELD seq)
check "既定の文面（P20 の固定注記を廃止）" "QR を読み込むと書き込めます" "$(get /api/d/state | FIELD idleNote)"
check "司会が文面を変える" "スキャンして書き込んでね" "$(host /api/h/idle-note "$B_NOTE" | FIELD idleNote)"
check "★司会と上映が同じ文面に従う" "スキャンして書き込んでね" "$(get /api/d/state | FIELD idleNote)"
check "司会自身の state も同じ文面（F5 しても戻る）" "スキャンして書き込んでね" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/state" | FIELD idleNote)"
check "★注記の変化が上映へ SSE で届く" "1" "$(curl -sN --max-time 2 "$BASE/api/d/events?t=$DT&since=$SEQ_NOTE" | grep -c 'event: idle_note')"
check "参加者の射影に idleNote が載らない（客席は待機注記が要らない）" "onair,seq" "$(curl -s -H "x-rt-token: $PT" "$BASE/api/p/$PT/onair" | python3 -c 'import sys,json;print(",".join(sorted(json.load(sys.stdin))))')"
check "注記は司会のみ（上映 404 同型）" "404" "$(code -X POST -H "x-rt-token: $DT" -H 'content-type: application/json' --data-binary "$B_NOTE" "$BASE/api/h/idle-note")"
check "注記は司会のみ（参加者 404 同型）" "404" "$(code -X POST -H "x-rt-token: $PT" -H 'content-type: application/json' --data-binary "$B_NOTE" "$BASE/api/h/idle-note")"
check "空の注記は 422（既定の文面が残る）" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_NOTE_BAD" "$BASE/api/h/idle-note")"
check "注記は ?t= を認めない（POST はヘッダで足りる）" "404" "$(code -X POST -H 'content-type: application/json' --data-binary "$B_NOTE" "$BASE/api/h/idle-note?t=$HT")"
check "★同じ文面を押し返しても seq は進まない（ring 300 が注記で埋まらない）" "$(get /api/d/state | FIELD seq)" "$(host /api/h/idle-note "$B_NOTE" > /dev/null; get /api/d/state | FIELD seq)"
check "export に注記が残る（変えた値がそのまま出る）" "スキャンして書き込んでね" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | FIELD session.idleNote)"

echo "=== 司会の URL / QR（P10: /api/h/urls と /api/h/qr.svg） ==="
URLS=$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/urls")
JSON_FIELD() { python3 -c 'import json,sys;print(json.loads(sys.stdin.read())[sys.argv[1]])' "$1"; }
TAIL() { sed 's#.*/##'; } # URL の末尾 = トークン
PARTI=$(printf '%s' "$URLS" | JSON_FIELD participant)
check "/api/h/urls の参加者 URL は起動ログと同じトークン" "$PT" "$(printf '%s' "$URLS" | JSON_FIELD participant | TAIL)"
check "/api/h/urls の上映 URL（司会が上映をこの Mac で開く）" "$DT" "$(printf '%s' "$URLS" | JSON_FIELD display | TAIL)"
check "/api/h/urls の司会 URL（既定は画面にマスキングして出す）" "$HT" "$(printf '%s' "$URLS" | JSON_FIELD host | TAIL)"
check "/api/h/urls のマイク URL（P22 字幕。モーダルのコピー元）" "$MT" "$(printf '%s' "$URLS" | JSON_FIELD mic | TAIL)"
check "4 URL がすべて base を接頭辞に持つ（QR と配る URLがズレない）" "yes" "$(printf '%s' "$URLS" | python3 -c 'import json,sys
d=json.loads(sys.stdin.read());print("yes" if all(d[k].startswith(d["base"]) for k in ("participant","display","host","mic")) else "no")')"
# P18: モーダルの 127.0.0.1 版。ポートはブラウザ（location.port）では導けないのでサーバが教える
LOCAL_EXPECT=$(printf '%s' "$BASE" | python3 -c 'import sys,urllib.parse as u;print("http://127.0.0.1:%s" % (u.urlparse(sys.stdin.read()).port or 80))')
check "/api/h/urls の local = 実際に listen しているポート" "$LOCAL_EXPECT" "$(printf '%s' "$URLS" | JSON_FIELD local)"
check "4 URL は local に引きずられない（＝QR と配る URL は base 固定）" "yes" "$(printf '%s' "$URLS" | python3 -c 'import json,sys
d=json.loads(sys.stdin.read());print("yes" if all(not d[k].startswith(d["local"]) or d["base"]==d["local"] for k in ("participant","display","host","mic")) else "no")')"
check "/api/h/urls は司会のみ（参加者 404 同型）" "404" "$(code -H "x-rt-token: $PT" "$BASE/api/h/urls")"
check "/api/h/urls は司会のみ（上映 404 同型）" "404" "$(code -H "x-rt-token: $DT" "$BASE/api/h/urls")"
check "/api/h/urls は無認証 404 同型" "404" "$(code "$BASE/api/h/urls")"
check "/api/h/urls は ?t= を認めない（img 用途がないので）" "404" "$(code "$BASE/api/h/urls?t=$HT")"
check "/api/h/qr.svg は SVG" "image/svg+xml" "$(curl -sI "$BASE/api/h/qr.svg?t=$HT" | tr -d '\r' | grep -i '^content-type' | cut -d' ' -f2)"
check "/api/h/qr.svg は ?t= で開く（<img> 用）" "200" "$(code "$BASE/api/h/qr.svg?t=$HT")"
check "/api/h/qr.svg に上映トークンは効かない（認可の分離）" "404" "$(code "$BASE/api/h/qr.svg?t=$DT")"
check "/api/h/qr.svg は無認証 404" "404" "$(code "$BASE/api/h/qr.svg")"
# QR の中身は SVG に符号化されるので、ラスタ化して Vision で復号し「実際に読める形で参加者 URL が
# 載っているか」を確かめる（司会 URL を誤って載せていても HTTP 200 なのでこの検査でないと分からない）。
# KonpeTools の生成器は CIQRCodeGenerator + 自作 SVG なので npm qrcode との byte 一致は契約しない（P23 §4.3）。
# 余白が欠けていれば Vision は読めない → margin 2 の正確さも同時に検査になっている
curl -s "$BASE/api/h/qr.svg?t=$HT" > /tmp/rt-qr-got.svg
check "★司会 QR の中身は参加者 URL（Vision 復号・司会 URL じゃない）" "yes" \
  "$(swift "$(dirname "$0")/check-qr-decode.swift" /tmp/rt-qr-got.svg "$PARTI")"
# トークン漏れは「実際に配布されるバンドル」で見る → 本リポジトリにコミット済みの成果物
WEBRES=$(cd "$(dirname "$0")/../.." && pwd)/Resources/PresentationWeb
if [ -d "$WEBRES/assets" ]; then
  LEAK=$(grep -Eoh "[pdhm]/[A-Za-z0-9_-]{22}" "$WEBRES"/assets/*.js "$WEBRES"/index.html 2>/dev/null | wc -l | tr -d ' ')
  check "JS バンドルに URL トークンが焼かれていない（0 件）" "0" "$LEAK"
else
  echo "  skip  JS バンドルのトークン検査（Resources/PresentationWeb が無い: plan-lt-port.md 手順2 後に走る）"
fi

echo "=== 画面共有（P11: 司会 ⇄ 上映だけのリレー） ==="
B_SCREEN=$(python3 -c 'import json;print(json.dumps({"kind":"screen","label":"Keynote — Window"}))')
B_CAMERA=$(python3 -c 'import json;print(json.dumps({"kind":"camera"}))')
B_RESUME=$(python3 -c 'import json;print(json.dumps({"kind":"screen","resume":True}))')
B_OFFER=$(python3 -c 'import json;print(json.dumps({"to":"display","type":"offer","sdp":"v=0 dummy"}))')
B_ANSWER=$(python3 -c 'import json;print(json.dumps({"to":"host","type":"answer","sdp":"v=0 dummy"}))')
B_WRONGTO=$(python3 -c 'import json;print(json.dumps({"to":"host","type":"offer","sdp":"v=0"}))')
B_BADTYPE=$(python3 -c 'import json;print(json.dumps({"to":"display","type":"ping"}))')
B_BIG=$(python3 -c 'import json;print(json.dumps({"to":"display","type":"offer","sdp":"x"*9000}))')
B_LIVE=$(python3 -c 'import json;print(json.dumps({"state":"live"}))')
B_STATEOFF=$(python3 -c 'import json;print(json.dumps({"state":"off"}))')
DSIG() { curl -s -H "x-rt-token: $DT" -H 'content-type: application/json' -X POST "$BASE$1" --data-binary "$2"; }

S1=$(host /api/h/share/start "$B_SCREEN")
check "start で connecting になる" "connecting" "$(printf '%s' "$S1" | FIELD share.state)"
check "start が種類を覚える" "screen" "$(printf '%s' "$S1" | FIELD share.kind)"
check "ラベルも状态に載る（何を映しているか見せる）" "Keynote — Window" "$(printf '%s' "$S1" | FIELD share.label)"
check "★二重 start は 409（誤タップで今の共有を壊さない）" "409" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_CAMERA" "$BASE/api/h/share/start")"
check "409 でも共有は続いている" "screen" "$(get /api/d/state | FIELD share.kind)"
check "resume=true は通す（司会リロード後の繋ぎ直し）" "200" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_RESUME" "$BASE/api/h/share/start")"
check "kind を間違えると 422" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_BADTYPE" "$BASE/api/h/share/start")"
check "start は司会のみ（上映 404 同型）" "404" "$(code -X POST -H "x-rt-token: $DT" -H 'content-type: application/json' --data-binary "$B_SCREEN" "$BASE/api/h/share/start")"
check "start は司会のみ（参加者 404 同型）" "404" "$(code -X POST -H "x-rt-token: $PT" -H 'content-type: application/json' --data-binary "$B_SCREEN" "$BASE/api/h/share/start")"
check "共有 API を無認証で叩かない" "404" "$(code -X POST -H 'content-type: application/json' --data-binary "$B_SCREEN" "$BASE/api/h/share/start")"

SSE_D=/tmp/rt-share-d.txt
SSE_H=/tmp/rt-share-h.txt
: > "$SSE_D"
: > "$SSE_H"
curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" > "$SSE_D" 2>/dev/null &
curl -sN --max-time 3 "$BASE/api/h/events?t=$HT" > "$SSE_H" 2>/dev/null &
sleep 0.4
check "signal を送れる" "yes" "$(host /api/h/share/signal "$B_OFFER" | grep -q '"ok":true' && echo yes || echo no)"
check "★signal の to が相手先でないと 422（自分宛を許さない）" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_WRONGTO" "$BASE/api/h/share/signal")"
check "知らない type（ping）は 422" "422" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary "$B_BADTYPE" "$BASE/api/h/share/signal")"
check "★SDP は 4096 を越えて通る（Chrome の offer は 5KB 級）" "yes" "$(host /api/h/share/signal "$B_BIG" | grep -q '"ok":true' && echo yes || echo no)"
check "上映からの signal も通る" "yes" "$(DSIG /api/d/share/signal "$B_ANSWER" | grep -q '"ok":true' && echo yes || echo no)"
check "signal は ?t= を認めない（POST はヘッダで足りる）" "404" "$(code -X POST -H 'content-type: application/json' --data-binary "$B_ANSWER" "$BASE/api/d/share/signal?t=$DT")"
wait
check "★司会の signal が上映に届く" "yes" "$(grep -q 'share-signal' "$SSE_D" && echo yes || echo no)"
check "★自分が送った signal が自分に戻らない（司会側）" "0" "$(grep -c '"from":"host"' "$SSE_H")"
check "上映の answer が司会に届く" "yes" "$(grep -q '"from":"display"' "$SSE_H" && echo yes || echo no)"
check "上映側は host 由来だけ受け取れる" "yes" "$(grep -q '"from":"host"' "$SSE_D" && echo yes || echo no)"
check "上映に自分の signal は返らない（往復を節約）" "0" "$(grep -c '"from":"display"' "$SSE_D")"
check "★中継フレームに id: が付かない（last-event-id が汚れない）" "0" "$(grep -c '^id: 0' "$SSE_D")"
check "参加者には配信経路自体が無い（共有が 30 台に流れない）" "404" "$(code "$BASE/api/p/$PT/events?t=$PT")"

SEQ_LIVE=$(curl -sN --max-time 2 "$BASE/api/d/events?t=$DT" | grep -m1 '^id:' | tr -d '\r' | cut -d' ' -f2)
host /api/h/share/signal "$B_OFFER" >/dev/null
host /api/h/share/signal "$B_OFFER" >/dev/null
check "★signal は ?since= 再生に混ざらない（ring を通らない）" "0" \
  "$(curl -sN --max-time 2 "$BASE/api/d/events?t=$DT&since=$SEQ_LIVE" | grep -c 'share-signal')"
check "state の snapshot に共有状態が載る（再接続で直る）" "connecting" "$(get /api/d/state | FIELD share.state)"

check "上映が live を報告できる（初フレームの合図）" "live" "$(DSIG /api/d/share/report "$B_LIVE" | FIELD share.state)"
check "live 報告の state を間違えると 422" "422" "$(code -X POST -H "x-rt-token: $DT" -H 'content-type: application/json' --data-binary "$B_STATEOFF" "$BASE/api/d/share/report")"
check "live 以外の報告は 422（off を上映から押せない）" "422" "$(code -X POST -H "x-rt-token: $DT" -H 'content-type: application/json' --data-binary "$B_OFFER" "$BASE/api/d/share/report")"

# ★共有が live でも弾幕が届くこと（同じ SSE 経路を共有が奪わない・圧縮で溜めない）
SSE_MIX=/tmp/rt-share-mix.txt
: > "$SSE_MIX"
curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" > "$SSE_MIX" 2>/dev/null &
sleep 0.4
B_MIX=$(J_TEXT "共有中でも流れる")
IP_M=203.0.113.77
check "共有中に投稿できる" "201" "$(pad comments "$B_MIX" $IP_M)"
wait
check "★live でも弾幕は届く（共有と弾幕が同じ 1 本で両立）" "yes" "$(grep -q '共有中でも流れる' "$SSE_MIX" && echo yes || echo no)"

check "export には共有を残さない（再開後に嘘の共有中を出さない）" "off" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | FIELD session.share.state)"

check "stop で off に戻る" "off" "$(host /api/h/share/stop '{}' | FIELD share.state)"
check "★stop は冪等（何回押しても 200）" "200" "$(code -X POST -H "x-rt-token: $HT" -H 'content-type: application/json' --data-binary '{}' "$BASE/api/h/share/stop")"
check "stop 後の signal は届かない（上映は待たない）" "off" "$(get /api/d/state | FIELD share.state)"
check "★stop 後の live 報告は捨てる（409。黒枠を復活させない）" "409" "$(code -X POST -H "x-rt-token: $DT" -H 'content-type: application/json' --data-binary "$B_LIVE" "$BASE/api/d/share/report")"
check "stop 後に投稿が動く（off は共有だけの状態）" "201" "$(pad comments "$B_MIX" $IP_M)"

echo "=== 字幕（P22: マイク → relay → 上映。本文は状態にも記録にもしない。総スイッチだけ control） ==="
mic() { curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/api/m/subtitle" -H "x-rt-token: $1" \
  -H "x-forwarded-for: $2" -H 'content-type: application/json' --data-binary "$3"; }
B_SUB_FINAL=$(python3 -c 'import json,sys;print(json.dumps({"text":sys.argv[1],"final":True}))' "テスト字幕です")
B_SUB_INT=$(python3 -c 'import json,sys;print(json.dumps({"text":sys.argv[1],"final":False}))' "書きかけの")
B_SUB_CLEAR=$(python3 -c 'import json;print(json.dumps({"text":"","final":True}))')
B_SUB_120=$(python3 -c 'import json;print(json.dumps({"text":"あ"*120,"final":True}))')
B_SUB_121=$(python3 -c 'import json;print(json.dumps({"text":"あ"*121,"final":True}))')
check "/m/<M> が開く（マイク画面）" "200" "$(code "$BASE/m/$MT")"
check "/m 誤トークンは 404 同型" "404" "$(code "$BASE/m/$FAKE")"
check "字幕 POST（final）は 200" "200" "$(mic "$MT" "$IP_R" "$B_SUB_FINAL")"
check "字幕 POST（interim）も 200" "200" "$(mic "$MT" "$IP_R" "$B_SUB_INT")"
check "空 text（消去指示）も通す" "200" "$(mic "$MT" "$IP_R" "$B_SUB_CLEAR")"
check "120 字は 200" "200" "$(mic "$MT" "$IP_R" "$B_SUB_120")"
check "121 字は 422（超えはマイク画面側が切る運用）" "422" "$(mic "$MT" "$IP_R" "$B_SUB_121")"
check "壊れた JSON は 422" "422" "$(mic "$MT" "$IP_R" 'not json')"
check "参加者トークンは送れない（404 同型）" "404" "$(mic "$PT" "$IP_R" "$B_SUB_FINAL")"
check "司会トークンでも送れない（404 同型。書き込み口はマイク 1 本）" "404" "$(mic "$HT" "$IP_R" "$B_SUB_FINAL")"
SEQ_SUB=$(get /api/d/state | FIELD seq)
check "★字幕で seq は進まない（relay で ring を通らない＝再接続再生に古い速報が混ざらない）" "$SEQ_SUB" "$(get /api/d/state | FIELD seq)"
SUB_D=/tmp/rt-sub-d.txt
SUB_H=/tmp/rt-sub-h.txt
: > "$SUB_D"
: > "$SUB_H"
curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" > "$SUB_D" 2>/dev/null &
curl -sN --max-time 3 "$BASE/api/h/events?t=$HT" > "$SUB_H" 2>/dev/null &
sleep 0.5
mic "$MT" "$IP_R" "$B_SUB_FINAL" >/dev/null
mic "$MT" "$IP_R" "$B_SUB_CLEAR" >/dev/null
wait
check "★字幕が上映へ SSE で届く（final + 消去の 2 個）" "2" "$(grep -c 'event: subtitle' "$SUB_D")"
check "字幕のフレームに id: が付かない（last-event-id を汚さない）" "0" "$(grep -c '^id: 0' "$SUB_D")"
check "字幕は司会に流れない（司会は上映を見られる）" "0" "$(grep -c 'event: subtitle' "$SUB_H")"
check "字幕を打っても snapshot の seq は不変（状態を持たない）" "$SEQ_SUB" "$(get /api/d/state | FIELD seq)"
check "export に字幕は残らない（拍手・共有と同じその場限りの演出）" "0" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | grep -c テスト字幕です)"
check "5 本打っても 429 にならない（字幕は投稿 10 件/分と別バケット）" "200" "$(mic "$MT" "$IP_R" "$B_SUB_FINAL")"

# 司会からの総スイッチ（control.subtitles）。OFF のあいだサーバは中継しない
B_SUB_OFF=$(python3 -c 'import json;print(json.dumps({"subtitles":False}))')
B_SUB_ON=$(python3 -c 'import json;print(json.dumps({"subtitles":True}))')
check "司会が字幕をとめる（/api/h/control の subtitles）" "False" "$(host /api/h/control "$B_SUB_OFF" | FIELD subtitles)"
check "OFF の射影に control.subtitles=false（司会・上映は F5 でも真実が戻る）" "False" "$(get /api/d/state | FIELD control.subtitles)"
SUB_OFF=/tmp/rt-sub-off.txt
: > "$SUB_OFF"
curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" > "$SUB_OFF" 2>/dev/null &
sleep 0.5
check "OFF のあいだマイクの POST は 200 のまま（認識は走り続ける。届かないだけ）" "200" "$(mic "$MT" "$IP_R" "$B_SUB_FINAL")"
wait
check "★OFF のあいだ上映に subtitle は 1 個も来ない（サーバが中継しない）" "0" "$(grep -c 'event: subtitle' "$SUB_OFF")"
check "字幕を再開する" "True" "$(host /api/h/control "$B_SUB_ON" | FIELD subtitles)"
SUB_ON=/tmp/rt-sub-on.txt
: > "$SUB_ON"
curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" > "$SUB_ON" 2>/dev/null &
sleep 0.5
mic "$MT" "$IP_R" "$B_SUB_FINAL" >/dev/null
wait
check "再開後は再び上映へ中継される" "1" "$(grep -c 'event: subtitle' "$SUB_ON")"
check "export の control に subtitles が残る（resume で司会 OFF を復旧）" "True" "$(curl -s -H "x-rt-token: $HT" "$BASE/api/h/export" | FIELD session.control.subtitles)"

echo "=== SSE ==="
STREAM=$(curl -sN --max-time 3 "$BASE/api/h/events?t=$HT" | head -c 600)
check "初フレームは snapshot" "event: snapshot" "$(echo "$STREAM" | grep -m1 '^event:' | tr -d '\r')"
SEQ=$(echo "$STREAM" | grep -m1 '^id:' | tr -d '\r' | cut -d' ' -f2)
B_NEW=$(J_TEXT "差分で届く")
check "差分テスト用の投稿" "201" "$(pad comments "$B_NEW" $IP_C)"
check "since 次回は差分のみ" "event: item" "$(curl -sN --max-time 3 "$BASE/api/h/events?t=$HT&since=$SEQ" | grep -m1 '^event:' | tr -d '\r')"
check "未知の seq は snapshot" "event: snapshot" "$(curl -sN --max-time 3 "$BASE/api/h/events?t=$HT&since=999999" | grep -m1 '^event:' | tr -d '\r')"
check "上映に topics は来ない" "0" "$(curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" | grep -c 'event: topics')"
check "上映に質問は流れない" "0" "$(curl -sN --max-time 3 "$BASE/api/d/events?t=$DT" | grep -c '"kind":"question"')"

echo "=== レート制限（IP $IP_R / 10 件/分） ==="
B_RUSH=$(J_TEXT "rush")
i=1
while [ $i -le 9 ]; do pad comments "$B_RUSH" $IP_R >/dev/null; i=$((i + 1)); done
check "10 件目は通る" "201" "$(pad comments "$B_RUSH" $IP_R)"
check "11 件目は 429" "429" "$(pad comments "$B_RUSH" $IP_R)"
check "別 IP は影響されない" "201" "$(pad comments "$B_RUSH" $IP_C)"

# 心拍確認は 25 秒かかるので明示的に呼ぶ（Bun の idleTimeout 既定 8 秒が SSE を切る回帰テスト）
if [ "${HB:-0}" = "1" ]; then
  echo "=== heartbeat（無通信 25 秒。遅い） ==="
  echo "  待っている間 1 件も打ち込まないこと"
  N=$(curl -sN --max-time 25 "$BASE/api/d/events?t=$DT" | grep -c '^event: hb')
  check "heartbeat が 1 本以上来る" "yes" "$(if [ "${N:-0}" -ge 1 ]; then echo yes; else echo no; fi)"
  echo "  (${N:-0} 本受信)"
fi

echo
echo "pass=$pass fail=$fail"
[ $fail -eq 0 ]
