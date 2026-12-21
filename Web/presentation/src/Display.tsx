import { useCallback, useEffect, useRef, useState } from "react";
import {
  DEFAULT_THEME,
  DEFAULT_IDLE_NOTE,
  EVT,
  ONAIR_LABEL,
  applySharedFrame,
  offShare,
  type DisplayState,
  type Item,
  type Share,
  type SubtitleFrame,
} from "./shared";
import { post, sseUrl } from "./api";
import { createDanmaku, type Danmaku } from "./danmaku";
import { subscribe } from "./sse";
import { openShare, sendSignal, type ShareSession, type Signal } from "./share";
import { paintTheme } from "./theme";

const EMPTY: DisplayState = {
  seq: 0,
  onair: { kind: null, id: null, title: null, detail: null },
  control: { paused: false, clap: false, subtitles: true },
  share: offShare(),
  theme: DEFAULT_THEME,
  idleNote: DEFAULT_IDLE_NOTE,
};

/** 映像がこれだけ進まなければ「止まった」と見る（司会タブが落ちたときの見張り） */
const STALL_CHECK_MS = 2000;
const STALL_LIMIT = 3;

/**
 * 字幕の見張り（P22）。マイクタブがクラッシュすると消去指示も飛んでこない。
 * この時間だけ字幕が更新されなかったら、映っている字幕を黙って消す（幽霊字幕を残さない）
 */
const SUBTITLE_HOLD_MS = 60_000;

export function Display({ token }: { token?: string }) {
  const [state, setState] = useState<DisplayState>(EMPTY);
  const [up, setUp] = useState(false);
  const [stalled, setStalled] = useState(false);
  /** 字幕（P22）。`finals` は確定済みの直近 2 行、`interim` は書きかけ。サーバは持たない上映ローカル状態 */
  const [subs, setSubs] = useState<{ finals: string[]; interim: string }>({ finals: [], interim: "" });
  const subSeen = useRef(0);
  const stageRef = useRef<HTMLDivElement>(null);
  const danmaku = useRef<Danmaku | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const peer = useRef<ShareSession | null>(null);
  const reported = useRef(false);
  const stalledRef = useRef(false);
  /**
   * 受け取った映像。**`ontrack` は `<video>` が描画される前にも来る**（司会の offer が
   * 共有状態の render より先着する）ので、まずここに置いて要素が現れたら貼り付ける。
   * これを忘れると接続は成功しているのに黒枠のまま（= 「映像が出ない」）
   */
  const streamRef = useRef<MediaStream | null>(null);

  const attach = useCallback(() => {
    const v = videoRef.current;
    if (!v || !streamRef.current) return;
    if (v.srcObject !== streamRef.current) v.srcObject = streamRef.current;
    v.play().catch(() => {}); // autoPlay に任せるが、後から要素ができたときの念押し（黙って止まる）
  }, []);

  // ref として使う。共有 overlay は `share.state !== "off"` のときだけ描画されるので、
  // 要素ができた瞬間に待つ映像を貼る必要がある
  const setVideo = useCallback(
    (node: HTMLVideoElement | null) => {
      videoRef.current = node;
      attach();
    },
    [attach],
  );

  useEffect(() => {
    if (!stageRef.current) return;
    const dm = createDanmaku(stageRef.current);
    danmaku.current = dm;
    return () => dm.destroy();
  }, []);

  // 共有の受け手。**司会が選び直したら前の映像は捨てる**（plan §2.4 の順番崩れ）
  function dropShare(): void {
    peer.current?.close();
    peer.current = null;
    reported.current = false;
    stalledRef.current = false;
    setStalled(false);
    streamRef.current = null;
    if (videoRef.current) videoRef.current.srcObject = null;
  }

  /** 司会に signal を返す 1 本道（`onSignal` / ICE 死の再要求 / リロード後の `ready` で同じ宛先） */
  const tellHost = (msg: Signal) => sendSignal("/api/d/share/signal", token, "host", msg);

  function ensurePeer(): ShareSession {
    return (peer.current ??= openShare({
      onSignal: tellHost,
      onRemote: (stream) => {
        streamRef.current = stream;
        attach();
      },
      // ICE が死んだら「offer をくれ」と求める。司会タブが生きていればこれで映像が戻る
      onIce: (ice) => {
        if (ice === "failed") tellHost({ type: "ready" });
      },
    }));
  }

  const report = (to: "live" | "error") => void post("/api/d/share/report", { state: to }, token);

  useEffect(
    () =>
      subscribe(
        "/api/d/events",
        {
          onStatus: setUp,
          onEvent: (name, data) => {
            if (name === EVT.item) {
              danmaku.current?.push([data as Item]);
            } else if (name === EVT.subtitle) {
              // 字幕（P22）。速報（relay）なので再接続再生で古いのが流れてこない。`text: ""` は消去指示。
              // snapshot に載らない = 上映 F5 では帯が空になるが、次のセグメントで埋まる（それで足りる）
              const m = data as SubtitleFrame;
              subSeen.current = Date.now();
              if (!m.text) setSubs({ finals: [], interim: "" });
              else if (m.final) setSubs((p) => ({ finals: [...p.finals, m.text].slice(-2), interim: "" }));
              else setSubs((p) => ({ ...p, interim: m.text }));
            } else if (name === EVT.hide) {
              danmaku.current?.hide((data as { id: string }).id);
            } else if (name === EVT.clear) {
              danmaku.current?.clear();
            } else if (
              name === EVT.share ||
              name === EVT.control ||
              name === EVT.onair ||
              name === EVT.theme ||
              name === EVT.idleNote
            ) {
              setState((prev) => applySharedFrame(prev, name, data));
              // off になったら受ける準備も捨てる。error で閉じないのは、直る場合にそのまま繋がれるため
              if (name === EVT.share && (data as Share).state === "off") dropShare();
            } else if (name === EVT.snapshot) {
              const snap = data as DisplayState;
              setState({ ...EMPTY, ...snap });
              // この画面はリロードされたばかりで PC を持っていない。共有中なら「offer をくれ」と
              // 求める — 司会が生きていればこれで映像が勝手に戻る（司会側と違いジェスチャが要らない）
              if ((snap.share.state === "live" || snap.share.state === "connecting") && !peer.current)
                tellHost({ type: "ready" });
            } else if (name === EVT.signal) {
              const msg = data as Signal & { from?: string };
              if (msg.from !== "host") return;
              if (msg.type === "offer") reported.current = false;
              void ensurePeer().handle(msg);
            }
            // EVT.topics は配信されてこない（議題一覧は `onair.toc` で受け取る。`doc/plan-toc.md`）
          },
        },
        token ? { t: token } : undefined,
      ),
    [token],
  );

  // control が変わったら弾幕にも伝える（React の state ではなく弾幕側が停止の真実を持つ）
  useEffect(() => {
    danmaku.current?.setPaused(state.control.paused);
  }, [state.control.paused]);

  // 拍手（P12）。「8」の列（個数・間隔・レーンを毎回抽選）は**ここで合成する** — サーバは
  // `clap` の 1 bit しか流さない（export の議事録に 8 が並ばない／ring 300 が拍手で埋まらない）。
  // 司会タブがクラッシュしてもサーバの lease（4 秒）が false にするので、ここでは止まりきる
  useEffect(() => {
    danmaku.current?.setClap(state.control.clap);
  }, [state.control.clap]);

  // 字幕の ON/OFF（P22）。司会がとめると `control` で同じフレームが来る。帯を隠すだけでなく
  // ローカルの文字も消す（消さないと再開したときに「とめる前の文」が一瞬フラッシュする）
  useEffect(() => {
    if (!state.control.subtitles) setSubs({ finals: [], interim: "" });
  }, [state.control.subtitles]);

  // 字幕（P22）の見張り。マイクタブがクラッシュすると消去指示も飛んでこない。
  // 更新が止まって SUBTITLE_HOLD_MS 経ったら映っている帯を黙って消す（`clapStale` の上映版）
  useEffect(() => {
    const timer = setInterval(() => {
      if (!subSeen.current || Date.now() - subSeen.current <= SUBTITLE_HOLD_MS) return;
      subSeen.current = 0;
      setSubs({ finals: [], interim: "" });
    }, 5_000);
    return () => clearInterval(timer);
  }, []);

  // 背景（P20）。司会画面のトグルがサーバに書いた 1 個を、この画面も同じフレームで追う。
  // 上映側にトグルも `?light` も作らない — 変える場所が 2 箇所あると必ずズレる（`doc/plan-theme.md`）
  useEffect(() => {
    paintTheme(state.theme);
  }, [state.theme]);

  /**
   * `idle` の三項を跨ぐと TS が `state.onair.kind` を絞れないので手前に置く（Host は直接見ている）。
   * **見張り時計より上で宣言する**（`tocOn` を effect の deps に読むため）
   */
  const kind = state.onair.kind;
  const idle = kind === null;
  /** 目次を上映中（P19）。プリミティブな値のほうを deps に使う — 配列だと弾幕 1 件ごとに見張り時計が死ぬ */
  const tocOn = kind === "toc";
  /** 目次を上映中だけ中身が入る。追加・削除はサーバが `onair` を打ち直すのでそのまま従う */
  const toc = tocOn ? (state.onair.toc ?? []) : null;

  // 司会タブが閉じられると track ended も signal も来ない。**映像が進まない／1 フレームも来ない**なら止まったと見る。
  // live のまま見張るのは、上映がリロードされたときに誰からも何も来ないまま黒枠が残り続けるから
  // （error のまま見張り続けるのは、司会が生き返って同じ接続が復活したら live に戻したいから）
  useEffect(() => {
    // 目次中は `<video>` を描画しないので「映像が進まない」が正しい状態。見張って error を報告しない
    if (tocOn) return;
    if (state.share.state !== "live" && state.share.state !== "error") return;
    let last = -1;
    let stuck = 0;
    const timer = setInterval(() => {
      const v = videoRef.current;
      const flowing = !!v && v.videoWidth > 0 && v.currentTime !== last;
      if (flowing) {
        stuck = 0;
        if (stalledRef.current) {
          stalledRef.current = false;
          setStalled(false);
          report("live"); // 止まったものが動き出した
        }
      } else if (!stalledRef.current && ++stuck >= STALL_LIMIT) {
        stalledRef.current = true;
        setStalled(true);
        report("error");
      }
      last = v?.currentTime ?? -1;
    }, STALL_CHECK_MS);
    return () => clearInterval(timer);
  }, [state.share.state, tocOn]);

  useEffect(() => () => peer.current?.close(), []);

  const qr = `/api/d/qr.svg${token ? `?t=${encodeURIComponent(token)}` : ""}`;
  const share = state.share;
  /**
   * 共有が始まったら（connecting から）レイアウトを「映像が主役」に組み替える。
   * **目次を上映中は共有レイヤーを出さない**（帯を目次に使う）。受ける `peer` と `streamRef` は
   * 生かしたまま — 目次をやめれば `<video>` がまた現れて、初回と同じ経路で映像が貼られる
   */
  const sharing = share.state !== "off" && !tocOn;

  return (
    <div
      className={`screen ${idle ? "idle-screen" : ""} ${sharing ? "sharing" : ""} ${
        tocOn ? "toc-screen" : ""
      }`}
    >
      <section className="onair">
        {idle ? (
          <div className="idle">
            <img className="qr huge" src={qr} alt="参加用 QR コード" />
            <p className="idle-note">{state.idleNote}</p>
          </div>
        ) : (
          <>
            <p className={`badge ${kind}`}>{ONAIR_LABEL[kind]}</p>
            {toc === null ? (
              <>
                <h1 className={`onair-title ${kind}`}>{state.onair.title ?? ""}</h1>
                {state.onair.detail ? <p className="onair-detail">{state.onair.detail}</p> : null}
              </>
            ) : toc.length === 0 ? (
              <p className="onair-detail">議題はまだ登録されていません</p>
            ) : (
              <ol className="onair-toc">
                {/* 番号は `list-style` に振らせる（文字列に "1." を焼かない）。行は追加順そのまま */}
                {toc.map((title, i) => (
                  <li key={i}>{title}</li>
                ))}
              </ol>
            )}
            <img className="qr" src={qr} alt="参加用 QR コード" />
          </>
        )}
      </section>

      <section className="danmaku-area">
        {/* 共有レイヤー。弾幕レイヤーが z-index で上なので、共有が映ってもコメントは上を流れ
            続ける。grid の比率は共有中だけ組み替えるが、レーンは読み込み時に決まったまま
            組み直らない（`.screen.sharing` と `kb-host-screen.md` §10 ⑥） */}
        {sharing ? (
          <div className={`share-layer ${share.state}`}>
            <video
              ref={setVideo}
              className="share-video"
              autoPlay
              playsInline
              muted
              onPlaying={() => {
                if (!reported.current && videoRef.current?.videoWidth) {
                  reported.current = true;
                  setStalled(false);
                  report("live"); // ★初フレームが出たときだけ live（黒枠で嘘を見せない）
                }
              }}
            />
            {/* live のあいだ文字を出さない（「共有中: 〇〇」は客席に不要とユーザー判断）。
                接続中と止まったときだけ — 黒枠とフリーズの区別は客席にはつかないから */}
            {share.state !== "live" ? (
              <p className="share-caption">
                {share.state === "connecting"
                  ? "接続中…"
                  : stalled
                    ? "映像が止まりました（司会タブを確認して）"
                    : "共有が切れました（司会タブを確認して）"}
              </p>
            ) : null}
          </div>
        ) : null}
        <div ref={stageRef} className="danmaku-stage" />
        {/* 字幕帯（P22）。下部固定・不透明背景で弾幕を隠す（`share-caption` の手本の絶対配置なので
            grid 4 変種を組み替えない。弾幕レーンは読み込み時高さのまま無傷）。`doc/plan-subtitles.md` */}
        {state.control.subtitles && (subs.finals.length > 0 || subs.interim) ? (
          <div className="subtitle-band" aria-live="off">
            <p className="subtitle-final">{subs.finals.join(" ")}</p>
            {subs.interim ? <p className="subtitle-interim">{subs.interim}</p> : null}
          </div>
        ) : null}
      </section>

      <footer className="status" aria-live="polite">
        <span className={up ? "dot up" : "dot down"} aria-hidden />
        {up ? "" : "再接続中…"}
        {state.control.paused ? " ⏸ 弾幕を止めています" : ""}
      </footer>
    </div>
  );
}
