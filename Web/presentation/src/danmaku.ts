import type { Item } from "./shared";

/**
 * 弾幕（ニコニコ風の横流れ）。**移動は CSS animation だけ**にして、JS は毎フレーム触らない。
 * JS の仕事は「どのレーンに流すか」のレーン割り当てだけ。
 *
 * `createLanes` と `enqueue` は DOM を見ない純粋な部分。「重ならない」をここで保証するので
 * 単位テスト（danmaku.test.ts）で叩けるように切り出してある。
 */

export const LANE_H = 56; // 行高（本文 34px + 余白）
export const FLIGHT_SPEED = 200; // px/秒。1920px を約 10 秒で横切る
export const LANE_GAP_PX = 480; // 前の弾幕の後にあける水平余白（画面の 1/4 ≈ 14 字ぶん）
export const QUEUE_MAX = 50; // 全レーン埋まっているときの待ち行列上限。超過は捨てる（詰まった画面よりマシ）
const FLUSH_MS = 100;

export const laneCount = (height: number): number =>
  Math.max(1, Math.min(10, Math.floor(Math.max(0, height) / LANE_H)));

export type Lanes = {
  count: number;
  /** 最も早く空くレーン。全部埋まっていれば at は未来（呼び出し側が待つ） */
  next: (now: number) => { lane: number; at: number };
  /** `now` の時点で**今すぐ使える**レーン一覧（拍手のランダム選びが使う。無ければ空配列） */
  free: (now: number) => number[];
  /** このレーンを holdSec 秒使う、と予約する */
  occupy: (lane: number, at: number, holdSec: number) => void;
  reset: () => void;
};

export function createLanes(count: number): Lanes {
  const freeAt: number[] = Array.from({ length: Math.max(1, count) }, () => 0);
  return {
    count: freeAt.length,
    next(now) {
      let lane = 0;
      for (let i = 1; i < freeAt.length; i++) if ((freeAt[i] ?? 0) < (freeAt[lane] ?? 0)) lane = i;
      return { lane, at: Math.max(now, freeAt[lane] ?? 0) };
    },
    free(now) {
      const out: number[] = [];
      for (let i = 0; i < freeAt.length; i++) if ((freeAt[i] ?? 0) <= now) out.push(i);
      return out;
    },
    occupy(lane, at, holdSec) {
      freeAt[lane] = at + holdSec * 1000;
    },
    reset() {
      for (let i = 0; i < freeAt.length; i++) freeAt[i] = 0;
    },
  };
}

/** 待ち行列。溢れたら古い方を捨てる（後から来た発言を優先したい） */
export const enqueue = (queue: Item[], items: Item[]): Item[] => {
  const next = [...queue, ...items];
  return next.length > QUEUE_MAX ? next.slice(-QUEUE_MAX) : next;
};

// --- 拍手（P12）----------------------------------------------------------

/** 拍手 1 本の「8」の個数。**2〜16（平均 9 ≒ 指定された 888888888）**を毎回抽選する */
export const CLAP_MIN = 2;
export const CLAP_MAX = 16;
/** 1 脈（連打のかたまり）で同時に叩く本数。人が拍手すると 1 手ずつ来ないのでこれがないと寂しい */
export const CLAP_BEATS_MIN = 1;
export const CLAP_BEATS_MAX = 4;
/**
 * 次の脈までの間隔（ms）。**`rnd()²` の右下がり分布**なのでたいてい詰まって来て、たまに
 * ひと呼吸があむ。等間隔（一様分布）が一番「機械の拍手」に見える
 */
export const CLAP_GAP_MIN = 20;
export const CLAP_GAP_MAX = 160;
/**
 * 拍手の飛行速度（px/秒）の基準。コメント（200）より速いと、1 本が画面にいる時間が短いぶん
 * 同じ DOM ノード数で多く流れる。速いほど追い越しも起きる
 */
export const CLAP_FLIGHT_SPEED = 400;
/**
 * 1 本ごとの速度のばらつき（`CLAP_FLIGHT_SPEED` への倍率）。**同じ速さだと並んだまま交差しない**
 * ので、いくら出しても「等間隔に敷き詰めた帯」にしか見えない。速い 8 が遅い 8 を追い抜いて
 * 交差して初めて「沢山人が拍手している」に見える（→ 拍手はレーンを予約しない）
 */
export const CLAP_SPEED_MIN = 0.6;
export const CLAP_SPEED_MAX = 1.5;

/**
 * 拍手の縦スロット（px）。コメントのレーンは 56px だからそこへ寄せると**縦位置は 10 通り**しかなく、
 * 並びが目立つ。34px の文字を 17px 刻みにすると（1080p の弾幕領域で **37 通り**）縦がバラける。
 * スロット幅 17px は文字高さ 34px の半分なので、隣り合うスロットの 8 は必ず縦に重なる
 */
export const CLAP_ROW_H = 17;
/**
 * 拍手の文字の高さ（px）。下端ではみ出さないぶんを引くので、実際の描画高さと一致している必要がある。
 * `styles.css` の `.danmaku-item`（34px）＋ `[data-clap] { line-height: 1 }` ＝きっちり 34px
 */
export const CLAP_H = 34;

/** 拍手を置いてよい縦スロットの数（下端ではみ出さないぶん引く） */
export const clapRows = (height: number): number =>
  Math.max(1, Math.floor((Math.max(0, height) - CLAP_H) / CLAP_ROW_H) + 1);

/**
 * 今置いてよいスロット。**コメントの飛んでいるレーンの高さは避ける**（8 同士は縦に重なってよいが、
 * 発言の上に重ねるのは読みやすさの話なので別）。34px の 8 がレーン（56px）に掛からない行を返す。
 * 弾幕領域の最下部（レーンの外）は常に使ってよい
 */
export const freeRows = (rows: number, freeLanes: number[], laneTotal: number): number[] => {
  const free = new Set(freeLanes);
  const out: number[] = [];
  for (let row = 0; row < rows; row++) {
    const top = row * CLAP_ROW_H;
    let ok = true;
    for (let lane = Math.floor(top / LANE_H); lane < laneTotal && lane * LANE_H < top + CLAP_H; lane++)
      if (!free.has(lane)) {
        ok = false;
        break;
      }
    if (ok) out.push(row);
  }
  return out;
};

/**
 * 拍手を 1 本出してよいか。**待ち行列が空のあいだだけ**、コメントの飛んでいない高さに重ねる。
 *
 * 拍手を `queue` に入れると（最大 50 本ぶん）本物のコメントが**最悪 26 分**（50 ÷ 毎秒 1.9 件）
 * 待たされ、「書き込んでも映らない画面」になる。処理能力が毎秒 1.9 件しかない話の直接の帰結なので
 * ここは純粋関数として切り出してテストする（`doc/plan-applause.md` §4）
 */
export const clapGap = (queueLength: number, clapping: boolean): boolean =>
  clapping && queueLength === 0;

/** 拍手 1 本の中身（「8」を 2〜16 個）。乱数は**引数で受け取る**（純粋関数なのでテストで seed を固定できる） */
export const clapBeat = (rnd: () => number): string =>
  "8".repeat(CLAP_MIN + Math.floor(rnd() * (CLAP_MAX - CLAP_MIN + 1)));

/**
 * 拍手 1 脈の抽選: 同時に叩く本数（1〜4）と、次の脈までの間隔。
 * 間隔は `rnd()²` で右下がりにする（一様分布だと等間隔に見えて機械の拍手になる）
 */
export const clapPulse = (rnd: () => number): { beats: number; gapMs: number } => ({
  beats: CLAP_BEATS_MIN + Math.floor(rnd() * (CLAP_BEATS_MAX - CLAP_BEATS_MIN + 1)),
  gapMs: CLAP_GAP_MIN + rnd() * rnd() * (CLAP_GAP_MAX - CLAP_GAP_MIN),
});

/** 1 本ごとの飛行速度（px/秒）。ばらつきがないと並んだまま交差せず、重なりが見えない */
export const clapSpeed = (rnd: () => number): number =>
  CLAP_FLIGHT_SPEED * (CLAP_SPEED_MIN + rnd() * (CLAP_SPEED_MAX - CLAP_SPEED_MIN));

/**
 * 空き一覧から **1 個をランダムに**選ぶ（レーンでも縦スロットでも同じ）。
 * 最早空きを順番に引く（`Lanes.next`）と、空画面では 0→1→2… の順に出て**階段に見える**
 */
export const pickLane = (free: number[], rnd: () => number): number | undefined => {
  if (free.length === 0) return undefined;
  const i = Math.floor(rnd() * free.length);
  return free[i >= free.length ? free.length - 1 : i];
};

/** `spawn` が実際に扱う中身。`Item` から拍手（`clap`・`speed`）まで 1 形で受ける */
type Bullet = { id: string; text: string; nick?: string; clap?: boolean; speed?: number };

export type Danmaku = {
  push: (items: Item[]) => void;
  hide: (id: string) => void;
  clear: () => void;
  setPaused: (paused: boolean) => void;
  setClap: (on: boolean) => void;
  destroy: () => void;
};

export function createDanmaku(root: HTMLElement): Danmaku {
  const lanes = createLanes(laneCount(root.clientHeight));
  /** 拍手の縦スロット数（17px 刻み）。レーンの 10 通りよりずっと多い＝縦がバラける */
  const rows = clapRows(root.clientHeight);
  let queue: Item[] = [];
  let paused = false;
  let clapping = false;
  let clapSeq = 0;
  /** 次の脈（連打のかたまり）を始めてよい時刻（`clapPulse` の抽選で前に進む）。本物コメントには影響しない */
  let clapNextAt = 0;

  const reset = () => {
    for (const node of Array.from(root.children)) node.remove();
  };

  /**
   * 1 本出す。縦は **px で受け取る**（コメントはレーンの `lane * LANE_H`、拍手は 17px 刻みの任意の高さ）。
   * `reserveLane` を渡したときだけレーンを予約する＝**予約するのはコメントだけ**、拍手は誰でも重ねる
   */
  const spawn = (b: Bullet, top: number, at: number, reserveLane?: number) => {
    const node = document.createElement("div");
    node.className = "danmaku-item";
    node.dataset.id = b.id;
    if (b.clap) node.dataset.clap = "1"; // 配色だけ変える（`--accent`）。書式はコメントと同じ
    node.style.top = `${top}px`;

    if (b.nick) {
      const nick = document.createElement("span");
      nick.className = "danmaku-nick";
      nick.textContent = b.nick;
      node.append(nick);
    }
    const text = document.createElement("span");
    text.textContent = b.text;
    node.append(text);

    node.style.visibility = "hidden"; // はみ出し判定に幅が要る。画面外（left:100%）なので見えない
    root.append(node);

    const travel = root.clientWidth + node.offsetWidth;
    const speed = b.speed ?? FLIGHT_SPEED; // 拍手は本ごとに速さが違う（→ 追い越しと重なりが見える）
    const duration = travel / speed;
    node.style.setProperty("--travel", `${-travel}px`);
    node.style.animationDuration = `${duration}s`;
    node.style.visibility = "";

    // **レーンを予約するのはコメントだけ**（コメント同士は絶対に重ねない）。拍手は予約しないので
    // 同じ高さに何本でも重ねられる＝速さ違いで交差して「沢山の拍手」に見える。
    // 予約しないので密度の天井も消える（毎秒本数は脈の速さだけで決まる）
    if (reserveLane !== undefined)
      lanes.occupy(reserveLane, at, (node.offsetWidth + LANE_GAP_PX) / speed);
    node.addEventListener("animationend", () => node.remove()); // 放置すると 2 時間で落ちる
    // animationend が来ない場合の保険（削除は冪等）
    setTimeout(() => node.remove(), (duration + 5) * 1000);
  };

  const flush = () => {
    if (paused) return; // 今流れているものだけ出し切る。止めている間の新着は溜めない
    const now = Date.now();
    while (queue.length > 0) {
      const { lane, at } = lanes.next(now);
      if (at > now) break;
      const item = queue.shift();
      if (item)
        spawn(
          { id: item.id, text: item.text, nick: item.nickname || undefined },
          lane * LANE_H,
          at,
          lane, // コメントはレーンを予約する（拍手は渡さない＝重ねてよい）
        );
    }
    // 拍手（plan §4）。**本物コメントが並んでいないあいだだけ**、抽選した「脈」ごとに 1〜4 本を、
    // **コメントの飛んでいない高さ**へ。長さ / 本数 / 間隔 / 縦位置 / **速さ**を毎回抽選するので、
    // 等間隔・等長さ・階段順にならず、速い 8 が遅い 8 を抜かして**互いに重なる**
    if (clapGap(queue.length, clapping) && now >= clapNextAt) {
      const pulse = clapPulse(Math.random);
      clapNextAt = now + pulse.gapMs;
      // 縦はレーン（56px）ではなく 17px 刻み。コメントの高さだけ避けて、あとはどこにでも置ける
      const pool = freeRows(rows, lanes.free(now), lanes.count);
      for (let i = 0; i < pulse.beats && pool.length > 0; i++) {
        const row = pickLane(pool, Math.random);
        if (row === undefined) break;
        // 同じ脈で同じ高さに 2 本重ねても開始位置が同じで無駄なので、脈の中では 1 回だけ
        pool.splice(pool.indexOf(row), 1);
        spawn(
          {
            id: `clap_${++clapSeq}`,
            text: clapBeat(Math.random),
            clap: true,
            speed: clapSpeed(Math.random),
          },
          row * CLAP_ROW_H,
          now,
        );
      }
    }
  };

  // ponytail: レーン数は生成時の高さで確定。上映中にウィンドウサイズを変えても再計算しない
  const timer = setInterval(flush, FLUSH_MS);

  return {
    push(items) {
      if (paused) return;
      queue = enqueue(queue, items);
    },
    hide(id) {
      root.querySelector(`[data-id="${CSS.escape(id)}"]`)?.remove();
    },
    clear() {
      reset();
      queue = [];
      lanes.reset();
    },
    setPaused(next) {
      paused = next;
      if (!next) flush();
    },
    setClap(on) {
      clapping = on;
      if (!on) return;
      clapNextAt = 0; // 押し始めた瞬間に 1 本目が出る（前回の待合を持ち越さない）
      flush(); // ⏸ 中なら flush 自身が何もしない
    },
    destroy() {
      clearInterval(timer);
      reset();
      queue = [];
    },
  };
}
