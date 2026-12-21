# 計画: LT-System 移植 フェーズ A — リポジトリ同居（D-16）

方針判断（submodule 不採用・ソース移植・成果物コミット）は `doc/DESIGN.md` D-16。
**本フェーズはアプリの動作を増やさない**（サーバ実装なし）。狙いは Swift サーバ実装の
足場をリポジトリ内に用意すること。メニュー「プレゼンツール起動」トグルと設定タブは
**次の計画（サーバ側）** に移す — バックエンドの Swift 構成は別途詰めるため、
その計画が固まってから一緒に作る。

## 移植するもの / 墓地に置くもの（D-16 の実装分担）

| LT-System の資産 | 扱い |
|---|---|
| `apps/web`（React 13 ファイル） | **移植** → `Web/presentation/` |
| `packages/shared`（API 契約の型） | フロント開発用に `Web/presentation/` 内へ取り込み（workspace 依存を解消）。Swift 側 Codable 型への書き直しはサーバ計画で |
| `apps/server`（TS サーバ 7 ファイル） | **移植しない**。Swift 再実装の対象。状態機械・SSE funnel・URL トークン設計は仕様書として参照。**サーバ側の新仕様は `doc/plan-swift-menubar.md`（P23）が正**（LT-System 側に残す） |
| `scripts/check-api.sh` 等のブラックボックス検査 | **移植** → `scripts/lt-check/`。curl + ログのトークンパースで実装非依存なので、Swift サーバの受け入れ検査にそのまま転用する |
| `doc/kb-*.md` の知見 | **知見のみ移植** → `doc/kb-presentation.md` に集約（LT-System はアーカイブでも知見は生きる） |
| spike / plan-* / `build-bin.ts` | LT-System に残す（単一バイナリ配布は Swift 版 1 本に寄せる前提で不要） |

## 手順

### 1. フロントソース → `Web/presentation/`

- `apps/web` の `src/`・`index.html`・`vite.config.ts`・`package.json` をコピー
- `@lt-system/shared`（workspace 依存）をローカル相対に取り込む
  （`src/shared.ts` 等。`workspace:*` 参照を消して単独ディレクトリで build 通す）
- 検証: `Web/presentation` で `bun install && bun run build` が緑
  （bun は**この作業のときだけ**触る開発ツール。`scripts/build.sh`・Xcode は bun を知らない）

### 2. 成果物のコミットとバンドル同梱

- `STABLE_ASSET_NAMES=1` でビルドした 3 個（`index.html` / `assets/index.js` / `assets/index.css`）を
  `Resources/PresentationWeb/` にコピーして**コミット**（ハッシュ名は diff ノイズになるので使わない）
- 対応元 LT-System コミットの SHA を `Resources/PresentationWeb/SOURCE.txt` に記録
  （「今の成果物はどれ」を常に追えるようにする。同期のたびに更新）
- pbxproj: **Resources build phase は現状空**（初のリソース配線）。`PresentationWeb` を
  フォルダ構造のまま `Contents/Resources/` に移す（folder reference `lastKnownFileType = folder`
  か同期グループ。採用形は kb-xcodeproj に追記）
- `.gitignore` に `Web/presentation/node_modules`・`Web/presentation/dist` を追加
  （コミットするのは `Resources/PresentationWeb/` の 3 個だけ）

### 3. ブラックボックス検査 → `scripts/lt-check/`

- `check-api.sh`（+ 必要なら `check-start.ts`）をコピー。ヘッダの起動手順コメントを
  「当面は LT-System の bun サーバ、Swift サーバ実装後はそちらを向く」に更新
- 本フェーズの検証は bun サーバ（`../LT-System`）に対して流し、検査器の移植が正しいことを示す

### 4. 知見の移管

- LT-System `doc/kb-auth-url-token.md` / `kb-architecture-decisions.md` / `kb-start-script.md`（§9.3 内蔵実測）/
  `kb-danmaku-lanes.md` / `kb-host-screen.md` / `kb-tailscale-funnel.md` のうち Swift 実装に効くものを
  `doc/kb-presentation.md` に集約（長くなればトピック分割。PROGRESS の関連ドキュメントに登記）

## 完了条件

- [x] `Web/presentation` で `bun run build` 緑（STABLE_ASSET_NAMES で 3 個・名前固定）
- [x] build-check 緑。成果物 .app の `Contents/Resources/PresentationWeb/` に 3 個が構造付きで入ることを確認（folder reference で配線）
- [x] `swift test --package-path Core` 緑（本フェーズは Core 変更なし。回帰確認）
- [x] `scripts/lt-check/check-api.sh` が bun サーバに向けて流れて通る（検査器移植の検証: pass=176 fail=0。`check-start.ts` も pass=50 skip=1 fail=0）
- [x] `doc/kb-presentation.md` 作成 + PROGRESS 登記
- [x] ✅ はユーザー実機確認 OK を受けてから（progress-flow）→ **2026-12-22 OK**（Debug .app の `PresentationWeb/` 収録とハッシュ一致を実測）

## リスク・スコープ外

- **フロントの動作変更は本フェーズ禁止**: LT-System と等価な成果物をそのまま載せるのが目的。
  UI の手当ては同居完了後
- **サーバ実装（NWListener か・SSE・ポート・ファイアウォール許可・QR・Core/shell 切り分け）はスコープ外**。
  → **作成済み**: `doc/plan-presentation-server.md`（M17・D-17/D-18）。LT-System `doc/plan-swift-menubar.md`（P23）をサーバ仕様の正としてマッピング済み
- 成果物コミットは minified JS の diff が読めない: `SOURCE.txt` の SHA で LT-System 側ソースを見る前提。
  レビュー対象にしない（`*.js linguist-generated` 等は必要になったら）
