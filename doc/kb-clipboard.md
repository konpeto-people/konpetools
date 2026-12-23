# 知見: クリップボード記録とペースト（M1/M2/M4）

## 検知と記録（M1）

- シークレット・使い捨ての検知は nspasteboard.org 規約 type:
  `org.nspasteboard.ConcealedType`（秘密）/ `org.nspasteboard.TransientType`（使い捨て）を
  検したら記録しない。**規約を見ていないアプリも多い**前提で、自分側は必ず守る
  （サボるとパスワードが平文 JSON に漏れる）
- changeCount ポーリング（0.5s・D-5）の意味論:
  - 読取結果が nil（シークレット・非テキスト）でも changeCount は「見た」ことで消費する。
    同じ changeCount を再評価しない
  - 起動時に changeCount を現在で初期化して、起動前のコピーを巻き込まない（意図した挙動）
- 保存 JSON の load 失敗・壊れは**空で開始**（常駐アプリは起動が最優先）
- JSON 1 ファイル全書き換え（D-4）は 200 件・低頻度で無視できる水準。実測で苦しくなるまで変えない

## 自書き込みループ防止（M2）

- 履歴→貼付板の書込時に独自 type **`app.konpeto.konpetools.self`** を添える。
  `stringForRecord()` はこれを見て nil（記録スキップ）。
  無いと自分の戻しをポーリングがもう 1 件積んで履歴順序が壊れる

## パネルとフォーカス（M2）

- nonactivating NSPanel はアプリを activate せず、**フォーカスは元の入力欄に残る**
  （「選んでから自分で ⌘V」の UX の前提）。ただし数字キーには makeKey が必要で、
  効かせすぎると元アプリのキーウィンドウを奪って ⌘V が打てなくなる。
  閉じたらキーウィンドウが戻ることを実機で確認した（2026-12-17）
- フルスクリーンアプリの Space に panel を出すには
  `collectionBehavior = .canJoinAllSpaces` + `.fullScreenAuxiliary` が要る（デフォルトだと出ない）

## IME 変換とローカルキー監視（M16）

- `addLocalMonitorForEvents` は IME の変換確定 Enter まで**先に握ってしまう**。
  握ると「変換確定」が横取りされ、検索欄で変換確定するはずが項目選択になった
  （2026-12-23 実機指摘）。矢印（候補選択）・Esc（変換キャンセル）・数字（候補文字）も同じ事故
- 直し方は監視の先頭で変換中を判定して**全キー素通し**すること:
  `(searchField.currentEditor() as? NSTextInputClient)?.hasMarkedText()`。
  変換中なら選択系ショートカットキーを一切握らない。1 箇所で全経路が直る
- `NSText` に `hasMarkedText` は生えてこない。`NSTextInputClient` へキャストして読む
- nonactivating panel の検索欄での日本語 IME は実機で全正常（入力・変換確定 Enter・
  Esc・矢印の候補移動。2026-12-23）。候補ウィンドウ位置のズレ報告なし（出典 M16）

## 検索欄とキーボード（M16）

- 検索欄を `makeFirstResponder` で開時にフォーカスする（Spotlight と同じ入口）。その制約として、
  「テーブルがキーを持つ」前提の**ネイティブ矢印操作が使える保証がなくなる**。
  矢印も ^J/^K も自前の `moveSelection(±1)` 1 経路に統一してこの穴を塞いだ（出典 M16）
- 数字 1〜9 即選択と検索入力の衝突は「**クエリ空のときだけ即選択**」で解決。
  トレードオフとして数字のみの検索はできない（困ったら数字選択を ⌥数字へ移す。未実施）。
  選択に使えない数字（該当行なし・クエリ込み）はイベントを通し検索欄へ届かせる（出典 M16）
- `NSSearchField` の action は既定で **Enter と ✕ でしか飛ばない**（タイピングでは飛ばない）。
  ライブ絞り込みには `controlTextDidChange`（タイピング）+ action（✕ 用。Enter は
  キー監視が先に選択として握る）の 2 入口が要る（出典 M16）
- 表示・選択・数字選択・ダブルクリック・ペーストはすべて**絞り込み後 `items` 基準**、
  生スナップショットは `allItems` に別保持。これで番号とペースト内容の取り違えが起きない。
  絞り込みは `contains` ではなく `localizedCaseInsensitiveContains`
  （大文字小文字・日本語の境界が正しい方）（出典 M16）

## ホバー全文プレビュー（M16）

- システムツールチップ（`toolTip`）は**システム描画でフェード等を制御できない**。
  出現/消失にアニメーションが要るなら自作 panel しかない
- **自作フェードプレビューを実装したが、実機比較のうえユーザー要望でツールチップへ戻した**
  （2026-12-23）。再挑戦するときの落とし穴は下に記録
- プレビュー panel は `ignoresMouseEvents = true` が必須。効いていないと
  「プレビューが出る → マウスがテーブルから出た」と enter/exit が振動して即消える
- 行単位のホバーは `tableView(_:didAdd:forRow:)` で行 view に `NSTrackingArea` を張り替える。
  行 view は再利用されるので毎回 `trackingAreas` を空にしてから追加（積み上げ防止）。
  セルのラベルはクリック透過なのでヒットテストは行 view まで届く
- 行をまたぐ移動でも行 view の exit は発火する。location の `row(at:)` が有効行なら
  隠さない判定がないと、行をまたぐたびにプレビューが点滅する

## ⌘V 自動送出（M4）

- CGEvent は keyDown+keyUp に `.maskCommand`。**panel が閉じきった後 ~60ms 遅延**で送出。
  フォーカス移動・panel 閉じの確定前に打つと空振りする（実測）。
  nonactivating panel なのでフォーカスは元アプリに残っている（M2 実証済）
- アクセシビリティ権限の無い送出は、他アプリに届かず無害に失敗する（握らず黙る設計）
- `AXIsProcessTrustedWithOptions(prompt)` の prompt は「一覧に追加する」だけで、
  **トグル ON はユーザーの手**。こちらからはトグル実態まで読めないので、
  「未許可」が続いたら ON を促す文言を添える
- 許可後、一部のアプリは再起動するまで効かない（終了→起動で復旧）
