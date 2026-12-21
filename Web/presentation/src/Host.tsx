import { useEffect, useRef, useState, type KeyboardEvent, type MouseEvent } from "react";
import {
  DEFAULT_THEME,
  DEFAULT_IDLE_NOTE,
  EVT,
  LIMITS,
  ONAIR_LABEL,
  applySharedFrame,
  offShare,
  type HostState,
  type Item,
  type OnairView,
  type Share,
  type ShareKind,
  type Topic,
} from "./shared";
import { api, post, tokenHeaders } from "./api";
import { subscribe } from "./sse";
import { openShare, sendSignal, type ShareSession, type Signal } from "./share";
import { isTyping, paintTheme } from "./theme";
import { UrlsModal } from "./UrlsModal";

/**
 * 司会画面。**操作速度が座談会の進行速度**なので、クリック数と打鍵数を最優先で減らす。
 *  - 3 ペイン（議題 / 質問 / コメント全件）。司会が探せないから質問とコメントは混ぜない
 *  - 一覧は `↑↓` + `Enter` で上映。`Esc` で待機（= 上映は QR 全画面）
 *  - 状態は SSE の snapshot / 差分が真実。楽観更新しない（1 プロセスなので往復 1ms）
 *  - **狭い窓（スマホ）では 3 ペインをタブ 1 枚に、ヘッダのボタン一覧を ☰ に畳む**。
 *    効いているのは `styles.css` の `@media` 1 枚だけで、広い窓のレイアウトは不変（`doc/plan-host-responsive.md`）
 */

const EMPTY: HostState = {
  seq: 0,
  onair: { kind: null, id: null, title: null, detail: null },
  control: { paused: false, clap: false, subtitles: true },
  share: offShare(),
  theme: DEFAULT_THEME,
  idleNote: DEFAULT_IDLE_NOTE,
  topics: [],
  items: [],
};
const LIST_MAX = 500; // 1 時間分流しても一覧の DOM がこれを超えない（全件は export にある）
const FRESH_MS = 2500; // 新着行が短く光る。CSS animation なのでタイマーは不要

/** 狭い窓（スマホ）で 1 枚だけ見せるペイン。広い窓では CSS が 3 枚とも出す（`styles.css` の @media） */
type Tab = "topics" | "questions" | "comments";

const clock = (ms: number): string =>
  new Date(ms).toLocaleTimeString("ja-JP", { hour: "2-digit", minute: "2-digit" });

/**
 * http で開いていると API 自体が生えない（ブラウザの secure context）。
 * 押させて失敗させるより先に言う。**共有は同じ Mac の localhost ⇄ localhost で動く**（plan §1）
 */
const CAN_SHARE = !!navigator.mediaDevices?.getDisplayMedia;

const LOCAL_ONLY =
  "このページは localhost で開いていないので共有できません（ブラウザの secure context）。" +
  "この Mac で http://localhost:<ポート>/h/<トークン> を開き直してください（ポートは今の URL と同じ）";

/**
 * 共有状態 → 画面に出す文言。**ヘッダの短い標識（tag）と下段の説明（note）は同じ 4 分岐を
 * 読んでいる**ので 1 本に寄せる。分岐を増やすとき tag だけ直して note が古い、という事故を
 * 防ぐのが目的で、**8 通りの文言は一字一句そのまま**（挙動不変）。
 * 主語は「このタブが送っているか」（`sending`）。サーバの `state` だけ見るとリロード後に嘘を書く
 */
const shareCopy = (s: Share, sending: boolean): { tag: string; note: string } =>
  s.state !== "off" && !sending
    ? {
        tag: "共有 未接続（このタブは落とした）",
        note: "サーバは共有中と言っていますが、このタブは送っていません（リロードされたのだと思います）。上の「↻ 共有を続ける」を押してください",
      }
    : s.state === "connecting"
      ? { tag: "共有 接続中", note: "上映と接続中…（許可窓を閉じたあと 1〜2 秒待ちます）" }
      : s.state === "error"
        ? { tag: "共有 切れた", note: "共有が切れました。「画面を共有」をもう一度押すと戻ります" }
        : {
            tag: "共有 上映中",
            note: `共有中: ${s.label || "画面"}。自分のタブを映すとこの画面（URL・QR）がそのまま上映に出ます`,
          };

export function Host({ token }: { token?: string }) {
  const [state, setState] = useState<HostState>(EMPTY);
  const [up, setUp] = useState(false);
  const [error, setError] = useState("");
  const [stale, setStale] = useState(false);
  const [title, setTitle] = useState("");
  const [detail, setDetail] = useState("");
  const [editing, setEditing] = useState<string | null>(null); // 編集中の議題 id（null = 新規追加）
  const [urlsOpen, setUrlsOpen] = useState(false); // URL / QR モーダル（開いている間 Esc はそちらが取る）
  /** 狭い窓（スマホ）専用。広い窓では ☰ もタブバーも `display: none` なので、これが何を持っていても何も変わらない
   *  ponytail: パネルの項目を押してもパネルは閉じない（閉じるのは ☰ の再押下 / Esc / 余白 `.host-scrim`）。
   *  項目で閉じるのは「間違えて押して閉じられる」方が痛いのでやっていない */
  const [tab, setTab] = useState<Tab>("topics");
  const [menu, setMenu] = useState(false);
  const titleInput = useRef<HTMLInputElement>(null);
  /** 待機中文面の入力（P21）。見出しの「目次を上映」の右。Enter か blur で確定し、サーバの文面は SSE で戻ってきて再シードする（`saveNote`） */
  const [note, setNote] = useState("");

  // 画面共有（P11）。`sender` は**このタブが送っているとき**だけ入る（サーバの share.state とは別）
  const sender = useRef<ShareSession | null>(null);
  const capture = useRef<MediaStream | null>(null);
  /** リロードで自分側の接続が落ちた合図。次に start するとき resume として伝える（plan §7） */
  const reattach = useRef(false);
  const [starting, setStarting] = useState(false);
  /** **このタブが送信中か**。サーバの share.state だけを見ると、リロード後にボタンが嘘を書く */
  const [sending, setSending] = useState(false);

  useEffect(() => {
    void loadState(); // 404 なら「URL を開き直して」。Cookie 昇格が切れたとき
    return subscribe(
      "/api/h/events",
      {
        onStatus: setUp,
        onEvent: (name, data) => {
          if (name === EVT.snapshot) {
            const snap = data as HostState;
            setState({ ...EMPTY, ...snap });
            // 自分には接続が無いのに共有中 = このタブはリロードされた。押されたら繋ぎ直す
            if (snap.share.state === "live" || snap.share.state === "connecting") reattach.current = true;
          } else if (
            name === EVT.share ||
            name === EVT.control ||
            name === EVT.onair ||
            name === EVT.theme ||
            name === EVT.idleNote
          ) {
            setState((prev) => applySharedFrame(prev, name, data));
            if (name === EVT.share && (data as Share).state === "off") releaseShare(); // 止まったなら許可を返す（カメラの灯りも）
          } else if (name === EVT.signal) {
            const msg = data as Signal & { from?: string };
            if (msg.from === "display") void sender.current?.handle(msg);
          } else if (name === EVT.item)
            setState((p) => ({ ...p, items: [...p.items, data as Item] }));
          else if (name === EVT.topics) setState((p) => ({ ...p, topics: data as Topic[] }));
          else if (name === EVT.hide) {
            const id = (data as { id: string }).id;
            setState((p) => ({
              ...p,
              items: p.items.map((i) => (i.id === id ? { ...i, hidden: true } : i)),
            }));
          }
        },
      },
      token ? { t: token } : undefined,
    );
  }, [token]);

  /** 状態をサーバから取り直す。初回と、**操作が失敗したとき**（409 など）にボタンを正直にする */
  async function loadState(): Promise<void> {
    const res = await api<HostState>("/api/h/state", token);
    if (res.status === 404) return void setStale(true); // Cookie 昇格が切れた
    if (res.ok) setState({ ...EMPTY, ...res.data });
  }

  // 背景（P20）。**サーバの state が真実**なので楽観更新しない（拍手と同じ規則）。押してから
  // 切り替わるまで 1 往復 = 同じ Mac なら 1ms。ここが `html.light` を塗る司会画面側の唯一の場所
  useEffect(() => {
    paintTheme(state.theme);
  }, [state.theme]);

  // 待機中文面の入力の初期値と再シード（P21）。サーバの文面が真実なので、SSE / snapshot で
  // `idleNote` が変わるたびに（＝自分が確定したときも）入力へ反映する。楽観更新しない
  useEffect(() => setNote(state.idleNote), [state.idleNote]);

  // --- 操作 ---------------------------------------------------------------
  const run = async (path: string, body: unknown, method?: string): Promise<boolean> => {
    const res = await api(path, token, method ? { method } : { method: "POST", body: JSON.stringify(body) });
    if (!res.ok)
      setError(res.status === 404 ? "このページはありません。URL を開き直してください" : res.error);
    return res.ok;
  };

  const onair = (kind: "topic" | "question", id: string) => void run("/api/h/onair", { kind, id });
  const showToc = () => void run("/api/h/onair", { kind: "toc" });
  const stop = () => void run("/api/h/onair", { kind: null });
  const toTopic = (id: string) => void run(`/api/h/questions/${id}/to-topic`, {});
  const drop = (id: string) => void run(`/api/h/topics/${id}`, null, "DELETE");
  const hide = (id: string) => void run("/api/h/control", { hide: id });
  const togglePause = () => void run("/api/h/control", { paused: !state.control.paused });
  /**
   * 字幕の ON/OFF（P22）。**サーバに書くだけ**で上映から帯が消え、OFF のあいだマイクの POST は
   * 中継されない（マイク画面の認識は走り続けるが上映に届かないだけ。マイク画面には知らない）。
   * 楽観更新しない — ボタンの真実は `state.control.subtitles`（背景・拍手と同じ作法）
   */
  const toggleSubtitles = () => void run("/api/h/control", { subtitles: !state.control.subtitles });
  /**
   * 背景をトグル（P20）。**サーバに書くだけ** — 自分の画面も上映と同じ SSE で従うので、
   * 1 回の操作で司会と上映が揃う（ここで楽観更新すると、失敗したときボタンだけが嘘を書く）
   */
  const toggleTheme = () =>
    void run("/api/h/theme", { theme: state.theme === "light" ? "dark" : "light" });
  /**
   * 待機中文面を確定（P21）。**Enter か blur** で呼ぶ。空か変化なしはサーバに送らず、入力を
   * 現在のサーバ文面へ戻す（空で 422 を出さない）。楽観更新しない — 反映は SSE の `idleNote`
   * （上の effect が再シード）。司会と上映が同じ 1 個に従うのは背景（P20）と同じ
   */
  function saveNote(): void {
    const v = note.trim();
    if (v === "" || v === state.idleNote) {
      setNote(state.idleNote); // 空・変化なしは送らない（確定後に入力をサーバ文面へ戻す）
      return;
    }
    void run("/api/h/idle-note", { note: v });
  }
  const wipe = () => {
    // 記録は消えないことを確認に出す（plan-host のリスク欄）
    if (!confirm("上映中の弾幕を全部消します。記録（export）は残ります。")) return;
    void run("/api/h/control", { clear: true });
  };

  // --- 拍手（P12）--------------------------------------------------------
  // **押している間だけ**流す。離す・タブを閉じる で stop、タブがクラッシュしてもサーバの
  // lease（4 秒）が落とす。**表示**の真実はサーバ（`state.control.clap`）に置く — 楽観更新すると
  // 失敗時にボタンが嘘を書く（P11-9 の教訓）
  //
  // ただし**送る側の真実は指（`holding`）**に置く。サーバの echo を送る側の条件にすると
  // 「離す → 1 秒 ping が後着して `clap:true` → echo で state が true → ping が再生動 →
  // lease が延び続ける」が自己閉環して、**誰も押していないのに上映が一生「8」で埋まる**（P12-12）
  const holding = useRef(false);

  /**
   * 離す。`holding` を倒した瞬間に更新 ping が死ぬ = **指が離れたら `clap:true` を 1 度も送らない**。
   * 離す POST を 1 回で諦めないのも同じ理由: 先に発射した ping が後着すると `clap` が生き返る。
   * lease（4 秒）が最後の保険だが、大型スクリーンに 4 秒も「8」を出さないために押し返す
   */
  function stopClap(): void {
    if (!holding.current) return; // 2 本目の指を離した／もともと押していない
    holding.current = false;
    void run("/api/h/control", { clap: false });
    // 700ms は ping 1 本分行き渡る間隔。**押している間に打ち返さない**ので再押下が消えない
    setTimeout(() => {
      if (!holding.current) void run("/api/h/control", { clap: false });
    }, 700);
  }

  // --- 画面共有 -----------------------------------------------------------

  /** 送っていたものを手放す。サーバには何も言わない（相手が既に止めた / 自分が落ちた） */
  function releaseShare(): void {
    sender.current?.close();
    sender.current = null;
    capture.current?.getTracks().forEach((t) => t.stop()); // 録画の灯りも消す
    capture.current = null;
    setSending(false);
  }

  /**
   * 共有を始める。**必ずクリック（ジェスチャ）から呼ぶ** — Chrome はジェスチャ無しの
   * getDisplayMedia を断るので、「司会リロード後に自動で繋ぎ直す」が技術的にできない（plan §7）
   */
  async function startShare(kind: ShareKind, resume = false): Promise<void> {
    if (sender.current) return; // 二重開始しない（ボタンはもう「やめる」に変わっている）
    setStarting(true);
    setError("");
    let stream: MediaStream;
    try {
      stream =
        kind === "camera"
          ? await navigator.mediaDevices.getUserMedia({
              video: { width: { ideal: 1280 }, height: { ideal: 720 } },
              audio: false,
            })
          : await navigator.mediaDevices.getDisplayMedia({
              video: { width: { ideal: 1280 }, height: { ideal: 720 }, frameRate: { ideal: 30 } },
              audio: false, // 音を取ると上映の音響とハウリングする（plan §2.2）
              // 自分のタブも選べるように（隠すと「選べない」で迷うし、映り込みを自分で確認できる）。
              // Chrome 94 の option で TS の lib.dom にまだ無いのでアサートする
              selfBrowserSurface: "include",
            } as DisplayMediaStreamOptions);
    } catch (e) {
      setStarting(false);
      // NotAllowedError などの中身を出す（「効かない」を推測させない）
      const why = e instanceof Error ? `${e.name} ${e.message}` : "不明なエラー";
      return void setError(`共有を始められませんでした（${why}）`);
    }

    const track = stream.getVideoTracks()[0];
    const res = await post<{ share: Share }>(
      "/api/h/share/start",
      { kind, label: track?.label ?? "", resume: resume || reattach.current },
      token,
    );
    reattach.current = false;
    if (!res.ok) {
      stream.getTracks().forEach((t) => t.stop()); // 許可だけ残さない（録画の灯りが付き続ける）
      setStarting(false);
      // 409（= すでに共有中）で袋に詰まらない。サーバの状態を取りに行って
      // 「■ 共有をやめる / ↻ 共有を続ける」のどちらかを出せるようにする
      void loadState();
      return void setError(res.error);
    }

    capture.current = stream;
    if (track) track.onended = () => void stopShare(); // ブラウザの「共有を停止」ボタン（plan §7）
    sender.current = openShare({
      local: stream,
      onSignal: (msg) => sendSignal("/api/h/share/signal", token, "display", msg),
      // 切れたら offer を投げ直す（自癒）。相手が本当に死んでいれば上映の見張りが error にする
      onIce: (ice) => {
        if (ice === "failed") sender.current?.renegotiate();
      },
    });
    setSending(true); // ★このタブが送り主。ここを忘れると「やめる」ボタンが出ない
    setStarting(false);
  }

  /** やめる。stop はサーバ側で冪等なので、何回押しても状態は off に収束する */
  async function stopShare(): Promise<void> {
    releaseShare();
    const res = await post("/api/h/share/stop", {}, token);
    if (!res.ok) setError(`共有を止め切れませんでした（${res.error}）`);
  }

  async function addTopic(e: React.FormEvent): Promise<void> {
    e.preventDefault();
    if (editing !== null) return void saveEdit();
    if (!title.trim()) return;
    const res = await post<Topic>("/api/h/topics", { title: title.trim(), detail: detail.trim() }, token);
    if (!res.ok) return void setError(res.error);
    resetForm();
  }

  /** 追加フォームをそのまま編集に使う（フォームを 2 本作ると司会がどちらにいるか迷う） */
  function startEdit(t: Topic): void {
    setEditing(t.id);
    setTitle(t.title);
    setDetail(t.detail);
    titleInput.current?.focus();
  }

  async function saveEdit(): Promise<void> {
    const res = await api(`/api/h/topics/${editing}`, token, {
      method: "PATCH",
      body: JSON.stringify({ title: title.trim(), detail: detail.trim() }),
    });
    if (!res.ok) return void setError(res.error);
    resetForm();
  }

  function resetForm(): void {
    setEditing(null);
    setTitle("");
    setDetail("");
  }

  /** export はサーバ本体を落とす。URL にトークンを載せないので画面共有に写らない */
  async function download(): Promise<void> {
    const res = await fetch("/api/h/export", { headers: tokenHeaders(token) }).catch(() => null);
    if (!res?.ok) return void setError("export を取得できませんでした");
    const name =
      /filename="?([^";]+)"?/.exec(res.headers.get("content-disposition") ?? "")?.[1] ??
      "lt-system.json";
    const url = URL.createObjectURL(await res.blob());
    const a = Object.assign(document.createElement("a"), { href: url, download: name });
    a.click();
    URL.revokeObjectURL(url);
  }

  // --- 拍手の生命線: 押しっぱなしの証明と、タブを閉じるときの停止 ------------
  // 1 秒ごとに**同じ値**を送る。サーバは `touchClap()` するだけ（配信しない）ので ring 300 が
  // ping で埋まらない。SSE が死んでいる間は届かないが、復帰すれば snapshot の clap が真実
  //
  // **ping を出す条件は `holding`（指）で、`state.control.clap`（サーバの echo）ではない**（P12-12）。
  // echo を条件にすると、後着 ping で echo が true に戻った瞬間に ping が再生動して lease が
  // 永久に延びる。指が離れていれば ping は飛ばないので、後は lease（4 秒）が確実に落とす
  // ponytail: 押していないときも 1 秒に 1 回 `holding` を読むだけ（fetch はしない）。
  // ping を止める条件をネットワークの応答に置けないので、この形のままが最も安い
  useEffect(() => {
    const timer = setInterval(() => {
      if (holding.current) void run("/api/h/control", { clap: true });
    }, 1_000);
    return () => clearInterval(timer);
  }, []);

  // タブを普通に閉じた／リロードした場合は lease（4 秒）を待たずに止める。`keepalive` なので
  // unload 後も飛ぶ。**失敗しても黙る**（最後の保険はサーバの lease なので、閉じる画面を汚さない）
  // **blur も同じ所**に出す: 長押し中に他アプリが前へ来ると `pointerup` が飛ばない（長押し限定の
  // 取りこぼし）。`holding` を見ていますべてガードするので、押していないときの blur は何も送らない
  useEffect(() => {
    const off = () => {
      if (!holding.current) return;
      stopClap(); // 指はもう離れている。ping を殺して `clap:false` を押し返す
      void fetch("/api/h/control", {
        method: "POST",
        headers: { "content-type": "application/json", ...tokenHeaders(token) },
        body: JSON.stringify({ clap: false }),
        keepalive: true,
      }).catch(() => {});
    };
    addEventListener("pagehide", off);
    addEventListener("blur", off);
    return () => {
      removeEventListener("pagehide", off);
      removeEventListener("blur", off);
    };
  }, [token]);

  // --- Esc はどのペインからでも（入力中を除く）-----------------------------
  // モーダルが開いている間は handle しない。`<dialog>` は Esc で閉じるが keydown は document
  // にも届くので、これを忘れると「QR を見ようとして Esc → 上映が止まる」が起きる（P10 の検査項目）。
  // **☰ も同じ**（狭い窓）。メニューを閉じたいだけなのに上映が止まる、を作らない。`kb-host-screen.md` §8
  // **入力中の判定は `isTyping()` 1 本**（contentEditable もここで弾く）
  // 背景（P20）はここに手を入れない。`L` は廃止したので、グローバルに聴くキーは Esc だけ
  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (e.key !== "Escape" || urlsOpen || isTyping(e.target)) return;
      if (menu) return void setMenu(false);
      if (state.onair.kind !== null) stop();
    };
    addEventListener("keydown", onKey);
    return () => removeEventListener("keydown", onKey);
  }, [state.onair.kind, urlsOpen, menu]);

  // 新着は上から積む（= 自動スクロール不要）。能力外の古い分は DOM から落とす
  const now = Date.now();
  const questions = state.items.filter((i) => i.kind === "question").slice(-LIST_MAX).reverse();
  const comments = state.items.filter((i) => i.kind === "comment").slice(-LIST_MAX).reverse();
  const topics = state.topics;
  /** 目次を上映中（P19）。共有レイヤーは映らないので、司会側も開始ボタンを止めて正直にする */
  const tocOn = state.onair.kind === "toc";
  /** 共有中だけヘッダと下段に文言を出す（同じ 4 分岐を 2 回読むので 1 回だけ組む） */
  const copy = shareCopy(state.share, sending);

  const topicList = usePicker(topics.length, (i) => onair("topic", topics[i]!.id));
  const questionList = usePicker(questions.length, (i) => onair("question", questions[i]!.id));

  if (stale) {
    return (
      <main className="stale">
        この URL はもう使えません。
        <br />
        ターミナルに出ている司会用 URL を開き直してください。
      </main>
    );
  }

  return (
    <main className="host">
      <header className="host-top" data-menu={menu || undefined}>
        <p className="host-onair">
          {state.onair.kind === null ? (
            <span className="idle-tag">待機中（上映は QR 全画面）</span>
          ) : (
            <>
              <span className={`badge small ${state.onair.kind}`}>
                {ONAIR_LABEL[state.onair.kind]}
              </span>
              <strong>{state.onair.title}</strong>
              <button className="btn" onClick={stop}>
                上映をやめる <kbd>Esc</kbd>
              </button>
            </>
          )}
        </p>
        {/* ☰（狭い窓だけに出す）。広い窓では `display: none` なので、tools は今までどおり常時表示。
            切断時だけ ☰ に ⚠ を出すのは、パネルが閉じていると `● 再接続中` が読めないから（§3） */}
        <button
          className={`btn host-burger ${up ? "" : "down"}`}
          aria-expanded={menu}
          aria-controls="host-tools"
          title={up ? "ボタン一覧（URL・共有・拍手・弾幕・export）" : "ボタン一覧（再接続中です）"}
          onClick={() => setMenu((v) => !v)}
        >
          ☰{up ? null : " ⚠"}
        </button>
        {/* ☰ の**パネルの外を叩くと閉じる**面（狭い窓だけに出す。`aria-hidden` でいいのは
            同じことが ☰ の再押下と Esc でもできるから）。常に置いて CSS に開閉を決めさせる —
            `menu` で出さないと同じ窓に ☰ を残したまま広げたとき、閉じられない膜が画面を塞ぐ */}
        <div className="host-scrim" aria-hidden onClick={() => setMenu(false)} />
        <div className="host-tools" id="host-tools">
          <button className="btn" onClick={() => setUrlsOpen(true)}>
            URL / QR
          </button>
          {/* 3 状態。サーバの share.state だけを見ると「リロードした司会」のボタンが嘘を書くので、
              **このタブが送っているか**（sending）を主語にする */}
          {sending ? (
            <button
              className="btn warn"
              title="このタブの共有をやめる（上映は議題の表示に戻ります）"
              onClick={() => void stopShare()}
            >
              ■ 共有をやめる
            </button>
          ) : state.share.state === "off" ? (
            <>
              <button
                className="btn"
                disabled={starting || !CAN_SHARE || tocOn}
                title={
                  tocOn
                    ? "目次を上映中は共有の映像を出しません（Esc で目次をやめてから）"
                    : CAN_SHARE
                      ? "タブ／ウィンドウ／カメラを選んで上映に映す。自分のタブを選ぶとこの司会画面が映ります"
                      : LOCAL_ONLY
                }
                onClick={() => void startShare("screen")}
              >
                画面を共有
              </button>
              <button
                className="btn"
                disabled={starting || !CAN_SHARE || tocOn}
                title={tocOn ? "目次を上映中です（Esc で目次をやめてから）" : "カメラ（あなたの顔）を上映に映す"}
                onClick={() => void startShare("camera")}
              >
                カメラ
              </button>
            </>
          ) : (
            // 共有中なのに自分は送っていない = このタブはリロードされた。`getDisplayMedia` は
            // ジェスチャ必須なので、もう一度押してもらう以外に復帰手段がない（plan §7）
            <button
              className="btn primary"
              title="このタブから送り直します（ブラウザの許可窓がもう一度開きます）"
              disabled={starting || !CAN_SHARE}
              onClick={() => void startShare(state.share.kind ?? "screen", true)}
            >
              ↻ 共有を続ける
            </button>
          )}
          {state.share.state !== "off" ? <span className="share-tag">{copy.tag}</span> : null}
          {/* 拍手（P12）。**押している間だけ**上映に「8」の列（個数はランダム）を流す。離すと止まる。
              中身は上映が合成するので、この操作は export（議事録）に 1 行も残らない */}
          <button
            className={`btn clap ${state.control.clap ? "primary" : ""}`}
            aria-pressed={state.control.clap}
            title="押している間、上映に「8」の列（個数も本数も飛ぶ間隔もランダム）の拍手が流れます。離すと止まります（このタブが死んでも 4 秒で自動停止）"
            onPointerDown={(e) => {
              // 押したままマウスを動かしても pointerup を取りこぼさない（離したら必ず止める）
              e.currentTarget.setPointerCapture?.(e.pointerId);
              holding.current = true; // ★この瞬間から更新 ping が走る（サーバの echo を待たない）
              void run("/api/h/control", { clap: true });
            }}
            onPointerUp={stopClap}
            onPointerCancel={stopClap}
            // 長押しが OS の身振り（テキスト選択・呼び出し気泡・スクロール）に取られると
            // `pointerup` が飛ばない。capture が外れた＝指はもうここにない、という合図
            onLostPointerCapture={stopClap}
          >
            {state.control.clap ? "👏 拍手中…" : "👏 拍手"}
          </button>
          <button className={`btn ${state.control.paused ? "warn" : ""}`} onClick={togglePause}>
            {state.control.paused ? "▶ 弾幕を動かす" : "⏸ 弾幕を止める"}
          </button>
          {/* 字幕の総スイッチ（P22）。とめてもマイク画面の認識自体は走り続ける（届くのが止まるだけ）。
              映っていない理由をここで正直に書く — マイク担当は別画面なのでこの操作が見えない */}
          <button
            className={`btn ${state.control.subtitles ? "" : "warn"}`}
            aria-pressed={state.control.subtitles}
            onClick={toggleSubtitles}
            title={
              state.control.subtitles
                ? "上映への字幕表示を止めます（マイク画面の認識は続きますが、上映には届きません）"
                : "字幕の上映を再開します（マイクが次に発話した文から出ます）"
            }
          >
            {state.control.subtitles ? "字幕をとめる" : "字幕を再開する"}
          </button>
          {/* 背景（P20）。押すと**司会と上映が同じ瞬間に**切り替わる（サーバの state を 1 個書くだけ）。
              参加者のスマホはここに従わない — 各自の端末のライト／ダークが真実（`doc/plan-theme.md`）。
              打鍵のショートカット（昔の `L`）は置いていない: 切り替える場所を 1 個に絞りたい */}
          <button
            className="btn"
            onClick={toggleTheme}
            title="司会と上映の背景を切り替えます（明るい会場・映写機向け）。参加者画面は各自の端末の設定に従うので、ここでは変わりません"
          >
            {state.theme === "light" ? "🌙 黒背景にする" : "☀ 白背景にする"}
          </button>
          <button className="btn" onClick={wipe}>
            全消去
          </button>
          <button className="btn" onClick={() => void download()}>
            export
          </button>
          <span className={up ? "dot up" : "dot down"} aria-hidden />
          <span className="host-conn">{up ? "接続中" : "再接続中…"}</span>
        </div>
        {/* 3 ペインを 1 枚に絞るタブ（狭い窓だけ）。`role="tablist"` にすると左右キーの実装を
            要求されるので、参加者画面と同じ「トグルボタン」の形のまま使う（plan §2）。
            件数を出すのは、見ていないタブに新着が積まれたことに気づけないのが一番痛いから */}
        <div className="mode host-tabs" role="group" aria-label="表示する一覧">
          {(
            [
              ["topics", "議題", topics.length],
              ["questions", "質問", questions.length],
              ["comments", "コメント", comments.length],
            ] as const
          ).map(([key, label, n]) => (
            <button
              key={key}
              type="button"
              className={tab === key ? "on" : ""}
              aria-pressed={tab === key}
              onClick={() => setTab(key)}
            >
              {label} <span className="n">{n}</span>
            </button>
          ))}
        </div>
      </header>

      <div className="host-panes" data-tab={tab}>
        <section className="pane" data-pane="topics" aria-label="議題リスト">
          <div className="pane-head">
            <h2>議題 <span className="n">{topics.length}</span></h2>
            {/* 目次（P19）。押すと登録済み議題の一覧が配信画面に出る（`Esc` で待機）。
                上映中は `primary` にして「今これが映っている」をサーバの真実から出す（楽観更新しない） */}
            <button
              className={`btn mini ${tocOn ? "primary" : ""}`}
              aria-pressed={tocOn}
              title="登録済みの議題一覧を配信画面に出す（Esc で待機に戻る）"
              onClick={showToc}
            >
              目次を上映
            </button>
            {/* 待機中文面の入力（P21）。上映の待機画面で QR の下に出る文面。Enter か blur で確定 */}
            <input
              className="note-input"
              value={note}
              maxLength={LIMITS.idleNote}
              placeholder="待機中文面"
              aria-label="待機中文面（上映の待機画面で QR の下に出る）"
              title="上映の待機画面で QR の下に出る文面です（司会と上映が同じ文面に従います）。Enter か入力を離れると確定。空にはできません（空だと前の文面に戻ります）"
              onChange={(e) => setNote(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") saveNote();
              }}
              onBlur={saveNote}
            />
          </div>
          <ul className="rows" role="listbox" tabIndex={0} ref={topicList.listRef} onKeyDown={topicList.onKeyDown}>
            {topics.map((t, i) => (
              <li
                key={t.id}
                role="option"
                aria-selected={topicList.index === i}
                data-sel={topicList.index === i || undefined}
                className={rowClass(state.onair, "topic", t.id, topicList.index === i)}
                onClick={topicList.pick(i, () => onair("topic", t.id))}
              >
                <button className="btn primary mini" onClick={thunk(() => onair("topic", t.id))}>
                  上映
                </button>
                <span className="row-text">
                  {t.title}
                  {t.detail ? <em className="row-sub">{t.detail}</em> : null}
                </span>
                <button className="btn mini" title="編集（下のフォームが更新モードになる）" onClick={thunk(() => startEdit(t))}>
                  ✎
                </button>
                <button className="btn mini" title="削除（記録は消えない）" onClick={thunk(() => drop(t.id))}>
                  ×
                </button>
              </li>
            ))}
          </ul>
          <form className="host-add" onSubmit={(e) => void addTopic(e)}>
            <input
              ref={titleInput}
              value={title}
              maxLength={LIMITS.topicTitle}
              placeholder="議題タイトル"
              aria-label="議題タイトル"
              onChange={(e) => setTitle(e.target.value)}
            />
            <input
              value={detail}
              maxLength={LIMITS.topicDetail}
              placeholder="補足（任意。上映には 3 行まで）"
              aria-label="議題の補足"
              onChange={(e) => setDetail(e.target.value)}
            />
            <button className="btn primary" type="submit" disabled={!title.trim()}>
              {editing === null ? "追加" : "更新"}
            </button>
            {editing === null ? null : (
              <button className="btn" type="button" onClick={resetForm}>
                取り消す
              </button>
            )}
          </form>
        </section>

        <section className="pane" data-pane="questions" aria-label="質問一覧">
          <h2>質問 <span className="n">{questions.length}</span></h2>
          <ul className="rows" role="listbox" tabIndex={0} ref={questionList.listRef} onKeyDown={questionList.onKeyDown}>
            {questions.map((q, i) => (
              <li
                key={q.id}
                role="option"
                aria-selected={questionList.index === i}
                data-sel={questionList.index === i || undefined}
                className={rowClass(state.onair, "question", q.id, questionList.index === i)}
                onClick={questionList.pick(i, () => onair("question", q.id))}
              >
                <button className="btn primary mini" onClick={thunk(() => onair("question", q.id))}>
                  上映
                </button>
                <span className={`row-text ${now - q.createdAt < FRESH_MS ? "fresh" : ""}`}>
                  {q.text}
                  <em className="row-sub">
                    {clock(q.createdAt)} {q.nickname || "匿名"}
                  </em>
                </span>
                <button className="btn mini" title="質問を議題として登録して上映" onClick={thunk(() => toTopic(q.id))}>
                  議題化
                </button>
              </li>
            ))}
          </ul>
          {questions.length === 0 ? <p className="pane-empty">質問はまだありません</p> : null}
        </section>

        <section className="pane" data-pane="comments" aria-label="コメント全件">
          <h2>コメント <span className="n">{comments.length}</span></h2>
          <ul className="rows">
            {comments.map((c) => (
              <li key={c.id} className={`row quiet ${c.hidden ? "is-hidden" : ""}`}>
                <span className={`row-text ${now - c.createdAt < FRESH_MS ? "fresh" : ""}`}>
                  {c.text}
                  <em className="row-sub">
                    {clock(c.createdAt)} {c.nickname || "匿名"}
                    {c.hidden ? "・隠しました" : ""}
                  </em>
                </span>
                {c.hidden ? null : (
                  <button className="btn mini" title="上映から消す（記録は残る）" onClick={thunk(() => hide(c.id))}>
                    隠す
                  </button>
                )}
              </li>
            ))}
          </ul>
          {comments.length === 0 ? <p className="pane-empty">コメントはまだありません</p> : null}
        </section>
      </div>

      <p className="host-foot" role="status" aria-live="polite">
        {error ? (
          <button className="error foot-x" onClick={() => setError("")}>
            {error}（閉じる）
          </button>
        ) : state.share.state !== "off" ? (
          <span className={state.share.state === "error" ? "share-bad" : "hint"}>
            {copy.note}
            {/* 目次中は上映側が共有レイヤーを出さない（`Display.tsx`）。「共有中」だけでは嘘になる */}
            {tocOn ? "／目次を上映中なので映像は映っていません（Esc でやめると戻ります）" : ""}
          </span>
        ) : (
          <span className="hint">↑↓ + Enter で上映／Esc で待機。隠しても export には残ります</span>
        )}
      </p>

      {urlsOpen && <UrlsModal token={token} onClose={() => setUrlsOpen(false)} />}
    </main>
  );
}

// --- 一覧のキーボード選択 -------------------------------------------------

/** `↑↓` でカーソル、`Enter` で上映。選択行を画面内に出す。リスト 1 個につき 1 個使う */
function usePicker(count: number, pick: (index: number) => void) {
  const [cursor, setCursor] = useState(0);
  const listRef = useRef<HTMLUListElement>(null);
  const index = Math.min(cursor, Math.max(0, count - 1));

  useEffect(() => {
    listRef.current?.querySelector("[data-sel]")?.scrollIntoView({ block: "nearest" });
  }, [index]);

  return {
    index,
    listRef,
    /** 行クリック = 上映（行の中のボタンは thunk() で stopPropagation する） */
    pick: (i: number, act: () => void) => (e: MouseEvent) => {
      e.stopPropagation();
      setCursor(i);
      act();
    },
    onKeyDown: (e: KeyboardEvent<HTMLUListElement>) => {
      if (e.key === "ArrowDown") {
        e.preventDefault();
        setCursor((c) => Math.min(count - 1, c + 1));
      } else if (e.key === "ArrowUp") {
        e.preventDefault();
        setCursor((c) => Math.max(0, c - 1));
      } else if (e.key === "Enter" && count > 0) {
        e.preventDefault();
        pick(index);
      }
    },
  };
}

/** 行の中ボタン。行クリック（=上映）を二重発火させない */
const thunk = (act: () => void) => (e: MouseEvent) => {
  e.stopPropagation();
  act();
};

const rowClass = (onair: OnairView, kind: "topic" | "question", id: string, selected: boolean): string =>
  // `is-onair`: 上映画面の `.onair` と衝突させないため（`styles.css` の同じ名前に触発される）
  `row ${onair.kind === kind && onair.id === id ? "is-onair" : ""} ${selected ? "sel" : ""}`.trim();
