# 知見: ウィンドウタイル（AX 操作の落とし穴）

## AX の position/size は「左上原点」— NSScreen とは上下逆【実測バグ 2026-12-19】

- `AXPosition` / `AXSize` のグローバル座標は **CG 空間（左上原点・y 下向き）**。
  `NSScreen.frame` / `visibleFrame` は **Cocoa 空間（左下原点・y 上向き）**。
- 混同して `visibleFrame` から作った Cocoa 矩形をそのまま AX に set すると:
  - **上下反転**して置かれる（「左上」のショートカットで左下に飛ぶ）
  - メニューバー/Dock の補正分だけ**全体が縦にずれて、上下に空間が空いて見える**
  - 左右半分（全高）は高さだけは一致するので「半分だけなぜか正しい」ように見え、余計紛らわしい
- 対策（TilingCenter の形）: **内部計算を AX 空間で統一**する。
  - `NSScreen.visibleFrame` → AX 空間は `y' = primaryHeight - (vf.minY + vf.height)`
    （`primaryHeight` = `NSScreen.screens[0].frame.height`、メニューバー側画面の高さ）
  - 画面選択（contains 判定）だけ Cocoa 空間でやり、ウィンドウ枠は AX→Cocoa に反転して当てる
  - Core の `UnitRect`（y=上起点）は AX と同じ向きなので規格化/逆変換は反転不要で素直

## その他の AX タイルの実測メモ

- `kAXFullScreenAttribute` は Swift にエクスポートされていない。wire 名リテラル `"AXFullScreen"` で読む
- `AXUIElementCopyAttributeValue(appElement, kAXFocusedWindowAttribute)` が失敗することがある
  （シートフォーカス等）→ `kAXWindowsAttribute` の先頭で代用する
- set は **位置→サイズの順**。サイズを先にすると「現在の位置から画面に収まる」ように
  リサイズが clamp されることがあり、**半分タイルの縦が足りず 2 回押しになる**症状が出た（実測）。
  加えて 50ms 後に読み戻して 1pt 以上ズレていれば再適用（最大 3 回）。
  一括 set がまれに「効き切る前に終わる」（実測: 最大化で左に余白）ため検証リトライを入れる
- フルスクリーン（別 Space）の窓は AX 移動不可。`AXFullScreen == true` は触らず引く
- ドラッグ検出は AX notification（`kAXWindowMovedNotification`）を窓ごとに張るのは重いので、
  タイル直後だけ 0.1s ポーリングで「位置だけ変わった＆サイズはタイルのまま」を拾う形にした。
  タイル記録が無い間はタイマー停止なので常駐コストは 0。
  **ドラッグ中の即時復帰**は「動かされたティックごとにサイズだけ set（位置は触らない）」。
  ドラッグ中の AX set をアプリが無視することがあり、その場合は位置が据わった時点（≈0.4s 静止）で
  位置・サイズ一括のフル復元をフォールバックとして発火させる。
  1 ティック（0.2s）でフル復元していた旧方式は、ドラッグ中の一瞬の停止で早発火し
  「戻ったり戻らなかったり」した（実測）。
  最小サイズ制約の窓は clamp で「サイズが変わった＝対象外」となり静かに手放す（誤復元しない）

## キー配線の教訓（D-13 に紐付く運用メモ）

- ⌘⌥←/→ は Finder の戻る/進みに使われている（初案で避けた理由）
- ⌘←/→・⌘⇧←/→・⌘↑ をグローバル取ると、行頭/行末カーソル・範囲選択・Finder 親フォルダが
  全アプリで死ぬ。ユーザー自覚済で採用（判断記録は DESIGN D-13）
