/** 開発用（vite 経由で Cookie を通せないとき）のトークン受け渡し。本番は Cookie に昇格して消える */
export const TOKEN_HEADER = "x-rt-token";

export type ApiResult<T> =
  | { ok: true; status: number; data: T }
  | { ok: false; status: number; error: string };

export async function api<T>(
  path: string,
  token: string | undefined,
  init?: RequestInit,
): Promise<ApiResult<T>> {
  const headers = new Headers(init?.headers);
  if (token) headers.set(TOKEN_HEADER, token);
  if (init?.body !== undefined) headers.set("content-type", "application/json");

  let res: Response;
  try {
    res = await fetch(path, { ...init, headers });
  } catch {
    return { ok: false, status: 0, error: "ネットワークが届かない" }; // 機内モード・会場 WiFi 詰まり
  }
  const text = await res.text();
  const parsed: unknown = text ? safeJson(text) : null;
  const error =
    typeof (parsed as { error?: unknown } | null)?.error === "string"
      ? (parsed as { error: string }).error
      : res.status === 404
        ? "このページはありません"
        : "送れなかった";

  return res.ok
    ? { ok: true, status: res.status, data: (parsed ?? null) as T }
    : { ok: false, status: res.status, error };
}

export const post = <T,>(path: string, body: unknown, token?: string) =>
  api<T>(path, token, { method: "POST", body: JSON.stringify(body) });

/** EventSource はヘッダを付けられないのでクエリで渡す（サーバは配信エンドポイントだけ認める） */
export function sseUrl(path: string, token?: string): string {
  return token ? `${path}?t=${encodeURIComponent(token)}` : path;
}

/**
 * `api()` を通れない素の fetch 用のヘッダ。**export（blob を取りたい）と pagehide（keepalive を
 * 付けたい）の 2 箇所**がこれで、ここを消すと `TOKEN_HEADER` をそれぞれ手で書くことになる
 */
export const tokenHeaders = (token?: string): Record<string, string> =>
  token ? { [TOKEN_HEADER]: token } : {};

/**
 * 閉じ際送信（pagehide / blur 用）。`api()` は keepalive を付けられないので素の fetch になる
 * （`tokenHeaders` を書く 2 箇所「export と pagehide」のうち、こちら側を 1 本に寄せる）。
 * **失敗しても黙る** — 最後の保険はサーバ側 lease / watchdog なので、閉じる画面を汚さない
 */
export function postKeepalive(path: string, body: unknown, token?: string): void {
  void fetch(path, {
    method: "POST",
    headers: { "content-type": "application/json", ...tokenHeaders(token) },
    body: JSON.stringify(body),
    keepalive: true,
  }).catch(() => {});
}

export function safeJson(text: string): unknown {
  try {
    return JSON.parse(text) as unknown;
  } catch {
    return null;
  }
}
