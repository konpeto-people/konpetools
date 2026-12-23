// 検証規則とドメイン型を、サーバとフロントの**両方**が同じソースから読む。
// build 工程を持たせず、package.json の exports から .ts を直接参照する。

export type Role = "participant" | "display" | "host" | "mic";
export type ItemKind = "comment" | "question";
export type OnairKind = "topic" | "question" | "toc";

/** 背景（P20）。`html.light` を付けるかどうかなので 2 値だけ */
export type Theme = "dark" | "light";
/** 状態にも射影にも必ず載せる既定値。画面は「未定」を扱わない */
export const DEFAULT_THEME: Theme = "dark";
/** API 境界で使う 1 判定。`"white"` や `"auto"` は通さない（客席の OS 追随はここに載せない） */
export const isTheme = (value: unknown): value is Theme => value === "dark" || value === "light";

/** 待機中の注記（P21）。上映の待機画面で QR の下に出る文面。司会が司会画面から変える（`doc/plan-idle-note.md`） */
export const DEFAULT_IDLE_NOTE = "QR を読み込むと書き込めます";

/** 上映中の種類 → 画面に出す語。司会ヘッダ / 上映の badge / 参加者 footer が同じ 1 本を読む */
export const ONAIR_LABEL: Record<OnairKind, string> = { topic: "議題", question: "質問", toc: "目次" };

export type Item = {
  id: string;
  seq: number;
  kind: ItemKind;
  text: string;
  nickname: string;
  createdAt: number;
  /** 上映から消したことを記録する（**記録は消さない**）。司会一覧と export に残る */
  hidden?: boolean;
};

export type Topic = {
  id: string;
  title: string;
  detail: string;
  createdAt: number;
};

/** 上映中。これがこのシステムの中心。null = 待機中（上映は QR 全画面） */
export type Onair = { kind: OnairKind; id: string } | null;

/** 上映画面のタイトル領域に描くもの。サーバが解決して渡すのでクライアントは引かない */
export type OnairView = {
  kind: OnairKind | null;
  id: string | null;
  title: string | null;
  /** 議題の補足（32px で 2〜3 行）。質問が onair のときは空（本文がタイトルそのもの） */
  detail: string | null;
  /**
   * **目次を上映中だけ**入る、登録済み議題のタイトル一覧（追加順）。
   * 上映は `EVT.topics` を受け取らない（`app.ts` の `delivers()`）ので、目次の中身はここで渡す。
   * `detail`（出典ニックネーム等）は客席に見せない — タイトルだけ載せる
   */
  toc?: string[];
};

/**
 * 上映コントロール。`clap` は**司会が拍手ボタンを押している間だけ true**。
 * 拍手の中身（「8」の列）は流さず、**上映が弾幕エンジン内で合成**する。
 * サーバの `items` に載せない＝**export（議事録）に 8 が並ばない**（`doc/plan-applause.md` §1）。
 * `subtitles`（P22）は司会からの字幕の総スイッチ。false のあいだサーバは字幕 POST を**中継しない**
 * （マイク画面の認識は走り続けるが上映には届かない。マイク画面は SSE を持たないのでこのことを知らない）
 */
export type Control = { paused: boolean; clap: boolean; subtitles: boolean };

/**
 * 字幕メッセージ（P22）。マイク画面が認識して POST し、サーバは**状態として持たずそのまま中継**する。
 * `text: ""` は消去指示（停止ボタン・ページ閉時）。**ring buffer に載せず export にも残さない**
 * 「その場限りの演出」側（拍手・共有と同じ）。`doc/plan-subtitles.md`
 */
export type SubtitleFrame = { text: string; final: boolean };

// --- 画面共有（P11）------------------------------------------------------

export type ShareState = "off" | "connecting" | "live" | "error";
export type ShareKind = "screen" | "camera";

/**
 * 画面共有の状態。**司会→上映だけを結ぶライブ専用**なので ring buffer に載せない
 * （共有の断片は 1 座談会で数百個。300 枠を埋めると再接続の再生が壊れる）
 */
export type Share = {
  state: ShareState;
  kind: ShareKind | null;
  /** 共有中のウィンドウ名（ブラウザに許可したままの文字列）。UI 表示にだけ使う */
  label: string;
  /** watchdog（connecting の取りこぼし検知）用の最終更新時刻 */
  updatedAt: number;
};

/** 保存・再開後は必ずこれ。嘘の「共有中」を作らない */
export const offShare = (): Share => ({ state: "off", kind: null, label: "", updatedAt: 0 });

/**
 * WebRTC のシグナリング中身。サーバは中を見ず宛先にそのまま中継する（plan §2.1）。
 * `type` は SDP 系（offer/answer）と `ice`、受け手の再生要求 `ready` だけ通す
 */
export type ShareSignalType = "offer" | "answer" | "ice" | "ready";
/** 中継する signal の形状（sdp と candidate は type どちらか一方だけ入る） */
export type ShareSignalPayload = { type: string; sdp?: string; candidate?: unknown };

export type Session = {
  /** `m` はマイク画面（P22 字幕）。QR には載せない（Tailscale https か localhost でしか開けない画面） */
  tokens: { p: string; d: string; h: string; m: string };
  baseUrl: string;
  startedAt: number;
  seq: number;
  topics: Topic[];
  items: Item[];
  onair: Onair;
  control: Control;
  share: Share;
  /** 司会が切り替える背景。司会と上映が同じ 1 個に従う（`doc/plan-theme.md`） */
  theme: Theme;
  /** 待機中の注記（P21）。司会が議題ペイン見出しの input から変える。司会と上映が同じ 1 個に従う（`doc/plan-idle-note.md`） */
  idleNote: string;
};

/** 上映向け射影: 議題タイトルと control と共有状態だけ。全件をトークン 1 個で抜かせない */
export type DisplayState = {
  seq: number;
  onair: OnairView;
  control: Control;
  share: Share;
  theme: Theme;
  /** 待機中に QR の下に出す文面（P21）。司会と上映が同じ 1 個に従う */
  idleNote: string;
};

export type HostState = DisplayState & { topics: Topic[]; items: Item[] };

/**
 * 射影 state の初期値（snapshot 到着前の seed）。**司会と上映の `EMPTY` が同一リテラルの二重実装に
 * なっていた**ので 1 本に寄せる（Host はここに `topics/items` を足すだけ）。
 * 既定値（`offShare()` / `DEFAULT_THEME` / `DEFAULT_IDLE_NOTE`）の修正はここ 1 箇所で済む
 */
export function emptyDisplayState(): DisplayState {
  return {
    seq: 0,
    onair: { kind: null, id: null, title: null, detail: null },
    control: { paused: false, clap: false, subtitles: true },
    share: offShare(),
    theme: DEFAULT_THEME,
    idleNote: DEFAULT_IDLE_NOTE,
  };
}

/**
 * 司会が URL を配るための射影（P10）。バンドルには埋め込まず、`/api/h/urls` の応答にだけ載る。
 * 司会 URL もここに入る（画面には既定でマスキングして出す）
 *
 * `local` は **この Mac で開く用の origin**（P18）。3 URL は base 版のまま返すので QR と配る URL は不変、
 * モーダルが `origin + pathname` で組み替えて 127.0.0.1 版を出す（ポートはサーバしか知らない）
 */
export type Urls = {
  base: string;
  local: string;
  participant: string;
  display: string;
  host: string;
  /** マイク画面（P22 字幕）。https か localhost でしか開けないので、コピー元としてここに置く */
  mic: string;
};

// --- 配信イベント -------------------------------------------------------

export const EVT = {
  snapshot: "snapshot",
  item: "item",
  topics: "topics",
  onair: "onair",
  control: "control",
  hide: "hide",
  clear: "clear",
  /** 共有状態の変化。off / connecting / live / error の 4 状態だけを運ぶ（低頻度） */
  share: "share",
  /** 背景（dark / light）。司会が切ると司会と上映の 2 画面が同じフレームで従う（参加者には流れない） */
  theme: "theme",
  /** 待機中の注記（P21）。司会が変えると司会と上映が同じ 1 個に従う。string をそのまま載せる */
  idleNote: "idle_note",
  /** WebRTC のシグナリング中継。**ring buffer を通らない**（高頻度・volatile）。参加者には流さない */
  signal: "share-signal",
  /**
   * 字幕（P22）。`SubtitleFrame` を載せ、**ring buffer を通らない**（速報が毎秒 4 個並ぶので、
   * 共有 signal と同じ `relay` 経路）。上映だけに流れる（`delivers()`）
   */
  subtitle: "subtitle",
  /**
   * 必ず **event として** 送る。`: hb` のようなコメント行にすると EventSource が無視して
   * watchdog（45 秒無受信で再接続）が誤発火する。spike で確認済み。
   */
  heartbeat: "hb",
} as const;

export type ServerEventName = (typeof EVT)[keyof typeof EVT];

/**
 * SSE frame → state。**司会と上映で一字一句おんなじ 5 分岐（`share` / `control` / `onair` / `theme` / `idleNote`）だけ**を
 * ここに寄せる。`snapshot` と `signal` は画面側で副作用が違う（司会は `reattach`、上映は `ready` を
 * 要求する）ので各自に残す。未知の frame は `prev` をそのまま返す（呼び出し側の else に渡す）
 */
export function applySharedFrame<T extends DisplayState>(prev: T, name: string, data: unknown): T {
  if (name === EVT.share) return { ...prev, share: data as Share };
  if (name === EVT.control) return { ...prev, control: data as Control };
  if (name === EVT.onair) return { ...prev, onair: data as OnairView };
  if (name === EVT.theme) return { ...prev, theme: data as Theme };
  if (name === EVT.idleNote) return { ...prev, idleNote: data as string };
  return prev;
}

/**
 * 共有フレームの 5 種かどうか。**以前は司会と上映の呼び出し口に同じ OR ガード（5 条件列挙）が
 * 2 本あった**ので、新イベント追加時に `applySharedFrame` + ガード 2 本の 3 箇所修正 needed だった。
 * ガードの判定はこの 1 本だけを見る（本体 `applySharedFrame` の 5 分岐と常にセットで更新すること）
 */
export function isSharedFrame(name: string): boolean {
  return (
    name === EVT.share ||
    name === EVT.control ||
    name === EVT.onair ||
    name === EVT.theme ||
    name === EVT.idleNote
  );
}

// --- 長さ上限 -----------------------------------------------------------

export const LIMITS = {
  comment: 30, // 横流れで読める上限。意図的な仕様
  question: 60, // 弾幕に載らないので長くてよい
  nickname: 12,
  topicTitle: 40,
  topicDetail: 200,
  idleNote: 60,
  /** 字幕 1 行（P22）。認識の 1 文がこれを超えることは滅多に無い。超えたらマイク画面が切る */
  subtitle: 120,
} as const;

/** 絵文字やサロゲートペアを 1 字として数える。String.length を使わない */
export const charLen = (s: string): number => [...s].length;

// --- 検証（境界で正しく動く方を選ぶ。サーバで必ず通す） ------------------

export type Validated<T> = { ok: true; value: T } | { ok: false; error: string };

const ok = <T,>(value: T): Validated<T> => ({ ok: true, value });
const ng = (error: string): Validated<never> => ({ ok: false, error });

/**
 * 1 行テキストの検証。改行を空白に直すのは SSE の data 行を壊さないため
 * （JSON に載せるので元々壊れないが、上映 DOM に改行が混ざるのも防ぎたい）。
 */
function line(value: unknown, field: string, max: number, required: boolean): Validated<string> {
  // 省略された任意項目（nickname など）は undefined で届く。必須項目ならここで弾く
  if (value === undefined || value === null) return required ? ng(`${field} は空にできない`) : ok("");
  if (typeof value !== "string") return ng(`${field} は文字列で`);
  const v = value.replace(/[\r\n\u0000]+/g, " ").trim();
  if (v.length === 0) return required ? ng(`${field} は空にできない`) : ok("");
  if (charLen(v) > max) return ng(`${field} は ${max} 字まで（現在 ${charLen(v)} 字）`);
  return ok(v);
}

export const validate = {
  comment: (v: unknown) => line(v, "comment", LIMITS.comment, true),
  question: (v: unknown) => line(v, "question", LIMITS.question, true),
  nickname: (v: unknown) => line(v, "nickname", LIMITS.nickname, false),
  topicTitle: (v: unknown) => line(v, "title", LIMITS.topicTitle, true),
  topicDetail: (v: unknown) => line(v, "detail", LIMITS.topicDetail, false),
  idleNote: (v: unknown) => line(v, "idleNote", LIMITS.idleNote, true),
  /** 空を許す（`text: ""` は消去指示）。長さだけ見て改行を潰すのは投稿と同じ */
  subtitle: (v: unknown) => line(v, "text", LIMITS.subtitle, false),
} as const;

// --- トークン -----------------------------------------------------------

export const TOKEN_BYTES = 16; // 128bit。base64url で 22 文字。以上は QR が読みづらくなるだけ

/** WebCrypto のみ。ブラウザでも Bun でも動く（timingSafeEqual はサーバ側、server/src/tokens.ts） */
export function newToken(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(TOKEN_BYTES));
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export const isTokenShape = (s: string | undefined): s is string =>
  typeof s === "string" && s.length === 22 && /^[A-Za-z0-9_-]+$/.test(s);

// --- 短い id ------------------------------------------------------------

export const newId = (prefix: string): string =>
  `${prefix}_${crypto.getRandomValues(new Uint8Array(6)).reduce((a, b) => a + b.toString(36).padStart(2, "0"), "")}`;
