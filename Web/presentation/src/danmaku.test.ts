import { describe, expect, test } from "bun:test";
import type { Item } from "./shared";
import {
  clapBeat,
  clapGap,
  clapPulse,
  clapRows,
  clapSpeed,
  createLanes,
  enqueue,
  freeRows,
  laneCount,
  type Lanes,
  pickLane,
  CLAP_BEATS_MAX,
  CLAP_BEATS_MIN,
  CLAP_FLIGHT_SPEED,
  CLAP_GAP_MAX,
  CLAP_GAP_MIN,
  CLAP_H,
  CLAP_MAX,
  CLAP_MIN,
  CLAP_ROW_H,
  CLAP_SPEED_MAX,
  CLAP_SPEED_MIN,
  FLIGHT_SPEED,
  LANE_GAP_PX,
  LANE_H,
  QUEUE_MAX,
} from "./danmaku";

const item = (n: number): Item => ({
  id: `c_${n}`,
  seq: n,
  kind: "comment",
  text: `コメント ${n}`,
  nickname: "",
  createdAt: n,
});

describe("laneCount", () => {
  test("高さ 56px で 1 枚。0 以下でも 1 は割らない。10 で頭打ち", () => {
    expect(laneCount(0)).toBe(1);
    expect(laneCount(-100)).toBe(1);
    expect(laneCount(55)).toBe(1);
    expect(laneCount(112)).toBe(2);
    expect(laneCount(648)).toBe(10); // 1080 の 60% 領域 → 頭打ち
  });
});

describe("createLanes", () => {
  test("空のレーンを優先し、埋まっているレーンは次に空く時刻まで選ばない", () => {
    const lanes = createLanes(2);
    expect(lanes.next(1000)).toEqual({ lane: 0, at: 1000 });
    lanes.occupy(0, 1000, 7.5); // → freeAt[0] = 8500
    expect(lanes.next(1000)).toEqual({ lane: 1, at: 1000 }); // 空いている方へ
    lanes.occupy(1, 1000, 3); // → freeAt[1] = 4000
    expect(lanes.next(1000)).toEqual({ lane: 1, at: 4000 }); // 最早の空きを待つ
    expect(lanes.next(9000)).toEqual({ lane: 1, at: 9000 }); // どちらも空いたので、一番長く空いている方
  });

  test("reset ですぐ打てる状態に戻る（clear 相当）", () => {
    const lanes = createLanes(2);
    lanes.occupy(0, 0, 30);
    lanes.occupy(1, 0, 30);
    lanes.reset();
    expect(lanes.next(0)).toEqual({ lane: 0, at: 0 });
  });

  test("count は 1 未満にならない（高さ 0 の領域でも落ちない）", () => {
    expect(createLanes(0).count).toBe(1);
  });
});

describe("enqueue", () => {
  test("QUEUE_MAX を超えたら古い方を捨てる（後の発言を優先）", () => {
    const first = Array.from({ length: QUEUE_MAX }, (_, i) => item(i));
    const next = enqueue(first, [item(999), item(998)]);
    expect(next).toHaveLength(QUEUE_MAX);
    expect(next.at(-1)?.id).toBe("c_998");
    expect(next[0]?.id).toBe("c_2"); // 先頭 2 件が落ちた
  });

  test("上限未満ならそのまま積む", () => {
    expect(enqueue([item(0)], [item(1)])).toHaveLength(2);
  });
});

// --- 弾幕の込み合い（plan-display.md の完了条件を DOM なしの仮想時刻で再現する）---

const STAGE_WIDTH = 1920;
const STAGE_HEIGHT = 648; // 1080 の 60%
const CHAR_PX = 34; // styles.css の .danmaku-item と揃える

const textWidth = (chars: number, nickname: boolean) => chars * CHAR_PX + (nickname ? 70 : 0);
const holdMs = (chars: number) => ((textWidth(chars, true) + LANE_GAP_PX) / FLIGHT_SPEED) * 1000;
const flightMs = (chars: number) => ((textWidth(chars, true) + STAGE_WIDTH) / FLIGHT_SPEED) * 1000;

type Flight = { lane: number; start: number; end: number; hold: number };

/**
 * `createDanmaku` の flush と同じ手順（`lanes.next` → 空きがなければ諦める → `shift` → `occupy`）を
 * 仮想時刻で回す。`simulate`（本物コメント）と `clapRun`（拍手）が**同じ割当順序**を通るように
 * 1 本にしてある。出た 1 件ごとに `sink` を呼ぶので、呼び出し側の収集だけ別々に書ける
 */
function pumpComments(
  lanes: Lanes,
  queue: Item[],
  now: number,
  chars: number,
  sink: (lane: number, at: number) => void,
): void {
  while (queue.length > 0) {
    const { lane, at } = lanes.next(now);
    if (at > now) break; // 全部埋まっている → 次の tick まで待つ
    queue.shift();
    lanes.occupy(lane, at, holdMs(chars) / 1000);
    sink(lane, at);
  }
}

/** createDanmaku の flush と同じ手順を、DOM なしの仮想時刻で回す */
function simulate(count: number, everyMs: number, chars: number) {
  const lanes = createLanes(laneCount(STAGE_HEIGHT));
  const flights: Flight[] = [];
  let queue: Item[] = [];
  let dropped = 0;
  let arrived = 0;

  for (let now = 0; now <= (count - 1) * everyMs + flightMs(chars) + 1000; now += 100) {
    const incoming: Item[] = [];
    while (arrived < count && arrived * everyMs <= now) incoming.push(item(arrived++));
    const before = queue.length + incoming.length;
    queue = enqueue(queue, incoming);
    dropped += before - queue.length;

    pumpComments(lanes, queue, now, chars, (lane, at) =>
      flights.push({ lane, start: at, end: at + flightMs(chars), hold: holdMs(chars) }),
    );
  }
  return { flights, dropped, arrived, lanes: lanes.count };
}

/** 同じレーンで、前が「画面を出きって + 余白ぶん進む」前に次を出していないか */
const collisions = (flights: Flight[]): number => {
  let bad = 0;
  const byLane = new Map<number, Flight[]>();
  for (const f of flights) byLane.set(f.lane, [...(byLane.get(f.lane) ?? []), f]);
  for (const lane of byLane.values()) {
    const sorted = lane.sort((a, b) => a.start - b.start);
    for (let i = 1; i < sorted.length; i++) {
      const prev = sorted[i - 1]!;
      if (sorted[i]!.start < prev.start + prev.hold - 1) bad++;
    }
  }
  return bad;
};

/** 画面上に同時に存在する弾幕ノードのピーク（＝放置すると増える DOM 量の上限） */
const peakNodes = (flights: Flight[]): number => {
  const marks = flights.flatMap((f) => [f.start, -f.end]).sort((a, b) => Math.abs(a) - Math.abs(b));
  let live = 0;
  let peak = 0;
  for (const mark of marks) {
    live += mark > 0 ? 1 : -1;
    peak = Math.max(peak, live);
  }
  return peak;
};

describe("弾幕の込み合い", () => {
  test("現実的な負荷（1 件/秒 × 60 秒）は落としゼロで流れ、同一レーンで重ならない", () => {
    const { flights, dropped, arrived } = simulate(60, 1000, 14);
    expect(arrived).toBe(60);
    expect(dropped).toBe(0);
    expect(flights).toHaveLength(60);
    expect(collisions(flights)).toBe(0);
  });

  test("burst（5 件/秒 × 60 秒）でも重ならず、同時ノードは 2 レーン分を超えない", () => {
    const { flights, dropped, lanes } = simulate(300, 200, 30); // 最長 30 字の最悪ケース
    expect(collisions(flights)).toBe(0);
    expect(peakNodes(flights)).toBeLessThanOrEqual(lanes * 2);
    // 処理能力を超えた分は古い方から捨てて、画面が詰まるのを防ぐ
    expect(dropped).toBeGreaterThan(0);
  });

  test("処理能力: 10 レーンで毎秒約 1.9 件（14 字）/ 約 1.3 件（30 字）", () => {
    const capacity = (chars: number) => (laneCount(STAGE_HEIGHT) * 1000) / holdMs(chars);
    expect(capacity(14).toFixed(1)).toBe("1.9");
    expect(capacity(30).toFixed(1)).toBe("1.3");
  });
});

// --- 拍手（doc/plan-applause.md §4）--------------------------------------

/** テスト用の決定的な乱数（Lehmer LCG）。同じ並ぶ順が再現できること自体に検査の意味がある */
const prng = (seed: number) => {
  let s = seed;
  return () => {
    s = (s * 16807) % 2147483647;
    return s / 2147483647;
  };
};

/** 実際の flush（本物 → 拍手の順 / 脈の抽選 / 空き縦スロットからランダム / 速さも抽選）を DOM なしで回す */
type Bullet0 = { at: number; chars: number; row: number; speed: number };

function clapRun(seconds: number, onComment?: (now: number) => Item[]) {
  const rnd = prng(7);
  const lanes = createLanes(laneCount(STAGE_HEIGHT));
  const rows = clapRows(STAGE_HEIGHT);
  const held: Bullet0[] = [];
  let queue: Item[] = [];
  let nextAt = 0;
  let arrivedAt = -1;
  let commentAt = -1;

  for (let now = 0; now <= seconds * 1000; now += 100) {
    const incoming = onComment?.(now) ?? [];
    if (incoming.length > 0 && arrivedAt < 0) {
      arrivedAt = now;
      queue = enqueue(queue, incoming);
    }
    pumpComments(lanes, queue, now, 14, () => {
      commentAt = now;
    });
    if (clapGap(queue.length, true) && now >= nextAt) {
      const pulse = clapPulse(rnd);
      nextAt = now + pulse.gapMs;
      // 実装と同じ: 縦は 17px 刻み。コメントの飛んでいるレーンの高さだけ避ける
      const pool = freeRows(rows, lanes.free(now), lanes.count);
      for (let i = 0; i < pulse.beats && pool.length > 0; i++) {
        const row = pickLane(pool, rnd);
        if (row === undefined) break;
        pool.splice(pool.indexOf(row), 1);
        held.push({ at: now, chars: clapBeat(rnd).length, row, speed: clapSpeed(rnd) });
      }
    }
  }
  return { held, commentAt, arrivedAt };
}

/**
 * 縦（34px）も横（本文の幅）も被っている組の数＝**画面で実際に重なって見える**件数。
 * 縦スロットは 17px 刻みなので、上下 1 スロット違いなら文字は必ず重なる
 */
const clapOverlaps = (held: Bullet0[], untilMs: number) => {
  const pos = (h: Bullet0, t: number) => ((t - h.at) / 1000) * h.speed; // 右端から進んだ距離
  let hits = 0;
  for (let t = 0; t <= untilMs; t += 500) {
    const alive = held.filter((h) => pos(h, t) >= 0 && pos(h, t) < STAGE_WIDTH);
    for (let i = 0; i < alive.length; i++)
      for (let j = i + 1; j < alive.length; j++) {
        const a = alive[i]!;
        const b = alive[j]!;
        if (Math.abs(a.row - b.row) * CLAP_ROW_H >= CLAP_H) continue; // 縦に離れている
        if (Math.abs(pos(a, t) - pos(b, t)) < Math.max(a.chars, b.chars) * CHAR_PX) hits++;
      }
  }
  return hits;
};

/**
 * 同じ高さで**後発が先行を追い越す**組の数。速さが一定なら 0 になる（並んだまま交差しない＝
 * 「等間隔に敷き詰めた帯」）。速さを抽選にするのはこれがあるから
 */
const clapOvertakes = (held: Bullet0[]) => {
  let n = 0;
  for (const row of new Set(held.map((h) => h.row))) {
    const bs = held.filter((h) => h.row === row).sort((x, y) => x.at - y.at);
    for (let i = 0; i < bs.length; i++)
      for (let j = i + 1; j < bs.length; j++) if (bs[j]!.speed > bs[i]!.speed) n++;
  }
  return n;
};

describe("拍手の弾幕", () => {
  test("1 本ごとの抽選: 「8」を 2〜16 個（平均 9 ≒ 指定の 888888888）", () => {
    expect(clapBeat(() => 0)).toBe("8".repeat(CLAP_MIN));
    expect(clapBeat(() => 0.999999)).toBe("8".repeat(CLAP_MAX));
    expect((CLAP_MIN + CLAP_MAX) / 2).toBe(9); // 元の指定長から平均を動かさない
  });

  test("1 脈の抽選: 同時 1〜4 本 / 間隔は右下がり（等間隔が一番機械に見える）", () => {
    expect(clapPulse(() => 0)).toEqual({ beats: CLAP_BEATS_MIN, gapMs: CLAP_GAP_MIN });
    expect(clapPulse(() => 0.999999).beats).toBe(CLAP_BEATS_MAX);
    expect(clapPulse(() => 0.999999).gapMs).toBeGreaterThan(CLAP_GAP_MAX - 1);
    // rnd=0.5 で間隔が範囲の半分より手前に来る = 連打はたいてい詰まっていて、たまにひと呼吸あむ。
    // 一様分布ならちょうど半分になり、そこが「等間隔に見える」側
    expect(clapPulse(() => 0.5).gapMs).toBeLessThan(
      CLAP_GAP_MIN + (CLAP_GAP_MAX - CLAP_GAP_MIN) / 2,
    );
  });

  test("★速さを本ごとに抽選する（速いのも遅いのもある。一定だと並んだまま交差しない）", () => {
    expect(clapSpeed(() => 0)).toBe(CLAP_FLIGHT_SPEED * CLAP_SPEED_MIN);
    expect(clapSpeed(() => 0.999999)).toBeCloseTo(CLAP_FLIGHT_SPEED * CLAP_SPEED_MAX, 3);
    expect(CLAP_SPEED_MIN).toBeLessThan(1);
    expect(CLAP_SPEED_MAX).toBeGreaterThan(1);
    // 一番遅い 8 でもコメント（200px/秒）より速い = 拍手が発言の流れに遅れない
    expect(CLAP_FLIGHT_SPEED * CLAP_SPEED_MIN).toBeGreaterThan(FLIGHT_SPEED);
  });

  test("★縦は 17px 刻み（コメントの 56px レーンよりずっと細かい。弾幕領域で 37 通り）", () => {
    expect(CLAP_ROW_H).toBe(CLAP_H / 2); // 隣り合うスロットの 8 は必ず縦に重なる
    expect(clapRows(STAGE_HEIGHT)).toBe(37);
    // ユーザーの指摘「縦の行数が少なくてランダム感がない」の本体。レーン 10 通りの 3 倍以上
    expect(clapRows(STAGE_HEIGHT)).toBeGreaterThan(laneCount(STAGE_HEIGHT) * 3);
    expect(clapRows(CLAP_H)).toBe(1); // 高さが 1 文字ぶんしかなくても 1 段は出る
    expect(clapRows(0)).toBe(1); // 高さが 0 でも割らない・0 にならない（`pickLane` が空にならない）
  });

  test("★コメントの飛んでいるレーンの高さだけ避ける（8 同士は重なってよいが、発言の上は別）", () => {
    const lanes = createLanes(laneCount(STAGE_HEIGHT));
    const total = laneCount(STAGE_HEIGHT);
    expect(freeRows(clapRows(STAGE_HEIGHT), lanes.free(0), total)).toHaveLength(
      clapRows(STAGE_HEIGHT), // 空画面なら全スロット使える
    );
    // レーン 0（0〜56px）に発言が飛んでいる → 文字が掛かる 0〜3 段は使えない。4 段目（68px）から
    lanes.occupy(0, 0, 5);
    const free = freeRows(clapRows(STAGE_HEIGHT), lanes.free(0), total);
    expect(free[0]).toBe(4);
    expect(free).not.toContain(3);
    // 全レーンが埋まっても、レーンの外（弾幕領域の最下部）は常に使える＝拍手が完全に止まらない
    for (let lane = 0; lane < total; lane++) lanes.occupy(lane, 0, 5);
    const bottom = freeRows(clapRows(STAGE_HEIGHT), lanes.free(0), total);
    expect(bottom.length).toBeGreaterThan(0);
    expect(bottom.every((row) => row * CLAP_ROW_H >= total * LANE_H)).toBe(true);
  });

  test("★空き一覧からは毎回ランダムに 1 個（最早空きを順に引くと 0→1→2… の階段に見える）", () => {
    const lanes = createLanes(10);
    lanes.occupy(0, 0, 3);
    lanes.occupy(1, 0, 3);
    const free = lanes.free(0);
    expect(free).toEqual([2, 3, 4, 5, 6, 7, 8, 9]);
    expect(pickLane(free, () => 0)).toBe(2);
    expect(pickLane(free, () => 0.5)).toBe(6);
    expect(pickLane(free, () => 0.9999)).toBe(9);
    expect(pickLane([], () => 0)).toBeUndefined(); // 満杯なら出さない（次の脈待ち）
  });

  test("★機械的でない上に密: 毎秒 12 本を下回らず、8 は**縦にも横にも重なって**いる", () => {
    const { held } = clapRun(60);
    // 変更前（レーンを予約して 1 本ずつ）は毎秒 2.6 本が天井。予約を外したので脈の速さで決まる
    expect(held.length / 60).toBeGreaterThan(12);
    expect(new Set(held.map((h) => h.chars)).size).toBeGreaterThanOrEqual(8); // 8 の個数が 8 種類以上
    expect(new Set(held.map((h) => h.row)).size).toBeGreaterThan(30); // 縦位置も 30 通り以上使っている
    const gaps = held.slice(1).map((h, i) => h.at - held[i]!.at);
    expect(Math.max(...gaps) - Math.min(...gaps)).toBeGreaterThanOrEqual(200); // 等間隔なら 0
    expect(new Set(gaps).size).toBeGreaterThanOrEqual(3); // 飛んでくる間隔が何通りもある
    expect(Math.min(...gaps)).toBe(0); // 1 脈で複数本が同時に叩かれる
    expect(clapOverlaps(held, 60_000)).toBeGreaterThan(100); // 縦にも横にも被りが日常的に起きる
    expect(clapOvertakes(held)).toBeGreaterThan(held.length); // 追い越しが日常的に（1 本に 1 回以上）
  });

  test("★速さが一定だったら交差しない（重なりが「追い越し」になるのは速さ違いのおかげ）", () => {
    const fixed = clapRun(60).held.map((h) => ({ ...h, speed: CLAP_FLIGHT_SPEED }));
    expect(clapOvertakes(fixed)).toBe(0); // 同じ速さだと並んだまま。速さを抽選にして初めて交差する
  });

  test("★拍手の最中に届いたコメントは、次の tick でそのまま出る（拍手はレーンを予約しない）", () => {
    // 拍手を queue に積む／レーンを予約する実装だと、コメントは最大 QUEUE_MAX 本ぶん（毎秒 1.9 件で
    // ≈26 分）後ろに並んで「書き込んでも映らない画面」になる。→ どちらも通さない
    const { held, commentAt, arrivedAt } = clapRun(20, (now) => (now === 5_000 ? [item(1)] : []));
    expect(held.length).toBeGreaterThan(0); // 拍手が飛び交っている最中に届いた
    expect(commentAt - arrivedAt).toBe(0);
    expect(clapGap(1, true)).toBe(false); // 並んでいるあいだ拍手は休む
  });

  test("拍手をやめると新規出演が止まる（飛んでいる 8 は出し切る）", () => {
    expect(clapGap(0, true)).toBe(true);
    expect(clapGap(0, false)).toBe(false); // 離した瞬間
    expect(clapGap(QUEUE_MAX, true)).toBe(false);
  });
});
