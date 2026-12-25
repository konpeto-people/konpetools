import { post } from "./api";

/**
 * 画面共有のシグナリング（P11）。**映像はここを通らない** — WebRTC で司会と上映を直結し、
 * ここが運ぶのは SDP と candidate だけ（plan-screen-share §2.1）。
 *
 * plan §2.4 の手順どおり **司会 = offerer / 上映 = recvonly**。
 * 上映側を recvonly にするのは「sendrecv に寄ると accept で映像が止まる（Safari）」事故を
 * 最初から踏まないため。spike で一度片方だけ映像が来る形を踏んでいる
 */

/** plan §5 の帯域上限。localhost 相手でもエンコード負荷を下げる（上映は同じ Mac で弾幕も描画する） */
const MAX_BITRATE = 2_500_000;
const QUEUE_MAX = 50;

export type Signal = { type: string; sdp?: string; candidate?: unknown };

export type ShareSession = {
  /** 相手から届いた signal をさばく（offer / answer / ice / ready） */
  handle: (msg: Signal) => Promise<void>;
  /** offer を作り直す。上映がリロードしたとき・ICE が死んだときの自癒経路 */
  renegotiate: () => void;
  close: () => void;
};

/**
 * 相手へ signal を 1 個投げる。失敗しても何もしない —
 * ICE は自分で次の candidate を出すし、待受け（watchdog）が finally で error にする
 */
export const sendSignal = (
  path: string,
  token: string | undefined,
  to: "host" | "display",
  msg: Signal,
): void => {
  void post(path, { to, ...msg }, token);
};

/** 共有の handshake は画面に出さない。詰まったときのために console だけに残す（`[share]` で絞れる） */
const log = (...parts: unknown[]): void => console.info("[share]", ...parts);

export function openShare(o: {
  /** 司会だけ渡す（この track を送る）。上映は渡さない */
  local?: MediaStream;
  onSignal: (msg: Signal) => void;
  /** 上映だけ呼ばれる */
  onRemote?: (stream: MediaStream) => void;
  onIce: (state: string) => void;
}): ShareSession {
  let pc = build();
  let closed = false;
  let remoteSet = false;
  // remoteDescription 前に届いた candidate。出さないと ICE が永遠に張れない（plan §2.4）
  const queue: unknown[] = [];

  function build(): RTCPeerConnection {
    // iceServers なし。**司会と上映は同じ Mac で開く運用**なので host candidate で足りる
    // （spike 実測: LAN IP 越し・ブラウザ違いだと mDNS が解れず ICE が通らなかった）
    const p = new RTCPeerConnection({ iceServers: [] });
    let sender: RTCRtpSender | null = null;
    let capped = false;
    p.onicecandidate = (e) => {
      if (e.candidate) o.onSignal({ type: "ice", candidate: e.candidate.toJSON?.() ?? e.candidate });
    };
    p.onconnectionstatechange = () => {
      log("connectionState =", p.connectionState);
      // 上限は**繋がってから**掛ける。交渉前に setParameters だと encodings が空で落ちるブラウザがある
      if (sender && !capped && p.connectionState === "connected") {
        capped = true;
        capBitrate(sender).catch(() => {}); // 対応していなければ素で流す
      }
      o.onIce(p.connectionState);
    };
    if (o.local) {
      const track = o.local.getVideoTracks()[0];
      if (track) {
        track.contentHint = "detail"; // 資料・文字共有寄り（plan §2.2）
        sender = p.addTrack(track, o.local);
      }
      p.onnegotiationneeded = () => void negotiate(false);
    } else {
      p.addTransceiver("video", { direction: "recvonly" });
      p.ontrack = (e) => {
        log("ontrack: kind =", e.track.kind);
        o.onRemote?.(e.streams[0] ?? new MediaStream([e.track]));
      };
    }
    return p;
  }

  /** 2.5Mbps cap（plan §5）。同じ Mac でもエンコード負荷を下げる — 上映は弾幕も描画する */
  async function capBitrate(s: RTCRtpSender): Promise<void> {
    const params = s.getParameters();
    const first = (params.encodings?.[0] ?? {}) as RTCRtpEncodingParameters;
    await s.setParameters({ ...params, encodings: [{ ...first, maxBitrate: MAX_BITRATE }] });
  }

  async function negotiate(restart: boolean): Promise<void> {
    try {
      // iceRestart: 相手が差し替わったときに新しい candidate を出させる。
      // これを忘れると送信側が candidate を再生成せず、受け手だけが待って詰む
      const desc = await pc.createOffer(restart ? { iceRestart: true } : undefined);
      await pc.setLocalDescription(desc);
      const local = pc.localDescription;
      if (local) o.onSignal({ type: local.type, sdp: local.sdp });
      log("offer を送った", restart ? "(iceRestart)" : "");
    } catch (e) {
      log("交渉に失敗", e);
      o.onIce("negotiate-failed");
    }
  }

  async function drain(): Promise<void> {
    const queued = queue.splice(0);
    if (queued.length) log("ためていた candidate を流す", queued.length, "個");
    for (const candidate of queued) {
      await pc.addIceCandidate(candidate as RTCIceCandidateInit).catch(() => {});
    }
  }

  async function handle(msg: Signal): Promise<void> {
    if (closed) return;
    try {
      if (msg.type === "offer") {
        // 司会がリロードして新しい offer を投げてきた → 古い PC は捨てて受け直す（映像が復活する唯一の道）
        if (remoteSet) {
          pc.close();
          pc = build();
          remoteSet = false;
          queue.length = 0;
          log("offer 差し替え → PC を作り直した");
        }
        await pc.setRemoteDescription({ type: "offer", sdp: msg.sdp ?? "" });
        remoteSet = true;
        await drain();
        await pc.setLocalDescription(await pc.createAnswer());
        const local = pc.localDescription;
        if (local) o.onSignal({ type: "answer", sdp: local.sdp });
        log("offer を受けて answer を返した");
      } else if (msg.type === "answer") {
        await pc.setRemoteDescription({ type: "answer", sdp: msg.sdp ?? "" });
        remoteSet = true;
        await drain();
        log("answer を受けた（ここから ICE）");
      } else if (msg.type === "ice") {
        if (!remoteSet || !msg.candidate) {
          if (msg.candidate && queue.length < QUEUE_MAX) queue.push(msg.candidate);
          return;
        }
        await pc.addIceCandidate(msg.candidate as RTCIceCandidateInit).catch(() => {});
      } else if (msg.type === "ready") {
        // 上映が（再）読み込みされた合図。待っていたのはこの画面なので offer を投げ直す
        log("上映の ready → offer を投げ直す");
        renegotiate();
      }
    } catch (e) {
      // 相手が作っている最中など。ICE は勝手に立て直すのでここは黙る（plan §2.4: 順番崩れ）
      log("signal を処理出来なかった", msg.type, e);
      o.onIce("signal-error");
    }
  }

  function renegotiate(): void {
    if (!closed) void negotiate(true);
  }

  return {
    handle,
    renegotiate,
    close: () => {
      closed = true;
      queue.length = 0;
      pc.close();
    },
  };
}
