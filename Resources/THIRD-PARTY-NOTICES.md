# THIRD-PARTY-NOTICES

KonpeTools のプレゼンツール機能（座談会システム）のビルド成果物
（`PresentationWeb/` の 3 ファイル）に含まれる第三者のソフトウェア表記です（D-17）。

## React / React DOM / Scheduler（MIT）

フロントエンドランタイムとしてバンドルされているもの。

- react 19.3.1 — Copyright (c) Meta Platforms, Inc. and affiliates.
- react-dom 19.3.1 — Copyright (c) Meta Platforms, Inc. and affiliates.
- scheduler 0.28.0 — Copyright (c) Meta Platforms, Inc. and affiliates.

3 パッケージのライセンスはいずれも同一の MIT ライセンスであり、以下はその全文です
（各パッケージの同梱ファイルはこの表記をそのまま含みます）。

```
MIT License

Copyright (c) Meta Platforms, Inc. and affiliates.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## 表記の対象外（理由）

- **bun / vite**: ビルドツールであり KonpeTools の配布物に含まれない（表記義務なし）
- **システムフレームワーク**（Network / Compression / CoreImage / Vision など）:
  macOS 同梱のため表記不要
- **当アプリ自体のライセンスは別途**: この文件は第三者側から受けた許諾の条件履行の記録であり、
  KonpeTools 自体のコードの再配布許諾ではない（現状 All rights reserved）
