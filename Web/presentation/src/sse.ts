import { EVT } from "./shared";
import { safeJson } from "./api";

export type SseHandlers = {
  onEvent: (name: string, data: unknown) => void;
  onStatus?: (up: boolean) => void;
};

/**
 * 購読するイベント名。**`EVT` から自動で並べる**（手書きホワイトリストにすると、
 * サーバが新しく出したイベントが**黙って捨てられる**。画面共有が両画面で効かなかった原因）
 */
const NAMES: string[] = Object.values(EVT);

/**
 * EventSource は「切れてもエラーを吐かない」ことがある（動くが更新されない画面）。
 * heartbeat を 45 秒受け取れなければ閉じて開き直す。ここは削らない（doc/kb-tailscale-funnel.md）。
 * 開き直すときだけ `since` を付けて、見落としたコメントを ring buffer から取り戻す。
 */
export function subscribe(
  path: string,
  handlers: SseHandlers,
  params?: Record<string, string>,
): () => void {
  let es: EventSource | null = null;
  let lastBeat = Date.now();
  let since: number | null = null;
  let closed = false;

  function open(replay: boolean) {
    if (closed) return;
    const url = new URL(path, location.origin);
    for (const [key, value] of Object.entries(params ?? {})) url.searchParams.set(key, value);
    if (replay && since !== null) url.searchParams.set("since", String(since));

    es = new EventSource(`${url.pathname}${url.search}`);
    es.onopen = () => {
      lastBeat = Date.now();
      handlers.onStatus?.(true);
    };
    // 自動再接続に任せる。「死んでいる」の判定は heartbeat の受信だけで行う
    es.onerror = () => handlers.onStatus?.(false);

    for (const name of NAMES) {
      es.addEventListener(name, (event) => {
        lastBeat = Date.now();
        if (name === EVT.heartbeat) return;
        const message = event as MessageEvent<string>;
        // 中継フレーム（共有 signal）は `id:` を送らない。lastEventId は前のはずに更新されるので、
        // 空文字を `Number("") = 0` で拾うと**再接続で ring 全件を再生**して弾幕嵐になる
        const id = Number(message.lastEventId);
        if (message.lastEventId && Number.isFinite(id)) since = id;
        handlers.onEvent(name, safeJson(message.data));
      });
    }
  }

  open(false);
  const timer = setInterval(() => {
    if (Date.now() - lastBeat > 45_000) {
      es?.close();
      handlers.onStatus?.(false);
      open(true);
    }
  }, 5000);

  return () => {
    closed = true;
    clearInterval(timer);
    es?.close();
  };
}
