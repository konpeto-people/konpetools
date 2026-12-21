import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { Display } from "./Display";
import { Host } from "./Host";
import { Mic } from "./Mic";
import { Pad } from "./Pad";
import { watchSystemTheme } from "./theme";
import "./styles.css";

/**
 * 4 画面を 1 アプリの 4 ルートにしている。
 *   /p/<トークン>  参加者（トークンは URL に残る。低権限なので許容）
 *   /d/<トークン>  上映 → サーバが Cookie に昇格して /d へ転送する
 *   /h/<トークン>  司会 → 同上（/h）
 *   /m/<トークン>  マイク（P22 字幕）→ 参加者と同じくトークンのまま。https か localhost でしか開けない
 * 開発中は vite 経由だと Set-Cookie を通せないので、トークンが URL に残ったままでも動く。
 */
const match = /^\/(p|d|h|m)(?:\/([^/]+))?\/?$/.exec(location.pathname);
const token = match?.[2] ? decodeURIComponent(match[2]) : undefined;

/**
 * 背景の初期値。**参加者はこの端末のライト／ダーク**（`theme.ts`）。司会と上映はここでは呼ばない —
 * 背景はサーバの state が真実なので、snapshot を受け取った画面が塗る（`Host.tsx` / `Display.tsx`）。
 * React の描画より前に呼ぶ（OS がライトのスマホに暗い 1 フレームも見せない）
 */
if (match?.[1] === "p") watchSystemTheme();

function View() {
  switch (match?.[1]) {
    case "p":
      return token ? <Pad token={token} /> : <NoPage />;
    case "d":
      return <Display token={token} />;
    case "h":
      return <Host token={token} />;
    case "m":
      return token ? <Mic token={token} /> : <NoPage />;
    default:
      return <NoPage />; // トップにも導線を作らない
  }
}

/** 不一致と同じ応答を返す（情報は Nothing） */
function NoPage() {
  return <p className="no-page">このページはありません</p>;
}

const root = document.getElementById("root");
if (root) createRoot(root).render(<StrictMode><View /></StrictMode>);
