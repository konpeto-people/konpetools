import { useEffect, useRef, useState } from "react";
import { LIMITS } from "./shared";
import { post, tokenHeaders } from "./api";

/**
 * マイク画面（P22 字幕）。`doc/plan-subtitles.md`。
 *
 * 認識は **Web Speech API**（ブラウザ組み込み）。Chrome 139+ なら `processLocally: true` で
 * on-device 認識を强制できる（音声も文字も端末の外へ出ない）。対応パックが無い・Safari などでは
 * クラウド認識に**明示的に降格**する（「音声はベンダーのサービスへ」を画面に 1 行出す。黙って送らない）。
 * サーバは字幕を保存しない — POST → `relay` → 上映の往復だけで、export にも残らない。
 *
 * 認識は必ず**タップ（ジェスチャ）起点**で始める（iOS 要件であり、Chrome の許可窓もここを通る）。
 */

const SUB_MAX = LIMITS.subtitle;
/** interim（書きかけ）の POST 間隔。これより短い更新は上映が処理しきれない */
const INTERIM_MIN_MS = 250;

/** Web Speech の最小限の型（TS の DOM 型に無いブラウザがあるため自分で持つ。Safari は prefixed のみ） */
type RecLike = {
  lang: string;
  continuous: boolean;
  interimResults: boolean;
  maxAlternatives: number;
  processLocally?: boolean;
  onresult: ((e: { resultIndex: number; results: ArrayLike<{ isFinal: boolean; 0?: { transcript: string } }> }) => void) | null;
  onend: (() => void) | null;
  onerror: ((e: { error?: string }) => void) | null;
  start: () => void;
  stop: () => void;
  abort?: () => void;
};
type SRStatic = new () => RecLike;
type SRConstructor = SRStatic & {
  /** on-device 拡張（Chrome 139+）。Safari には無い */
  available?: (o: { langs: string[]; processLocally: boolean; quality: string }) => Promise<string>;
  install?: (o: { langs: string[]; processLocally: boolean }) => Promise<boolean>;
};

const findSR = (): SRConstructor | null => {
  const w = window as unknown as { SpeechRecognition?: SRConstructor; webkitSpeechRecognition?: SRConstructor };
  return w.SpeechRecognition ?? w.webkitSpeechRecognition ?? null;
};

const clip = (s: string): string => [...s.trim()].slice(0, SUB_MAX).join("");

export function Mic({ token }: { token: string }) {
  const [running, setRunning] = useState(false);
  const [engine, setEngine] = useState<"local" | "cloud" | "none">("none");
  const [status, setStatus] = useState("");
  const [lines, setLines] = useState<string[]>([]);
  const [interim, setInterim] = useState("");

  const recRef = useRef<RecLike | null>(null);
  const stoppedRef = useRef(true); // ユーザーが止めたフラグ（onend の自動再起動を止める唯一の鍵）
  const interimAtRef = useRef(0);
  const restartTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  /** 1 文の確定。上映へ。失敗しても字幕は捨てて進む（速報の再送は次の interim が兼ねる） */
  const sendFinal = (text: string) => {
    const t = clip(text);
    if (!t) return;
    setLines((prev) => [...prev.slice(-29), t]);
    setInterim("");
    void post("/api/m/subtitle", { text: t, final: true }, token);
  };

  const sendInterim = (text: string) => {
    const t = clip(text);
    setInterim(t);
    const now = Date.now();
    if (!t || now - interimAtRef.current < INTERIM_MIN_MS) return;
    interimAtRef.current = now;
    void post("/api/m/subtitle", { text: t, final: false }, token);
  };

  /** 上映の字幕帯を空にする。ページを閉じるときは keepalive（閉じかけの fetch は普通に飛ぶ） */
  const sendClear = (keepalive = false) => {
    if (keepalive) {
      void fetch("/api/m/subtitle", {
        method: "POST",
        headers: { "content-type": "application/json", ...tokenHeaders(token) },
        body: JSON.stringify({ text: "", final: true }),
        keepalive: true,
      }).catch(() => {});
      return;
    }
    void post("/api/m/subtitle", { text: "", final: true }, token);
  };

  function newRec(): RecLike {
    const SR = findSR();
    if (!SR) throw new Error("SpeechRecognition が無いブラウザです");
    const rec = new SR();
    rec.lang = "ja-JP";
    rec.continuous = true; // 無音で切れるのはブラウザ側の仕様。onend で自動再開する
    rec.interimResults = true;
    rec.maxAlternatives = 1;
    rec.onresult = (e) => {
      let open = "";
      for (let i = e.resultIndex; i < e.results.length; i++) {
        const r = e.results[i];
        if (!r) continue;
        const text = r[0]?.transcript ?? "";
        if (r.isFinal) sendFinal(text);
        else open += text;
      }
      if (open) sendInterim(open);
    };
    // Web Speech は「continuous でも無音・約 1 分周期で勝手に終わる」（Chrome/Safari 共通の癖）。
    // ユーザーが止めたときだけ再起動しない。その他の onerror（no-speech 等）も onend 経由で这里に戻る
    rec.onend = () => {
      if (stoppedRef.current) return;
      restartTimer.current = setTimeout(() => {
        if (stoppedRef.current) return;
        try {
          rec.start();
        } catch {
          stop(); // start 連打は InvalidStateError。それでも死んだら潔く止める
        }
      }, 300);
    };
    rec.onerror = (e) => {
      if (e.error === "not-allowed" || e.error === "service-not-allowed") {
        setStatus("マイクが許可されませんでした（ブラウザの設定で許可して再タップ）");
        stop();
      } else if (e.error === "audio-capture") {
        setStatus("マイクが見つかりません");
        stop();
      } else if (e.error === "language-not-supported") {
        // on-device を要求したがパックが無い/降格不可 → クラウドに明示降格して組み直す（1 回だけ）
        if (rec.processLocally) {
          setStatus("on-device 認識が使えないのでクラウド認識に降格します（音声はベンダーのサービスへ送信）");
          recRef.current = null;
          void start("cloud");
        }
        // それ以外（network / aborted など）は何もしない。onend が自動再開する
      }
      // "no-speech" などは一時的。onend 任せ
    };
    return rec;
  }

  async function start(mode: "auto" | "cloud" = "auto") {
    const SR = findSR();
    if (!SR) {
      setEngine("none");
      setStatus("このブラウザには音声認識がありません（Chrome / Safari で開いてください）");
      return;
    }
    stoppedRef.current = false;
    setRunning(true);
    setLines([]);
    setInterim("");

    // on-device 拡張（Chrome 139+）。`available()` → `install()` → `start()` の手順が必須で、
    // パック未導入で processLocally のまま start すると language-not-supported で落ちる（実測報告）
    let local = false;
    if (mode === "auto" && SR.available && SR.install) {
      try {
        setStatus("認識モデルを確認しています…");
        const opts = { langs: ["ja-JP"], processLocally: true };
        const avail = await SR.available({ ...opts, quality: "dictation" });
        if (avail === "downloadable" || avail === "downloading") {
          setStatus("日本語の認識モデルをダウンロードしています（初回のみ・数分かかることがあります）…");
          await SR.install(opts);
        }
        local = (await SR.available({ ...opts, quality: "dictation" })) === "available";
      } catch {
        local = false; // 拡張の探測に失敗しても認識自体は諦めない（クラウドへ）
      }
    }

    const rec = newRec();
    if (local) rec.processLocally = true;
    recRef.current = rec;
    setEngine(local ? "local" : "cloud");
    setStatus(local ? "オンデバイス認識（音声はこの端末の外へ出ません）" : "クラウド認識（音声はベンダーのサービスで認識されます）");
    try {
      rec.start();
    } catch {
      // 二重 start は InvalidStateError。直前に組んだばかりなので再試行はしない
      setStatus("認識を始められませんでした。もう一度タップしてください");
      stop();
    }
  }

  function stop() {
    stoppedRef.current = true;
    if (restartTimer.current) clearTimeout(restartTimer.current);
    const rec = recRef.current;
    recRef.current = null;
    try {
      rec?.stop();
    } catch {
      // 既に終わっている rec の stop は throw する。無視して状態だけ直す
    }
    setRunning(false);
    setInterim("");
    sendClear();
  }

  // ページを閉じる・裏へやると認識は黙って死ぬ。映っている字幕だけは消してから去る
  useEffect(() => {
    const onHide = () => sendClear(true);
    window.addEventListener("pagehide", onHide);
    return () => {
      window.removeEventListener("pagehide", onHide);
      stoppedRef.current = true;
      if (restartTimer.current) clearTimeout(restartTimer.current);
      recRef.current?.abort?.();
    };
  }, [token]);

  return (
    <div className="mic-page">
      <h1>字幕マイク</h1>
      <p className="mic-note">
        押すと音声認識が始まり、上映画面の下に字幕が出ます。音声の行き先は下の表示どおり。
        画面オン・このタブ最前面のまま置いてください（閉じると止まります）
      </p>

      <button
        className={`mic-toggle ${running ? "on" : ""}`}
        onClick={() => (running ? stop() : void start())}
      >
        {running ? "■ 字幕をとめる" : "▶ 字幕をはじめる"}
      </button>

      {engine === "local" && <p className="mic-engine local">🔒 オンデバイス認識（音声はこの端末の外へ出ません）</p>}
      {engine === "cloud" && running && (
        <p className="mic-engine cloud">☁ クラウド認識（音声はベンダーのサービスで認識されます）</p>
      )}
      {status ? <p className="mic-status">{status}</p> : null}

      <div className="mic-preview" aria-live="polite">
        {interim ? <p className="mic-interim">{interim}</p> : null}
        {lines
          .slice()
          .reverse()
          .map((l, i) => (
            <p key={lines.length - i} className={i === 0 ? "mic-latest" : "mic-old"}>
              {l}
            </p>
          ))}
        {!interim && lines.length === 0 && !running ? <p className="mic-old">まだ何も認識していません</p> : null}
      </div>
    </div>
  );
}
