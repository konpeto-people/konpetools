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

## ⌘V 自動送出（M4）

- CGEvent は keyDown+keyUp に `.maskCommand`。**panel が閉じきった後 ~60ms 遅延**で送出。
  フォーカス移動・panel 閉じの確定前に打つと空振りする（実測）。
  nonactivating panel なのでフォーカスは元アプリに残っている（M2 実証済）
- アクセシビリティ権限の無い送出は、他アプリに届かず無害に失敗する（握らず黙る設計）
- `AXIsProcessTrustedWithOptions(prompt)` の prompt は「一覧に追加する」だけで、
  **トグル ON はユーザーの手**。こちらからはトグル実態まで読めないので、
  「未許可」が続いたら ON を促す文言を添える
- 許可後、一部のアプリは再起動するまで効かない（終了→起動で復旧）
