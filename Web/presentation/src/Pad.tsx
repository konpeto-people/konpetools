import { useEffect, useRef, useState } from "react";
import { LIMITS, ONAIR_LABEL, charLen, type OnairView } from "./shared";
import { api } from "./api";

/**
 * 参加者画面。読み込んで 1 秒で打てることを最優先にする。
 * 閲覧機能は持たせない（上映を後ろから見ている）。
 * 上部のカードはやめて、onair の情報はフッター 1 行に落とした（`doc/PROGRESS.md` の逸脱）。
 */
export function Pad({ token }: { token: string }) {
  const [text, setText] = useState("");
  const [isQuestion, setIsQuestion] = useState(false);
  const [nickname, setNickname] = useState(() => localStorage.getItem("rt.nickname") ?? "");
  const [pending, setPending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [sent, setSent] = useState(0);
  const [stale, setStale] = useState(false); // このページはもう使えない
  const [onair, setOnair] = useState<OnairView | null>(null);
  const input = useRef<HTMLTextAreaElement>(null);

  const max = isQuestion ? LIMITS.question : LIMITS.comment;
  const used = charLen(text);

  /**
   * 「今なにについて書くか」は**フッターに一行だけ**。上部にでかく出すと、
   * 議題名（例: 「こんにちは」）が画面からの挨拶に読める（ユーザー指摘 2026-11-05）。
   * 参加者は上映を後ろから見られるので、これはあっても無くても進行する情報。
   */
  const onairNote =
    onair === null
      ? "つながっています…"
      : onair.kind === null
        ? "いま議題は出ていません。自由に書いてください"
        : `上映中: ${onair.title ?? ONAIR_LABEL[onair.kind]}`; // 目次にはタイトルがない（badge の語を見せる）

  // 参加者は常時接続しない。2 秒の polling で「今なにについて書くか」だけ追う
  useEffect(() => {
    let alive = true;
    const poll = async () => {
      const res = await api<{ onair: OnairView }>(`/api/p/${token}/onair`, undefined);
      if (!alive) return;
      if (res.ok) setOnair(res.data.onair);
      else if (res.status === 404) setStale(true);
    };
    void poll();
    const timer = setInterval(poll, 2000);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, [token]);

  async function send() {
    if (pending) return;
    const draft = text;
    if (charLen(draft.trim()) === 0) return;

    setPending(true);
    setError(null);
    setText(""); // 楽観送信。失敗したら戻す
    localStorage.setItem("rt.nickname", nickname);

    const res = await api(
      `/api/p/${token}/${isQuestion ? "questions" : "comments"}`,
      undefined,
      { method: "POST", body: JSON.stringify({ text: draft, nickname }) },
    );
    setPending(false);

    if (res.ok) {
      setSent((n) => n + 1);
      input.current?.focus();
      return;
    }
    setText(draft);
    if (res.status === 404) setStale(true);
    else if (res.status === 429) setError("少し置いてから、もう一度");
    else setError(res.error);
  }

  if (stale) {
    return (
      <main className="pad">
        <p className="stale">
          この URL はもう使えません。
          <br />
          スクリーンに出ている QR を読み直してください。
        </p>
      </main>
    );
  }

  return (
    <main className="pad">
      <form
        className="pad-form"
        onSubmit={(e) => {
          e.preventDefault();
          void send();
        }}
      >
        <label className="sr-only" htmlFor="text">
          {isQuestion ? "質問" : "コメント"}
        </label>
        <textarea
          id="text"
          ref={input}
          className="pad-input"
          value={text}
          rows={2}
          maxLength={max}
          autoComplete="off"
          autoCorrect="off"
          autoCapitalize="off"
          enterKeyHint="send"
          placeholder={isQuestion ? "司会者に読んでほしい質問" : "ひと言、自由に"}
          onChange={(e) => setText(e.target.value)}
        />

        <div className="pad-row">
          <span className={`count ${used >= max ? "full" : ""}`}>
            {used}/{max}
          </span>
          <div className="mode" role="group" aria-label="投稿の種類">
            <button
              type="button"
              className={!isQuestion ? "on" : ""}
              aria-pressed={!isQuestion}
              onClick={() => setIsQuestion(false)}
            >
              コメント
            </button>
            <button
              type="button"
              className={isQuestion ? "on" : ""}
              aria-pressed={isQuestion}
              onClick={() => setIsQuestion(true)}
            >
              質問
            </button>
          </div>
        </div>

        <div className="pad-row">
          <label className="nick-label" htmlFor="nick">
            おなまえ（任意）
          </label>
          <input
            id="nick"
            className="pad-nick"
            value={nickname}
            maxLength={LIMITS.nickname}
            autoComplete="off"
            enterKeyHint="done"
            onChange={(e) => setNickname(e.target.value)}
          />
        </div>

        <button className="pad-send" type="submit" disabled={pending || used === 0}>
          {pending ? "送信中…" : isQuestion ? "質問を送る" : "送る"}
        </button>

        <p className="pad-foot" role="status" aria-live="polite">
          {error ? <span className="error">{error}</span> : <span className="pad-onair">{onairNote}</span>}
          {!error && sent > 0 ? <span className="pad-sent">送信済み {sent} 件</span> : null}
        </p>
      </form>
    </main>
  );
}
