import type { Theme } from "./shared";

/**
 * 背景の適用。**配色そのものは `styles.css` の `html.light` 1 枚だけ**なので、
 * `html` の class を付け外しするのはここだけ。
 *
 * 真実は画面ごとに 1 本ずつある（`doc/plan-theme.md`）:
 *  - **司会と上映** = サーバの `state.theme`。司会画面の `☀ 白背景にする` が
 *    `POST /api/h/theme` を打ち、SSE で 2 画面が同じフレームで従う
 *  - **参加者** = その端末の `prefers-color-scheme`。客席のスマホをステージの背景に縛らない
 *
 * 以前のような `?light` / localStorage / `L` キーは無い。画面ごとに別の背景を持てたのが
 * 「司会が白に変えたのに上映が暗い」の原因だったので、**フロント側に記憶も打鍵も作らない**
 */
export function paintTheme(theme: Theme): void {
  document.documentElement.classList.toggle("light", theme === "light");
}

/**
 * 参加者画面だけが呼ぶ。この端末のライト／ダークに追随し、会場途中で OS を切り替えても追う。
 * 手動トグルを置かないのは、客席は「読んで 1 秒で打つ」画面なので設定を持ちたくないから
 * （司会・上映の背景とは意図的に別系統。`doc/plan-theme.md` §2）
 */
export function watchSystemTheme(): void {
  const query = matchMedia("(prefers-color-scheme: light)");
  const paint = (): void => paintTheme(query.matches ? "light" : "dark");
  paint();
  query.addEventListener("change", paint);
}

/**
 * 入力中最かどうか。**グローバルに聴いているキー操作（Esc）を、入力欄の打鍵と
 * 混同しないための 1 判定**。`isContentEditable` を忘れると「入力中に Esc → 上映が止まる」
 * が黙って起きる（Host の Esc ガードで実際に漏れていた。doc/kb-host-screen.md §10 ④）
 */
export const isTyping = (target: EventTarget | null): boolean => {
  const el = target as HTMLElement | null;
  return el?.tagName === "INPUT" || el?.tagName === "TEXTAREA" || !!el?.isContentEditable;
};
