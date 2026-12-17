# リポジトリ配置

| 置き | 役割 |
|---|---|
| `Core/` | Swift Package `KonpeToolsCore`。**OS 非依存の共有コア**。AppKit / UIKit / Cocoa を import しない |
| `Sources/` | macOS シェル（AppKit）。Xcode プロジェクトのファイル同期グループ（ここに置けば自動でビルド対象） |
| `Resources/Info.plist` | アプリ Info.plist（`LSUIElement`。`$(MARKETING_VERSION)` 等を置換） |
| `KonpeTools.xcodeproj` | アプリターゲット。pbxproj は手書き管理（objectVersion 77・同期グループ） |
| `doc/DESIGN.md` | 設計と選定記録 `D-*`。**判断はここに書く** |
| `doc/PROGRESS.md` | 進捗のハブ。タスク表と関連ドキュメントのみ（知見の詳細は書かない） |
| `doc/plan-*.md` | 実装前の計画（目的 / 手順 / 完了条件 / リスク）。着手前に作る |
| `doc/kb-*.md` / `doc/feasibility-*.md` | 知見・調査。PROGRESS の「関連ドキュメント」に必ず登録する |

# ビルド / テスト

- ビルド: `xcodebuild -project KonpeTools.xcodeproj -scheme KonpeTools -configuration Debug -derivedDataPath build build`
  （**scheme 経由必須**。`-target` だと `KonpeToolsCore` が解決できない。产物は `build/Build/Products/Debug/`。知見: `doc/kb-xcodeproj.md`）
- コアテスト: `swift test --package-path Core`（**唯一のユニットテストの口**。シェル側に XCTest は作らない）
- 起動: `open build/Build/Products/Debug/KonpeTools.app`（LSUIElement。終了はメニューバーメニューから）
- 共有 scheme `xcshareddata/xcschemes/KonpeTools.xcscheme` を置く（Core のローカルパッケージ依存が scheme ビルド記述を要するため。M0 で必要化した）

# 設計規則

- **依存方向は macOS シェル → `KonpeToolsCore` の一方向だけ**。Core 側からシェルを
  import しない（D-7。将来の iPad シェルが同じ Core を引くための境界。崩したら境界が死ぬ）
- **外部依存は原則入れない**。macOS / システムのネイティブ API を先に当たる
  （D-1 / D-4 / D-5 / D-6 の却下理由は `doc/DESIGN.md` にある）
- 新しい機能は `Utility` protocol を実装したモジュールとして登録する
  （メニュー・ホットキー・設定の出稿単位）。既存モジュール同士は direct import せず
  Core 側の型 / protocol 経由でやり取りする（D-9 のクラッシュ波及緩和）
- ホットキーは **`HotKeyCenter` 1 個で全モジュール分を一元管理**する。各モジュールが
  勝手に Carbon レジスタしない（衝突検出のため）
- 保存場所・件数上限・ポーリング間隔等は**散在リテラルにせず Core の既定値に集める**

# 署名と権限（落とし穴）

- TCC（アクセシビリティ等）は **bundle ID + 署名 ID** に紐付く。許可後にどちらかを変えると
  権限が消えて再許可になる。**`app.konpeto.konpetools` と署名 ID は一度正式許可したら変えない**（D-2 / D-9）
- 足場段階は ad-hoc 署名（`CODE_SIGN_IDENTITY = "-"`）でビルドを通す。
  **正式署名（個人 team）は M4**。正式許可の前に ad-hoc で権限を取らないこと
- 常駐化は LaunchAgent: `~/Library/LaunchAgents/app.konpeto.konpetools.plist`
  （`~/github/local-agent` / `~/github/installer/vnc-lookback` と同形式の plist 運用）

# コメント規則

- public な型・関数には日本語の `///` doc コメント。実装の繰り返しではなく意図と役割を書く
- AppKit の画面（ステータスメニュー・パネル）は部品単位（NSStatusItem・メニュー項目など）で
  日本語コメントを入れ、「何を配置しているか」「なぜその構造か」が追える粒度にする
- コード・コマンド・識別子は英語のまま。日本語はコメントとドキュメントだけ

# 進捗と知見（progress-flow）

- 実装を始める前に必ず `doc/plan-*.md` に計画を書く。**実装後に計画を書かない**
- 進捗は `doc/PROGRESS.md` のタスク表のみ。**✅ はユーザーの実機確認 OK を受けてから**
  （自動テスト合格だけでは完了にしない）
- 知見（原因・制約・不採用判断・落とし穴・実測値）は PROGRESS に書かず
  トピック別 `doc/kb-*.md` に追記し、新規作成したら PROGRESS の関連ドキュメントに足す
  （既存: `kb-rendering.md` 等がこの人の他リポジトリにある。当リポジトリは
  `kb-pasteboard-tcc.md` / `kb-window-tiling.md` 等が想定）
- plan md / kb md を作ったら必ず `doc/PROGRESS.md` から参照を張る（行方不明を作らない）
