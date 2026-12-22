/**
 * headless Chrome を CDP で動かして司会画面の UI を実測する検査（LT-System `check-browser.ts` の
 * M17 移植。**検査対象は KonpeTools の Swift サーバ**）。
 * ★エージェント用シェルでは Chrome が起動しない（`caffeinate` のアサーションと同じ制約）ため、
 * **Terminal.app で実行して緑を確認するまで信用しないこと**（`doc/kb-signing-tcc.md` と同じ世界）。
 *
 *   # ターミナル 1: Swift サーバ（build-check 品で可。headless でも）
 *   build-check/Build/Products/Debug/KonpeTools.app/Contents/MacOS/KonpeTools --lt-serve --no-open -presentationBaseURL ""
 *   # 末尾の `-presentationBaseURL ""` は**設定タブ（UserDefaults）の隔離**。開発機に base URL が
 *   # 入っているとモーダルの URL が ts.net になり `^http://` 系の検査が機械依存で落ちる。
 *   # （HOME 隔離は cfprefsd が UID+bundle ID で cache するため効かない。2026-12-22 実測）
 *   # banner から司会トークンを控える
 *   # ターミナル 2:
 *   "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome" \
 *     --headless=new --remote-debugging-port=9333 --user-data-dir=/tmp/rt-chrome about:blank &
 *   /opt/homebrew/bin/bun scripts/lt-check/check-browser.ts http://localhost:8787/h/<司会トークン>
 *
 * 狙いは「コードを読んでも確定できない」ものだけ:
 *   1. モーダルが開く / URL が 3 行 / 司会行は既定マスキング / [表示] で全文
 *   2. QR の `<img>` が実際にロードされる（naturalWidth > 0）
 *   3. コピーが実際にクリップボードへ入る（localhost = secure context の経路）
 *   4. ★**Esc でモーダルだけが閉じ、上映が止まらない**（Host のグローバル Esc との衝突）
 *   5. 背景クリックで閉じる
 *   6. **P18: base ⇄ 127.0.0.1 トグル**（3 行が切り替わる／パス＝トークンは不変／戻ると base）
 */
const BASE = process.env.BASE ?? "http://localhost:8787";
const HOST_URL = process.argv[2] ?? "";
if (!HOST_URL) {
  console.error("usage: bun scripts/lt-check/check-browser.ts <司会 URL>");
  process.exit(1);
}
import { check, summary, tokenFrom } from "./check-harness";

const DBG = "http://127.0.0.1:9333";

// D13: headless Chrome に渡す JS 文字列。**同じものを 4 回 / 3 回書いていた**ので名前を付ける
const OPEN_URLS = `[...document.querySelectorAll(".host-tools .btn")].find(b => b.textContent.includes("URL / QR")).click()`;
const ONAIR_KIND =
  `(async () => (await (await fetch("/api/h/state",{headers:{"x-rt-token":location.pathname.slice(3)}})).json()).onair.kind)()`;

// --- CDP クライアント（最小）---------------------------------------------
type Msg = { id: number; method: string; params?: unknown; sessionId?: string };
let nextId = 1;
const pending = new Map<number, (v: any) => void>();

async function main() {
  const list = await fetch(`${DBG}/json/list`).then((r) => r.json());
  const page = list.find((t: any) => t.type === "page");
  if (!page) throw new Error("page target not found");
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  await new Promise((res, rej) => {
    ws.onopen = res;
    ws.onerror = rej;
  });
  const send = (method: string, params: unknown = {}): Promise<any> =>
    new Promise((res) => {
      const id = nextId++;
      pending.set(id, res);
      ws.send(JSON.stringify({ id, method, params } satisfies Msg));
    });
  ws.onmessage = (ev) => {
    const m = JSON.parse(String(ev.data));
    if (m.id && pending.has(m.id)) {
      pending.get(m.id)!(m);
      pending.delete(m.id);
    }
  };

  await send("Runtime.enable");
  await send("Page.enable");
  await send("Browser.grantPermissions", { origin: BASE, permissions: ["clipboardReadWrite", "clipboardSanitizedWrite"] });
  await send("Page.navigate", { url: HOST_URL });
  await Bun.sleep(1200); // React の初回描画 + Cookie 昇格

  const evalJs = async (expression: string): Promise<any> => {
    const r = await send("Runtime.evaluate", { expression, awaitPromise: true, returnByValue: true });
    if (r.result?.exceptionDetails) throw new Error(JSON.stringify(r.result.exceptionDetails).slice(0, 400));
    return r.result?.result?.value;
  };

  console.log("=== P10: URL / QR モーダル（headless Chrome）===");
  const TOK = tokenFrom(HOST_URL, "h");
  check("司会画面が描画される", true, await evalJs(`!!document.querySelector(".host-top")`));
  check("ヘッダに URL / QR ボタンがある", true,
    await evalJs(`[...document.querySelectorAll(".host-tools .btn")].some(b => b.textContent.includes("URL / QR"))`));
  check("トークンが DOM に無い（開く前・バンドル also）", false,
    await evalJs(`document.documentElement.outerHTML.includes(${JSON.stringify(TOK)})`));

  // モーダルを開く（クリック = ユーザージェスチャなので clipboard も user activation あり）
  await evalJs(`(() => { ${OPEN_URLS}; })()`);
  await Bun.sleep(900);
  check("dialog が modal として開く", true, await evalJs(`!!document.querySelector("dialog.urls:modal")`));
  check("URL 行が 4 本（参加者 / 上映 / マイク / 司会）", 4, await evalJs(`document.querySelectorAll(".url-row").length`));

  const rows = await evalJs(`[...document.querySelectorAll(".url-row")].map(r => ({
    label: r.querySelector(".url-label").textContent,
    value: r.querySelector(".url-text").value,
  }))`);
  // 司会行は index でなくラベルで特定する。P22 のマイク行追加で 司会 が [2] から [3] へずれ、
  // index 依存が「表示ボタンが見つからない」クラッシュになった（2026-12-22 実測）
  const hostRow = rows.find((r: { label: string }) => r.label.startsWith("司会"));
  check("参加者行は全文（http://.../p/<token>）", true, /^http:\/\/.+\/p\/[A-Za-z0-9_-]{22}$/.test(rows[0].value));
  check("★司会行は既定マスキング（トークンが見えない）", true, /\/h\/・+.{3}$/.test(hostRow.value));
  check("上映行は全文", true, /^http:\/\/.+\/d\/[A-Za-z0-9_-]{22}$/.test(rows[1].value));
  check("マスキングでも DOM の value は全文ではない", false, hostRow.value.includes(rows[0].value.slice(-22)));

  check("★QR がロードされている（naturalWidth > 0）", true, await evalJs(`document.querySelector(".qr-img").naturalWidth > 0`));
  check("QR を拡大すると大きくなる", true, await evalJs(`(() => { const b=[...document.querySelectorAll(".urls-qr-acts .btn")][0]; const w0=document.querySelector(".qr-img").getBoundingClientRect().width; b.click(); return new Promise(r => setTimeout(() => r(document.querySelector(".qr-img").getBoundingClientRect().width > w0), 200)); })()`));

  // --- P18: base ⇄ 127.0.0.1 トグル --------------------------------------
  // 押すと 3 行の textarea が `urls.local` 由来になり、もう一度押すと base へ戻る。
  // 2 回押して戻した状態で終わる（この後のコピー検査は base 版を見る）
  const TOGGLE = `(() => {
    const b = [...document.querySelectorAll(".urls-head .btn")].find((x) => /127\\.0\\.0\\.1|base で表示/.test(x.textContent));
    b.click();
    return new Promise((r) => setTimeout(() => r([...document.querySelectorAll(".url-row .url-text")].map((t) => t.value)), 200));
  })()`;
  const localRows: string[] = await evalJs(TOGGLE);
  check("★トグルで 4 行が 127.0.0.1 になる", 4, localRows.filter((v) => v.startsWith("http://127.0.0.1:")).length);
  const samePath = (a: string | undefined, b: string) => !!a && new URL(a).pathname === new URL(b).pathname;
  check("トグルしてもトークン（パス）は変わらない", true,
    samePath(localRows[0], rows[0].value) && samePath(localRows[1], rows[1].value));
  const backRows: string[] = await evalJs(TOGGLE);
  check("トグルを戻すと base 表示", true,
    backRows.every((v) => new URL(v).host === new URL(rows[0].value).host));

  // コピー（secure context = localhost なので clipboard がある）。
  // **CDP の trusted クリック**で押す。`el.click()`（synthetic）は user activation を作らないため、
  // permissions を grant していても clipboard.writeText が NotAllowedError になる（2026-12-22 実測）
  const btnPos = await evalJs(`(() => {
    const b = document.querySelectorAll(".url-row")[0].querySelectorAll(".btn")[0];
    const r = b.getBoundingClientRect();
    return { x: r.x + r.width / 2, y: r.y + r.height / 2 };
  })()`);
  for (const type of ["mouseMoved", "mousePressed", "mouseReleased"]) {
    await send("Input.dispatchMouseEvent", { type, x: btnPos.x, y: btnPos.y, button: "left", clickCount: type === "mouseMoved" ? 0 : 1 });
  }
  await Bun.sleep(350);
  const copied = await evalJs(`(async () => {
    const btn = document.querySelectorAll(".url-row")[0].querySelectorAll(".btn")[0];
    const label = btn.textContent;
    let clip = "";
    try { clip = await navigator.clipboard.readText(); } catch (e) { clip = "read-blocked"; }
    return { label, clip };
  })()`);
  check("コピーボタンが成功を返す", "コピー ✓", copied.label);
  check("クリップボードに参加者 URL が入った", true, /^http:\/\/.+\/p\/[A-Za-z0-9_-]{22}$/.test(copied.clip));

  // --- ★Esc の衝突（P10 の最大のリスク）---------------------------------
  // 上映を ON にしてからモーダルを開き、**trusted な Esc** を打つ。
  // モーダルだけ閉じて上映が残るのが期待値。
  const H: Record<string, string> = { "content-type": "application/json", "x-rt-token": TOK };
  const topicId: string | null = await fetch(`${BASE}/api/h/topics`, {
    method: "POST",
    headers: H,
    body: JSON.stringify({ title: "Esc 検査の議題", detail: "" }),
  }).then((r) => r.json()).then((t: any) => t.id ?? null);
  await fetch(`${BASE}/api/h/onair`, { method: "POST", headers: H, body: JSON.stringify({ kind: "topic", id: topicId }) });
  await Bun.sleep(400);
  check("前提: 上映中である", "topic", await evalJs(ONAIR_KIND));

  const escTest = await evalJs(`(async () => {
    const before = document.querySelectorAll("dialog").length;
    ${OPEN_URLS};
    await new Promise(r => setTimeout(r, 500));
    const opened = !!document.querySelector("dialog.urls:modal");
    document.querySelector("dialog.urls .url-text").blur(); // focus を dialog 側に置く
    return { before, opened };
  })()`);
  check("Esc の前にモーダルが開いている", true, escTest.opened);

  // trusted key event（keydown → char → keyup）。native dialog はこれでの閉じる
  const key = (type: string) => send("Input.dispatchKeyEvent", {
    type, key: "Escape", code: "Escape", windowsVirtualKeyCode: 27, nativeVirtualKeyCode: 27,
  });
  await key("rawKeyDown");
  await key("keyUp");
  await Bun.sleep(600);

  check("★Esc でモーダルが閉じた", false, await evalJs(`!!document.querySelector("dialog.urls:modal")`));
  check("★Esc でも上映は止まっていない", "topic",
    await evalJs(ONAIR_KIND));

  // 背景クリックで閉じる
  const backdrop = await evalJs(`(async () => {
    ${OPEN_URLS};
    await new Promise(r => setTimeout(r, 400));
    const d = document.querySelector("dialog.urls");
    const r0 = d.getBoundingClientRect();
    d.dispatchEvent(new MouseEvent("click", { bubbles: true, clientX: r0.left - 20, clientY: r0.top - 20 }));
    await new Promise(r => setTimeout(r, 300));
    return !d.open;
  })()`);
  check("背景クリックで閉じる", true, backdrop);
  check("閉じた後も上映は生きている", "topic",
    await evalJs(ONAIR_KIND));

  // 司会 URL を [表示] したら全文が出る
  const reveal = await evalJs(`(async () => {
    ${OPEN_URLS};
    await new Promise(r => setTimeout(r, 400));
    // ラベルで司会行を特定（行順は モーダル実装に依存。index 依存はマイク行追加で崩れた）
    const row = [...document.querySelectorAll(".url-row")].find(r => r.querySelector(".url-label").textContent.startsWith("司会"));
    const masked = row.querySelector(".url-text").value;
    [...row.querySelectorAll(".btn")].find(b => b.textContent === "表示").click();
    await new Promise(r => setTimeout(r, 200));
    return { masked, shown: row.querySelector(".url-text").value };
  })()`);
  check("[表示] で司会 URL が全文になる", true, /^http:\/\/.+\/h\/[A-Za-z0-9_-]{22}$/.test(reveal.shown));
  check("[表示] の前はマスキング", true, reveal.masked !== reveal.shown);

  const fail = summary();
  ws.close();
  process.exit(fail > 0 ? 1 : 0);
}

await main();

export {};
