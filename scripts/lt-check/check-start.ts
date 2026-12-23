/**
 * 起動の検査（表示・終了・設定。API は `check-api.sh` が見る）。
 * LT-System `scripts/check-start.ts` の M20 書き換え版（plan-presentation-server.md P-D）。
 * **検査対象は `KonpeTools --lt-serve`**（`KONPE_BIN` env で差し替え可）。
 * 元の仕様は LT-System `doc/plan-start-script.md`。対象は実在した失敗の回帰:
 *   1. SIGINT で export が 1 個、**壊れずに**書けている（async 書き込みだと消えていた）
 *   2. ターミナルに QR を描かない（QR の実体は api の qr.svg。GUI=司会モーダルが本体）
 *      + 司会トークンが banner に 1 回だけ（よそに漏れない）
 *   3. `--funnel` が失敗してもサーバは落ちない（tailscale が無い / 壊れている は日常）
 *   4. base の空値は未指定扱い（空だと URL が `/p/<token>` になった実測の回帰）
 *   5. `--open` が**司会 URL を localhost で**叩く（base が LAN IP でも localhost）
 *
 * `.env` の節は bun 専用だったため env 変数版に置き換えた（KonpeTools は .env を読まない。
 * plan-presentation-server.md「env 上書きは検査互換のため維持」）。
 * bash にしない理由: macOS の bash 3.2 は `$( )` 内の引用符で JSON を壊す（LT-System `doc/kb-dev-loop.md`）。
 */
import { alive, check, readLines, skip, summary, tokenFrom } from "./check-harness";

const PORT = Number(process.env.PORT || 8799);
const BASE = `http://localhost:${PORT}`;
const TMP = `/tmp/rt-check-start-${process.pid}`;
const SAVE = `${TMP}/autosave.json`;
// 検査対象の実行ファイル。既定は build-check の Debug ビルド（`scripts/build.sh` 品なら KONPE_BIN で指す）
const KONPE =
  process.env.KONPE_BIN ??
  `${import.meta.dir}/../../build-check/Build/Products/Debug/KonpeTools.app/Contents/MacOS/KonpeTools`;

/** 1 回分の起動。stdout/stderr を溜めながら healthz を待つ */
async function boot(args: string[], env: Record<string, string> = {}, opts: { port?: number } = {}) {
  const port = opts.port ?? PORT;
  const base = `http://localhost:${port}`;
  // **設定タブ（UserDefaults）を巻き込まない**: 開発機に base URL が入っていると
  // 「env 空 → 自動 LAN IP」検査が機械依存で落ちる（2026-12-22 実測）。
  // HOME 隔離は **cfprefsd が UID+bundle ID で cache するため効かなかった**（同じ日実測）。
  // UserDefaults の argument domain（`-key value` は standard より優先）で空値を上書きする
  const child = Bun.spawn([KONPE, "--lt-serve", ...args, "-presentationBaseURL", ""], {
    env: { ...process.env, PORT: String(port), AUTOSAVE: SAVE, RATE_LIMIT_PER_MIN: "10000", ...env },
    stdout: "pipe",
    stderr: "pipe",
  });
  const buf: string[] = [];
  const drain = (stream: ReadableStream<Uint8Array>) =>
    (async () => {
      const reader = stream.getReader();
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        buf.push(new TextDecoder().decode(value));
      }
    })();
  void drain(child.stdout);
  void drain(child.stderr);

  for (let i = 0; i < 40; i++) {
    if (await alive(base)) break;
    await Bun.sleep(250);
  }
  await Bun.sleep(200); // banner が書き終わるのを少し待つ
  return {
    out: () => buf.join(""),
    /** Ctrl-C と同じ SIGINT。終了処理（save → 報告）まで通す */
    interrupt: async () => {
      child.kill(2);
      await Bun.sleep(900);
    },
  };
}

if (!(await Bun.file(KONPE).exists())) {
  console.error(`検査対象が見つからない: ${KONPE}\n（先に build-check を通すか KONPE_BIN を指定して）`);
  process.exit(2);
}
await Bun.spawnSync(["rm", "-rf", TMP]);

console.log("=== 起動表示 ===");
const first = await boot([]);
const out1 = first.out();
const p1 = tokenFrom(out1, "p");
const d1 = tokenFrom(out1, "d");
const h1 = tokenFrom(out1, "h");
check("3 URL すべて出る", "yes", p1 && d1 && h1 ? "yes" : "no");
// ターミナルの QR 描画は撤退した（QR の実体は /api/*/qr.svg で、Vision 復号検査が正しさを担保。
// 司会モーダルが本体の GUI 所以、stdout に出す意味がない）。押さえるのは**漏れ**の回帰:
check("ターミナルに QR 描画なし（ANSI ブロック不出力）", false, out1.includes("[47m"));
check("司会トークンは banner に 1 回だけ（よそに出ない）", 1, (out1.match(new RegExp(h1, "g")) ?? []).length);
check("参加者 URL は 1 回だけ（旧事故: QR が横に漏れた）", 1, (out1.match(new RegExp(`/p/${p1}`, "g")) ?? []).length);
check("既定は funnel 閉（外部に公開しない）", true, /funnel: 閉じています/.test(out1));

console.log("=== SIGINT で export 1 個（同期書き込みの回帰）===");
const posted = "起動検査の1件";
check(
  "投稿 1 件",
  true,
  await fetch(`${BASE}/api/p/${p1}/comments`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ text: posted, nickname: "" }),
  }).then((r) => r.ok),
);
await first.interrupt();

const saved = await Bun.file(SAVE).json().catch(() => null);
check("autosave が読める JSON として存在する", true, saved !== null);
check("投稿が 1 件入っている", posted, saved?.session?.items?.[0]?.text ?? "-");
check(
  "export と同じ form（version / exportedAt / session.tokens）",
  "true,true,true",
  [saved?.version === 1, typeof saved?.exportedAt === "number", !!saved?.session?.tokens?.p].join(","),
);
check("司会 URL を終了時にもう一度出さない（ログにトークンを増やさない）", 1, (first.out().match(/司会/g) ?? []).length);

// 2 回目の起動が同じ SAVE を空のセッションで上書きするので、resume 用にコピーしておく
const SAVE1 = `${TMP}/resume-src.json`;
await Bun.write(SAVE1, await Bun.file(SAVE).text());

console.log("=== 2 回目の起動（トークンローテ + 旧 URL が 404 同型）===");
const second = await boot([]);
const out2 = second.out();
const p2 = tokenFrom(out2, "p");
check("参加者トークンが変わった", true, p2 !== "" && p2 !== p1);
const fresh = await fetch(`${BASE}/api/p/${p2}/onair`);
const stale = await fetch(`${BASE}/api/p/${p1}/onair`);
const bogus = await fetch(`${BASE}/api/p/${"a".repeat(22)}/onair`);
check("新 200 / 旧 404 / 偽物 404", "200,404,404", [fresh.status, stale.status, bogus.status].join(","));
check("旧 URL が偽物と**同じ本文**（セッション存在を漏らさない）", true, (await stale.text()) === (await bogus.text()));
await second.interrupt();

console.log("=== --resume（base をその回へ差し替え / 司会が配る URL）===");
// 保存された JSON の baseUrl は**その回**のもの。会場が変わればホストも変わる（P10 の QR が
// 昨日の URL になったら配れない）。`--resume` は起動時に解決した base へ必ず差し替える
const resumed = await boot(["--resume", SAVE1], { PUBLIC_BASE_URL: "http://10.9.9.9:8787" });
const outR = resumed.out();
check("投稿が復旧している", true, /items 1\)/.test(outR));
check("base をその回のものへ差し替える（保存された URL を引きずらない）", true,
  /base は .* → http:\/\/10\.9\.9\.9:8787/.test(outR));
const urlsRes = await fetch(`${BASE}/api/h/urls`, { headers: { "x-rt-token": tokenFrom(outR, "h") } });
const urlsBody = (await urlsRes.json().catch(() => null)) as { base?: string; participant?: string } | null;
check("resume 後の /api/h/urls が 200", 200, urlsRes.status);
check("★resume 後に配る URL / QR が今日の base", "http://10.9.9.9:8787", urlsBody?.base ?? "-");
check("その URL が参加者 URL（QR と同じ）", true, (urlsBody?.participant ?? "").startsWith("http://10.9.9.9:8787/p/"));
// 共有はライブ専用の状態。保存に「共有中」が残っていると、再開した上映が黒い枠で待つことになる
const stateR = await fetch(`${BASE}/api/d/state`, { headers: { "x-rt-token": tokenFrom(outR, "d") } });
const shareR = ((await stateR.json().catch(() => null)) as { share?: { state?: string } } | null)?.share;
check("★resume 後は共有が off（嘘の「共有中」を復旧させない）", "off", shareR?.state ?? "-");
await resumed.interrupt();

console.log("=== --funnel: 失敗しても落とさない ===");
// PATH を空にして tailscale を「無い」状態にする（**本物の funnel を開かない**）
await Bun.spawnSync(["mkdir", "-p", `${TMP}/emptybin`]);
const funneled = await boot(["--funnel"], { PATH: `${TMP}/emptybin` });
check("healthz が生きている（funnel の失敗で落ちない）", true, await alive(BASE));
check("LAN IP で続行すると報告する", true, /LAN IP のまま続けます/.test(funneled.out()));
check("banner も LAN IP 版だと正直に書く", true, /開けませんでした/.test(funneled.out()));
await funneled.interrupt();

console.log("=== --funnel 成功経路（PATH に偽 tailscale。外部には開かない）===");
// tailscale は**失敗しても exit 0** を返す（実測）ので、判定が exit code でないことをここでも守る
const BIN = `${TMP}/fakebin`;
const CALLS = `${TMP}/tailscale-calls.log`;
await Bun.spawnSync(["mkdir", "-p", BIN]);
await Bun.write(
  `${BIN}/tailscale`,
  `#!/bin/sh
echo "$@" >> "$FAKE_TAILSCALE_LOG"
[ "$1" = "funnel" ] && [ "$2" = "reset" ] && { echo "funnel reset"; exit 0; }
echo "https://rt.example.ts.net/"
`,
);
await Bun.spawnSync(["chmod", "+x", `${BIN}/tailscale`]);
const up = await boot(["--funnel"], { PATH: BIN, FAKE_TAILSCALE_LOG: CALLS });
const out3 = up.out();
const p3 = tokenFrom(out3, "p");
check("funnel URL を banner に出す", true, /funnel: 開いています https:\/\/rt\.example\.ts\.net/.test(out3));
check("★参加者 URL が funnel ドメイン名（LAN IP だと外部から開けない）", true, out3.includes(`https://rt.example.ts.net/p/${p3}`));
check("URL 連結が `//p/` になっていない（tailscale の出力は末尾 `/` 付き）", false, out3.includes("//p/"));
check("開けたときに「開けませんでした」と嘘を言わない", false, /LAN IP のまま続けます/.test(out3));
await up.interrupt();
const calls = await readLines(CALLS, "");
check("起動時に `funnel --bg <port>` を叩く（1.52+ 構文。--bg 無しは前景で返らない）", `funnel --bg ${PORT}`, calls[0] ?? "-");
check("★終了時に `funnel reset`（外部に開けたまま終わらない。旧 --reset は 1.52+ で消えた）", "funnel reset", calls[calls.length - 1] ?? "-");
check("閉じたことを報告する", true, /funnel を閉じた/.test(up.out()));

console.log("=== 電源警告（pmset を偽バイナリに差し替えて両分岐を見る）===");
// この検査機が充電中かどうかに関係なく決定的にしたいので、実 pmset は使わない
await Bun.write(
  `${BIN}/pmset`,
  `#!/bin/sh
if [ "$FAKE_POWER" = "bat" ]; then
  echo "Now drawing from 'Battery Power'"; echo " -InternalBattery-0 (id=1)\\t92%; discharging; 3:12 remaining present: true"
else
  echo "Now drawing from 'AC Power'"; echo " -InternalBattery-0 (id=1)\\t100%; charged; 0:00 remaining present: true"
fi
`,
);
await Bun.spawnSync(["chmod", "+x", `${BIN}/pmset`]);
const onBattery = await boot([], { PATH: BIN, FAKE_POWER: "bat" });
check("バッテリー駆動なら 1 行警告（caffeinate -s が効かない条件）", true, /電源ケーブルが接続されていません/.test(onBattery.out()));
await onBattery.interrupt();
const onAC = await boot([], { PATH: BIN, FAKE_POWER: "ac" });
check("AC 電源なら警告を出さない（鳴らしていい警告だけ鳴らす）", false, /電源ケーブル/.test(onAC.out()));
await onAC.interrupt();

console.log("=== --open（司会画面を localhost で開く）===");
// 実ブラウザを開かずに「何を叩いたか」見る。`open` は PATH を見るので偽バイナリで検査できる
await Bun.write(
  `${BIN}/open`,
  `#!/bin/sh
echo "$@" >> "$FAKE_OPEN_LOG"
`,
);
await Bun.spawnSync(["chmod", "+x", `${BIN}/open`]);
const OPENED = `${TMP}/open-calls.log`;
// base が http の LAN アドレスでも、**司会は localhost** で開く（コピーと画面共有は secure context 限定）
const opener = await boot(["--open"], {
  PATH: BIN,
  PUBLIC_BASE_URL: "http://10.9.9.9:8787",
  FAKE_OPEN_LOG: OPENED,
});
const outOpen = opener.out();
const openCalls = await readLines(OPENED, "");
check("--open ならブラウザを 1 回だけ叩く", 1, openCalls.length);
check(
  "★開く URL が base でなく localhost の司会 URL（LAN IP の http だとコピーと共有が黙って死む）",
  `http://localhost:${PORT}/h/${tokenFrom(outOpen, "h")}`,
  openCalls[0] ?? "-",
);
// ✔ 行は open の実行「後」に書かれる（banner 本体を先に Flush する設計）。readLines の待機で
// open は完了しているはずなので、.stdout 側も少し流してから見る
await Bun.sleep(300);
check("開いたことを banner に出す", true, /localhost で開いた/.test(opener.out()));
await opener.interrupt();

await Bun.write(OPENED, "");
const noFlag = await boot([], { PATH: BIN, FAKE_OPEN_LOG: OPENED });
check(
  "既定（--open 無し）は叩かない — この検査が毎回タブを増やさない",
  "",
  await readLines(OPENED, "叩いた"),
);
await noFlag.interrupt();

// `--no-open` は `--open` に勝つ（ヘッドレス・検査が押さえられるスイッチ）
await Bun.write(OPENED, "");
const forcedOff = await boot(["--open", "--no-open"], { PATH: BIN, FAKE_OPEN_LOG: OPENED });
check(
  "`--no-open` が `--open` に勝つ（ssh・ヘッドレス・検査が押さえられる）",
  "",
  await readLines(OPENED, "叩いた"),
);
await forcedOff.interrupt();

// `open` の無い環境（ssh・ヘッドレス）。開けないだけで起動が落ちる、が一番痛い
const noOpenBin = await boot(["--open"], { PATH: `${TMP}/emptybin` });
check("open が無くてもサーバは立つ", true, await alive(BASE));
check(
  "開けなかったときは手で開く URL を出す",
  true,
  new RegExp(`ブラウザを開けなかった。http://localhost:${PORT}/h/`).test(noOpenBin.out()),
);
await noOpenBin.interrupt();

console.log("=== base の解決と警告（env。空値・優先順位は bun .env 節の env 版）===");
const dot = await boot([], { PUBLIC_BASE_URL: "https://rt.example.ts.net" });
const outDot = dot.out();
check("PUBLIC_BASE_URL が表示に出る", true, /base\s+https:\/\/rt\.example\.ts\.net/.test(outDot));
check("★参加者 URL が指定ドメイン名", true, outDot.includes("https://rt.example.ts.net/p/"));
check("由来が環境変数だと書く", true, /環境変数 の PUBLIC_BASE_URL/.test(outDot));
check("https なら secure context 警告を出さない", false, /secure context/.test(outDot));
await dot.interrupt();

// 空値の回帰: `PUBLIC_BASE_URL=`（空）で base が空になり、URL が `/p/<token>` になっていた（実測）
const blank = await boot([], { PUBLIC_BASE_URL: "" });
const outBlank = blank.out();
check("空値なら自動（LAN IP）へ落ちる", true, /base\s+http:\/\/[\w.-]+:8799/.test(outBlank));
check("★参加者 URL が http:// で始まる（`/p/` だけになっていない）", true, /参加者\s+http:\/\//.test(outBlank));
await blank.interrupt();

const tsnet = await boot([], { PUBLIC_BASE_URL: "https://rt.example.ts.net" });
check("ts.net なら Funnel を案内する（開かないと会場が全滅する）", true, /Tailscale の名前/.test(tsnet.out()));
await tsnet.interrupt();

const plain = await boot([], { PUBLIC_BASE_URL: "http://10.0.0.5:8787" });
check("http の外部アドレスは secure context 警告（コピー・共有が死む）", true, /secure context/.test(plain.out()));
check("警告してもサーバは落とさない", true, await alive(BASE));
await plain.interrupt();

const localUrl = await boot([], { PUBLIC_BASE_URL: `http://localhost:${PORT}` });
check("localhost は警告しない（鳴らしていい警告だけ鳴らす）", false, /secure context/.test(localUrl.out()));
await localUrl.interrupt();

// `PORT=` 空 → 0 = ランダムポート、を踏んでいないか。8787 が空いているときだけ見る
if (await alive("http://localhost:8787")) {
  skip("PORT 空 → 既定 8787", "8787 が使用中");
} else {
  const def = await boot([], { PORT: "" }, { port: 8787 });
  check("PORT 空なら既定の 8787 に立つ", true, /:8787/.test(def.out()));
  await def.interrupt();
}

console.log("=== bind 失敗（ポート競合）→ 競合解消で再起動できる（R8 の回帰）===");
// 実測バグ（2026-12-22・ユーザー実機）: bind 失敗後もプロセスが生き続け（CLI）、GUI では死んだ
// サーバが running のまま残留して、以後の起動が silent no-op になった。期待挙動:
// bind 失敗は**即 exit**、競合が消えれば**同じポートに立てる**
const CONFLICT_PORT = 8808;
let occupier: ReturnType<typeof Bun.serve> | null = null;
try {
  occupier = Bun.serve({ port: CONFLICT_PORT, fetch: () => new Response("occupied") });
} catch {}
if (!occupier) {
  skip("bind 失敗 → 競合解消 → 再起動", `${CONFLICT_PORT} が占有できない（他程序中）`);
} else {
  const collide = Bun.spawn([KONPE, "--lt-serve", "-presentationBaseURL", ""], {
    env: { ...process.env, PORT: String(CONFLICT_PORT), AUTOSAVE: SAVE, RATE_LIMIT_PER_MIN: "10000" },
    stdout: "pipe",
    stderr: "pipe",
  });
  const outcome = await Promise.race([
    collide.exited.then(() => "exit" as const),
    Bun.sleep(5000).then(() => "alive" as const),
  ]);
  check("ポート競合 → bind 失敗で終了（listen できずに生き続けない）", "exit", outcome);
  if (outcome === "alive") collide.kill(2); // 旧バグのままハングしていないかの保険
  const collideErr = new TextDecoder().decode(await new Response(collide.stderr).arrayBuffer());
  check("bind 失敗を明示（「起動失敗」＋エラーが続く）", true, /起動失敗/.test(collideErr));
  occupier.stop(true);
  await Bun.sleep(300);
  const revived = await boot([], {}, { port: CONFLICT_PORT });
  check("★競合が消えたら同じポートに再投入できる（以後ずっと起動不可の回帰）", true, await alive(`http://localhost:${CONFLICT_PORT}`));
  await revived.interrupt();
}

await Bun.spawnSync(["rm", "-rf", TMP]);
if (summary() > 0) process.exit(1);

export {}; // top-level await を使えるように（bun は module 実行だが tsc が判定できない）
