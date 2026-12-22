# kb: このツールチェーン（Swift 6.4.4 / Xcode 27.3・macOS 27 SDK）で踏んだ実測はまり所

対象: `Apple Swift version 6.4.4 (swiftlang-6.4.4.3.6)`・target `arm64-apple-macosx27.3.0`
（2026-12-22 時点のこのマシン。`xcode-select -p` = /Applications/Xcode.app）。
**Xcode 27.3 (27C47) は 2026-12-14 公開の stable リリース**（beta ではない。実機で
`xcodebuild -version` と Apple Releases ページで照合済み）。つまりこの §1 のコンパイラ
不具合は stable に出荷されている。stable へ戻って回避できる話ではないので方策で生きる。
M17-P-C（プレゼンツール HTTP サーバ）で実測。stable 相当の知識が通らない箇所があるので、
Network / Vision / パターン構文を書くときはまずここを見る。

## 1. 配列リテラル pattern の `_` / `let` 束縛が構文エラー

`case ["h", "topics", _]:` や `if case [1, _] = nums` が

```
error: '_' can only appear in a pattern or on the left side of an assignment
```

で通らない。**`-swift-version 5` でも同じ**。単独最小再現（このマシンで不可を確認）:

```swift
let nums = [1, 2, 3]
switch nums {
case [1, _]: print("ok")   // ← ここでコンパイルエラー
default: break
}
```

- 全要素がリテラルの `case ["h", "state"]:` は**通る**（expression pattern として `~= ==` 経由）
- enum の `case .ipv4(let a):` や tuple の pattern は正常（**角括弧 pattern の局所バグ**）
- 方策: 可変セグメントを含む分岐は switch の前に index guard で捌く
  （`Sources/PresentationAPI.swift` の `hostAPI` が実例）。
  ルーティングを配列 pattern で書こうとして朝を溶かさないこと

## 2. Network.framework: `SendCompletion` に `.contentComplete` が無い

`NWConnection.SendCompletion` の公開 case が

```swift
case contentProcessed((_ error: NWError?) -> Void)
case idempotent
```

の 2 つだけ（swiftinterface 実測）。`.contentComplete` は存在しない。

- `completion: .contentComplete { }` と書くと「no member contentComplete」になる
- **`.contentProcessed` は「内容をシステムに渡した」時点**で発火する（送信完了ではない）。
  発火即 `conn.cancel()` すると送信バッファが捨てられて応答が途中で切れる恐れがある
- `connection: close` の HTTP/1.1 では、送信後に **相手が閉じる EOF を拾ってから cancel**
  し、開きっぱなしの相手には据え置きタイマで切る（実装: `PresentationServer.closeAfterReply`）

## 3. `NWEndpoint.Host` に `.ip` も `description` も無い

- enum で case は `.name(String, NWInterface?) / .ipv4(IPv4Address) / .ipv6(IPv6Address)`
- `case .ip(let a) = host`（pattern）・`host.ip`（property）・`host.description` は**全部不可**
- IP 文字列が欲しいときは `host` を switch して `address.debugDescription`
  （127.0.0.1 等はそのまま数値文字列で出る）

## 4. Vision: `VNBarcodeObservation.payloadString` は無い

`payloadStringValue`（ObjC ヘッダ由来のプロパティ）を使う。`payloadString` はこの SDK で未公開。
（`scripts/lt-check/check-qr-decode.swift`）

## 5. Compression の C stream API は「コンパイルは通るがランタイムで死ぬ」

`compression_stream` + `compression_stream_init` は** init まで成功するのに
`compression_stream_process` が初回から -1（COMPRESSION_STATUS_ERROR）を返す**（実測。
`compression_encode_scratch_size` はそもそもこの SDK で未公開）。ハンドロップの HTTP サーバで
gzip を自作していたときに、**「圧縮失敗時に生データを返すフォールバック」が失敗を隠して
`content-encoding: gzip` + 生データという違反応答を出し、bun/ブラウザ側が ZlibError で死んだ**。

- 方策: **原生 `Compression.OutputFilter(.compress, using: .zlib)` を使う**。
  出力は zlib ヘッダ無しの raw deflate で、gzip コンテナにそのまま積める（バイト一致を python gunzip で検証済み）
- 教訓: **圧縮が失敗/不利ならヘッダを付けない**（生データに `content-encoding: gzip` を被せない）。
  小さい応答は圧縮すると膨らむので、この分岐は稀ではなく毎度通る
