/**
 * 検査スクリプト共通の部品（`check-start.ts` / `check-browser.ts` / `load.ts` が使う）。
 * `check-api.sh`（bash）は macOS bash 3.2 が `$( )` 内の引用符で JSON を壊すため**意図的に共有して
 * いない**（`doc/kb-dev-loop.md`）。新しい検査は Bun + TS で書く
 */

let pass = 0;
let fail = 0;
let skipped = 0;

/** 1 項目。`String()` で比べるので配列もそのまま渡せる（`readLines` の結果など） */
export const check = (name: string, want: unknown, got: unknown): void => {
  if (String(want) === String(got)) {
    pass++;
    console.log(`  ok    ${name}`);
  } else {
    fail++;
    console.log(`  FAIL  ${name}\n        期待=${want} 実測=${got}`);
  }
};

/** 環境が揃わない項目は「通っていない」と書く（落ちた検査より正直な skip が運用が回る） */
export const skip = (name: string, reason: string): void => {
  skipped++;
  console.log(`  skip  ${name}（${reason}）`);
};

/** 締めの 1 行。fail 数を返すので exit は呼び出し側（`check:browser` は ws を閉じてから出たい） */
export const summary = (): number => {
  console.log(`\npass=${pass} skip=${skipped} fail=${fail}`);
  return fail;
};

/** 起動ログ（司会 URL でも可）からトークンを抜く。手でコピペすると再起動のたびに古くなり「権限が無い」誤検査を踏む */
export const tokenFrom = (text: string, role: string): string =>
  new RegExp(`/${role}/([A-Za-z0-9_-]{22})`).exec(text)?.[1] ?? "";

/**
 * ファイルを行配列に（空行は落とす、存在しなければ `absent` を 1 行として返す）。
 * **`absent` は省略できない** — 既定を `""` にすると「叩かなかった」判定が常に通る
 * （check-start.ts の `叩いた` 検査が黙って緑になる）
 */
export const readLines = async (path: string, absent: string): Promise<string[]> =>
  (await Bun.file(path).text().catch(() => absent)).trim().split("\n").filter(Boolean);

/** healthz が生きているか（サーバが立った／落ちたの判定） */
export const alive = (base: string) =>
  fetch(`${base}/healthz`).then((r) => r.ok).catch(() => false);
