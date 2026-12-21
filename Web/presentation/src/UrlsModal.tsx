import { useEffect, useRef, useState } from "react";
import type { Urls } from "./shared";
import { api, sseUrl } from "./api";

/**
 * 司会が URL を配るモーダル（P10）。当日やるのは **QR を撮らせる / 上映を開く / 誰かにリンクを渡す**
 * の 3 つだけ。ターミナルログのトークン 22 文字を目視コピペさせるのが打ち間違いと漏洩の元だったので、
 * 認可を通った応答（`/api/h/urls`）から持ってこさせている。**バンドル内のトークンは 0 件のまま**。
 *
 * 閉じ方は 閉じるボタン / 背景クリック / Esc の 3 つ。Esc は `<dialog>` の native が閉じるだけ
 * （Host の「Esc = 上映やめる」はモーダル開画中 handle しない。Host.tsx の keydown 参照）
 *
 * **base ⇄ 127.0.0.1 トグル（P18）**: 上映と司会はサーバと同じ Mac で開く画面なので、コピーと
 * 画面共有が効く `http://127.0.0.1:<port>` 版をその場で出したい（base が ts.net だと外部公開の URL しか
 * 無く、探すとターミナルログに戻る）。ポートは `urls.local` を使う ＝ **funnel 経由で開いたとき
 * `location.port` が空でも正しい**。**QR は base 固定**（会場に配るのは QR の方なので触らない）
 */
export function UrlsModal({ token, onClose }: { token?: string; onClose: () => void }) {
  const [urls, setUrls] = useState<Urls | null>(null);
  const [error, setError] = useState("");
  const [big, setBig] = useState(false); // QR を拡大している（休憩中に後方から撮り直す用途）
  const [local, setLocal] = useState(false); // URL を 127.0.0.1 で表示する（QR は base のまま）
  const ref = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    ref.current?.showModal(); // role=dialog とフォーカス trap を自前で書かない
    void (async () => {
      const res = await api<Urls>("/api/h/urls", token);
      if (res.ok) setUrls(res.data);
      else setError(res.status === 404 ? "このページはありません。URL を開き直してください" : res.error);
    })();
  }, [token]);

  const close = () => ref.current?.close();

  /** 表示・コピーする URL。トグルで接頭辞だけ差し替える（パス＝トークンは両方で同じ） */
  const at = (url: string) => (urls && local ? withOrigin(url, urls.local) : url);

  return (
    <dialog
      ref={ref}
      className="urls"
      aria-label="URL と QR"
      onClose={onClose} /* Esc（cancel → close）もここを通る。親の状態を必ず戻す */
      onClick={(e) => {
        if (e.target === ref.current) close(); // ::backdrop を押したときは target が dialog 自身
      }}
    >
      <div className="urls-head">
        <h2>URL / QR</h2>
        <span className="spacer" />
        <button className="btn mini" onClick={() => setLocal(!local)}>
          {local ? "base で表示" : "127.0.0.1 で表示"}
        </button>
        <button className="btn" onClick={close}>
          閉じる <kbd>Esc</kbd>
        </button>
      </div>

      {error && <p className="urls-err">{error}</p>}
      {!urls && !error && <p className="urls-note">読み込み中…</p>}

      {local && urls && (
        <p className="urls-note">
          <code>{urls.local}</code> で表示しています（この Mac で開く用。コピーと画面共有が効くのは
          https か localhost の方）。<strong>会場に渡すのは QR の base</strong> で、この URL を配っても
          他人は開けません
        </p>
      )}

      {urls && (
        <>
          <UrlRow label="参加者" hint="★QR はこれ・会場に渡す" url={at(urls.participant)} canOpen />

          <div className="urls-qr">
            <img
              src={sseUrl("/api/h/qr.svg", token)} /* `<img>` はヘッダを付けられない（サーバはここだけ `?t=` を認める） */
              alt="参加者 URL の QR コード"
              className={big ? "qr-img huge" : "qr-img"}
            />
            <div className="urls-qr-acts">
              <button className="btn mini" onClick={() => setBig(!big)}>
                {big ? "QR を戻す" : "QR を拡大"}
              </button>
              {/* トグルで QR も 127.0.0.1 化したと誤解される（QR はサーバが base から生成しているので不変）。
                  会場に配るのはこの QR なので、 base 固定だと先に書く */}
              <p className="urls-note">QR は base 固定{local && "（トグルでも変わりません）"}</p>
              {big && <p className="urls-note">プロジェクタに映さなくても、この窓ごと後ろに向ければ撮れます</p>}
            </div>
          </div>

          <UrlRow label="上映" hint="この Mac で開く（プロジェクタ）" url={at(urls.display)} canOpen />

          {/* マイク（P22 字幕）。話し手の近くで開く画面なのでコピー元が要る（この Mac は localhost、
              スマホは Tailscale https。LAN IP の http ではマイクが開かないので 127.0.0.1 トグルが効く） */}
          <UrlRow
            label="マイク（字幕）"
            hint="この Mac か Tailscale https で（マイクは https か localhost のみ）"
            url={at(urls.mic)}
            canOpen
          />

          {/* 画面共有は同じ Mac の 2 タブ（localhost ⇄ localhost）で繋がる。LAN IP や名前付き
              ホストを跨ぐと ICE が張れない（spike 実測）。探さないように先に書く。
              ポートは `local` をそのまま使う（funnel 経由だと location.port は空になる） */}
          <p className="urls-note">
            画面共有を使うなら、上映も司会も <code>{urls.local}/…</code> で開いてください
            （同じ Mac の 2 タブで映像が繋がります。スマホや別マシンへの共有はありません）
          </p>

          {/* 司会 URL は既定マスキング。画面共有やプロジェクタに映るのが最悪の事故なので「映らない」を既定にする */}
          <UrlRow label="司会（この画面）" hint="★他人に見せない" url={at(urls.host)} maskable />

          <p className="urls-note">
            base: {urls.base}（QR に載る URL。`.env` の `PUBLIC_BASE_URL` で変えられる）
          </p>
          {!window.isSecureContext && (
            <p className="urls-warn">
              この画面は http（localhost 以外）で開いています。ブラウザは https か localhost の画面でしか
              コピーと画面共有を許可しません（ボタンが黙って効かないことがあります）。司会はこの Mac なので{" "}
              <code>{urls.local}/h/…</code> を開いてください。
            </p>
          )}
        </>
      )}
    </dialog>
  );
}

/**
 * base ⇄ 127.0.0.1 の組み替え。**パス（＝トークン）は両方で同じ**なので接頭辞だけ換える。
 * 第 2 引数は funnel 経由で開いたときの `location`（ポートが空）には落ちない ――
 * 127.0.0.1 のポートは `/api/h/urls` の `local` が唯一の正確な由来
 */
function withOrigin(url: string, origin: string): string {
  return origin + new URL(url, location.href).pathname;
}

/** 1 行 = ラベル + 全文選択できる URL + 操作。URL は折り返して見せる（打ち間違いを防ぐ） */
function UrlRow({
  label,
  hint,
  url,
  canOpen = false,
  maskable = false,
}: {
  label: string;
  hint?: string;
  url: string;
  canOpen?: boolean;
  /** 既定マスキング（司会 URL）。[表示] で全文。コピーはマスキング中でも実値が渡る */
  maskable?: boolean;
}) {
  const ta = useRef<HTMLTextAreaElement>(null);
  const [msg, setMsg] = useState("");
  const [shown, setShown] = useState(!maskable);

  async function doCopy(): Promise<void> {
    const ok = await copyText(url, ta.current);
    if (!ok) setShown(true); // マスクしたままだと長押しでコピーする実値が残らない
    setMsg(ok ? "コピー ✓" : "長押しでコピー");
    setTimeout(() => setMsg(""), 2000);
  }

  return (
    <div className="url-row">
      <p className="url-label">
        {label}
        {hint && <span className="url-hint">{hint}</span>}
      </p>
      <textarea
        ref={ta}
        className="url-text"
        readOnly
        rows={2}
        value={shown ? url : mask(url)}
        onFocus={(e) => e.currentTarget.select()} /* 触った時点で全文選ばれていれば長押しコピーが速い */
      />
      <div className="url-acts">
        {maskable && (
          <button className="btn mini" onClick={() => setShown(!shown)}>
            {shown ? "隠す" : "表示"}
          </button>
        )}
        <button className="btn" onClick={() => void doCopy()}>
          {msg || "コピー"}
        </button>
        {canOpen && (
          <button className="btn" onClick={() => window.open(url, "_blank", "noopener")}>
            開く
          </button>
        )}
      </div>
    </div>
  );
}

/** トークンの末尾だけ残す。base と `/h/` はpublicな情報なので出してもいい */
function mask(url: string): string {
  const cut = url.lastIndexOf("/");
  const token = url.slice(cut + 1);
  return `${url.slice(0, cut + 1)}${"・".repeat(6)}${token.slice(-3)}`;
}

/**
 * コピー。**`navigator.clipboard` は secure context にしか存在しない**（`http://192.168.x.x` では
 * `undefined`）。司会を localhost で開けばあるが、それを運用で守らせるのは無理なので 3 段構え。
 *
 * 注意: `await navigator.clipboard?.writeText()` と書くと clipboard が無いときは
 * `await undefined` で **成功扱いになってしまう**（ボタンが「コピー ✓」と嘘を言う）。
 * なので存在をチェックしてから叩く。
 */
async function copyText(text: string, ta: HTMLTextAreaElement | null): Promise<boolean> {
  if (navigator.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch {
      /* フォーカス要求や権限で落ちることがある。次の経路へ */
    }
  }
  if (!ta) return false;
  try {
    ta.focus();
    ta.select();
    return document.execCommand("copy"); // http でも効く（非推奨だが、これに代わる汎用 API が無い）
  } catch {
    return false; // 選んだ状態は残るので、そのまま長押しでコピーもらえる
  }
}
