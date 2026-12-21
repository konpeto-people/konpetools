/**
 * 起動の検査（表示・終了・設定。API は `check-api.sh` が見る）。
 * LT-System `scripts/check-start.ts` の移植（plan-lt-port.md 手順3）。
 * **Phase A の対象は `../LT-System` の bun サーバ**（`LT_DIR` env で差し替え可）。
 * M17 で `KonpeTools --lt-serve` に向けた同等検査に作り替える（plan-presentation-server.md P-D）。
 * 元の仕様は LT-System `doc/plan-start-script.md`。対象は実在した失敗の回帰:
 *   1. SIGINT で export が 1 個、**壊れずに**書けている（async 書き込みだと消えていた）
 *   2. QR が 1 個だけ、参加者 URL の下に出る（司会 URL の横に出ない）
 *   3. `--funnel` が失敗してもサーバは落ちない（tailscale が無い / 壊れている は日常）
 *   4. `.env` の base URL が QR に載り、**空値は未指定扱い**（空だと QR が `/p/<token>` になった）
 *   5. `--open` が**司会 URL を localhost で**叩く（base が LAN IP でも localhost）。bun 実行は既定で叩かない
 *   （旧 6/7 の内蔵 exe・焼き込み base 節は Bun exe 退役で削除。M17 で --lt-serve 側に再建）
 *
 * bash にしない理由: macOS の bash 3.2 は `$( )` 内の引用符で JSON を壊す（LT-System `doc/kb-dev-loop.md`）。
 * caffeinate のアサーション自体はエージェントシェルから作れない（環境依存）ので人側確認。
 */
import { alive, check, readLines, skip, summary, tokenFrom } from "./check-harness";

const PORT = Number(process.env.PORT || 8799);
const BASE = `http://localhost:${PORT}`;
const TMP = `/tmp/rt-check-start-${process.pid}`;
const SAVE = `${TMP}/autosave.json`;
// LT-System の bun サーバ（Phase A の検査対象）。M17 で検査対象が KonpeTools（`--lt-serve`）へ切り替わる
// （`plan-lt-port.md` / `plan-presentation-server.md` P-D）。env `LT_DIR` で差し替え可
const LT_DIR = process.env.LT_DIR ?? `${import.meta.dir}/../../../LT-System`;
/** cwd に依存せずエントリポイントを持つ（.env 検査で cwd を移す） */
const MAIN = `${LT_DIR}/apps/server/src/main.ts`;

/** 1 回分の起動。stdout/stderr を溜めながら healthz を待つ */
async function boot(
  args: string[],
  env: Record<string, string> = {},
  opts: { port?: number; cwd?: string; dotenv?: string; exe?: string } = {},
) {
  const port = opts.port ?? PORT;
  const base = `http://localhost:${port}`;
  // Bun は起動時の cwd から .env を読む（実測）。一時 dir に置けば repo の .env を汚さない
  if (opts.cwd && opts.dotenv !== undefined) await Bun.write(`${opts.cwd}/.env`, opts.dotenv);
  const child = Bun.spawn(opts.exe ? [opts.exe, ...args] : [process.execPath, MAIN, ...args], {
    cwd: opts.cwd ?? process.cwd(),
    env: {
      ...process.env,
      PORT: String(port),
      AUTOSAVE: SAVE,
      RATE_LIMIT_PER_MIN: "10000",
      WEB_DIST: `${LT_DIR}/apps/web/dist`, // cwd を移しても静的配列が壊れないようにする
      ...env,
    },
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
  await Bun.sleep(200); // QR 出力が書き終わるのを少し待つ
  return {
    out: () => buf.join(""),
    /** Ctrl-C と同じ SIGINT。終了処理（save → 報告）まで通す */
    interrupt: async () => {
      child.kill(2);
      await Bun.sleep(900);
    },
  };
}

/** QR の上下辺（明る地だけの行）を数える。1 個なら 2、2 個出れば 4 */
const qrBorders = (out: string): number =>
  out.split("\n").filter((line) => line.includes("[47m") && !line.includes("[40m")).length;

await Bun.spawnSync(["rm", "-rf", TMP]);

console.log("=== 起動表示 ===");
const first = await boot([]);
const out1 = first.out();
const p1 = tokenFrom(out1, "p");
const d1 = tokenFrom(out1, "d");
const h1 = tokenFrom(out1, "h");
check("3 URL すべて出る", "yes", p1 && d1 && h1 ? "yes" : "no");
check("QR は 1 個だけ（上下辺 = 2 行）", "2", qrBorders(out1));
check(
  "QR は参加者 URL の下・司会 URL より上",
  "true,true",
  [out1.indexOf(`/p/${p1}`) < out1.indexOf("[47m"), out1.indexOf("[47m") < out1.indexOf(`司会`)].join(","),
);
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
// PATH を空にして tailscale を「無い」状態にする（**本物の funnel を開かない**）。
// Bun.spawnSync はバイナリが無いと throw するので、この枝は catch の方を通る。
await Bun.spawnSync(["mkdir", "-p", `${TMP}/emptybin`]);
const funneled = await boot(["--funnel"], { PATH: `${TMP}/emptybin` });
check("healthz が生きている（funnel の失敗で落ちない）", true, await alive(BASE));
check("LAN IP で続行すると報告する", true, /LAN IP のまま続けます/.test(funneled.out()));
check("banner も LAN IP 版だと正直に書く", true, /開けませんでした/.test(funneled.out()));
await funneled.interrupt();

console.log("=== --funnel 成功経路（PATH に偽 tailscale。外部には開かない）===");
// `run()` は PATH を解決するので、偽バイナリを置けば成功系も検査できる。
// tailscale は**失敗しても exit 0** を返す（実測）ので、判定が exit code でないことをここでも守る。
const BIN = `${TMP}/fakebin`;
const CALLS = `${TMP}/tailscale-calls.log`;
await Bun.spawnSync(["mkdir", "-p", BIN]);
await Bun.write(
  `${BIN}/tailscale`,
  `#!/bin/sh
echo "$@" >> "$FAKE_TAILSCALE_LOG"
[ "$1" = "funnel" ] && [ "$2" = "--reset" ] && { echo "funnel reset"; exit 0; }
echo "https://rt.example.ts.net/"
`,
);
await Bun.spawnSync(["chmod", "+x", `${BIN}/tailscale`]);
const up = await boot(["--funnel"], { PATH: BIN, FAKE_TAILSCALE_LOG: CALLS });
const out3 = up.out();
const p3 = tokenFrom(out3, "p");
check("funnel URL を banner に出す", true, /funnel: 開いています https:\/\/rt\.example\.ts\.net/.test(out3));
check("★QR に載る URL が funnel ドメイン名（LAN IP だと外部から開けない）", true, out3.includes(`https://rt.example.ts.net/p/${p3}`));
check("URL 連結が `//p/` になっていない（tailscale の出力は末尾 `/` 付き）", false, out3.includes("//p/"));
check("開けたときに「開けませんでした」と嘘を言わない", false, /LAN IP のまま続けます/.test(out3));
await up.interrupt();
const calls = await readLines(CALLS, "");
check("起動時に `funnel <port>` を叩く", `funnel ${PORT}`, calls[0] ?? "-");
check("★終了時に `funnel --reset`（外部に開けたまま終わらない）", "funnel --reset", calls[calls.length - 1] ?? "-");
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
// （`kb-start-script.md` §4）。`Bun.openInBrowser` は Bun 1.4.4 に**無い**のでこの形（plan §1）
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
check("開いたことを banner に出す", true, /localhost で開いた/.test(outOpen));
await opener.interrupt();

await Bun.write(OPENED, "");
const noFlag = await boot([], { PATH: BIN, FAKE_OPEN_LOG: OPENED });
check(
  "既定（--open 無し）は叩かない — dev とこの検査が毎回タブを増やさない",
  "",
  await readLines(OPENED, "叩いた"),
);
await noFlag.interrupt();

// `--no-open` は `--open` に勝つ（実行ファイルは既定 ON なので、押さえるスイッチが要る）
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

console.log("=== .env（base URL・空値・優先順位）===");
// Bun は起動時の cwd から .env を読む（実測）。一時 dir に置いて repo の .env を汚さない
const ENVDIR = `${TMP}/envdir`;
await Bun.spawnSync(["mkdir", "-p", ENVDIR]);

const dot = await boot([], {}, { cwd: ENVDIR, dotenv: "PUBLIC_BASE_URL=https://rt.example.ts.net\nPORT=\n" });
const outDot = dot.out();
check(".env の base が表示に出る", true, /base\s+https:\/\/rt\.example\.ts\.net/.test(outDot));
check("★QR に載る URL が .env のドメイン名", true, outDot.includes("https://rt.example.ts.net/p/"));
check("由来が .env だと書く（環境変数と区別できる）", true, /\.env の PUBLIC_BASE_URL/.test(outDot));
check("https なら secure context 警告を出さない", false, /secure context/.test(outDot));
await dot.interrupt();

const envWins = await boot([], { PUBLIC_BASE_URL: "http://127.0.0.1:9199" }, {
  cwd: ENVDIR,
  dotenv: "PUBLIC_BASE_URL=https://rt.example.ts.net\n",
});
check("環境変数が .env に勝つ（上書きされない）", true, envWins.out().includes("http://127.0.0.1:9199/p/"));
check("そのときの由来ラベルは「環境変数」", true, /環境変数 の PUBLIC_BASE_URL/.test(envWins.out()));
await envWins.interrupt();

// 空値の回帰: `.env.example` をコピーしただけの `PUBLIC_BASE_URL=` で base が空になり、
// QR に載るのが `/p/<token>` になっていた（どのスマホでも開けない URL）
const blank = await boot([], {}, { cwd: ENVDIR, dotenv: "PUBLIC_BASE_URL=\nPORT=\n" });
const outBlank = blank.out();
check("空値なら自動（LAN IP）へ落ちる", true, /base\s+http:\/\/[\w.-]+:8799/.test(outBlank));
check("★QR が http:// で始まる（`/p/` だけになっていない）", true, /参加者\s+http:\/\//.test(outBlank));
await blank.interrupt();

const tsnet = await boot([], {}, { cwd: ENVDIR, dotenv: "PUBLIC_BASE_URL=https://rt.example.ts.net\n" });
check("ts.net なら Funnel を案内する（開かないと会場が全滅する）", true, /Tailscale の名前/.test(tsnet.out()));
await tsnet.interrupt();

const plain = await boot([], {}, { cwd: ENVDIR, dotenv: "PUBLIC_BASE_URL=http://10.0.0.5:8787\n" });
check("http の外部アドレスは secure context 警告（コピー・共有が死む）", true, /secure context/.test(plain.out()));
check("警告してもサーバは落とさない", true, await alive(BASE));
await plain.interrupt();

const localUrl = await boot([], {}, { cwd: ENVDIR, dotenv: `PUBLIC_BASE_URL=http://localhost:${PORT}\n` });
check("localhost は警告しない（鳴らしていい警告だけ鳴らす）", false, /secure context/.test(localUrl.out()));
await localUrl.interrupt();

// `PORT=` 空 → `Number("")` = 0 = ランダムポート、を踏んでいないか。8787 が空いているときだけ見る
if (await alive("http://localhost:8787")) {
  skip("PORT 空 → 既定 8787", "8787 が使用中");
} else {
  const def = await boot([], { PORT: "" }, { port: 8787 });
  check("PORT 空なら既定の 8787 に立つ", true, /:8787/.test(def.out()));
  await def.interrupt();
}

console.log("=== 実行ファイル（旧 `bun build --compile` 内蔵 exe）===");
// Bun 内蔵 exe（`lts`）は Swift 版に置き換わるため退役（D-16: Swift 版 1 本に寄せる・LT-System P23）。
// M17 以降、この節は `KonpeTools.app/Contents/MacOS/KonpeTools --lt-serve`
// に対する同等検査として作り直す（`doc/plan-presentation-server.md` P-D）
skip("実行ファイルの内蔵画面・保存・焼き込み base", "Bun exe は退役済み。M17 で KonpeTools --lt-serve に向けて走る");

await Bun.spawnSync(["rm", "-rf", TMP]);
if (summary() > 0) process.exit(1);

export {}; // top-level await を使えるように（bun は module 実行だが tsc が判定できない）
