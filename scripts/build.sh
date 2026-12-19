#!/bin/zsh
# 正式署名ビルド。login 鍵束の鍵が使える **GUI セッション（Terminal.app）でのみ**成功する
# （開発シェルは launchd System domain で鍵束を使えない — doc/kb-signing-tcc.md）。
# 使い方: GUI の Terminal.app で `./scripts/build.sh`
set -e
cd "$(dirname "$0")/.."
xcodebuild -project KonpeTools.xcodeproj -scheme KonpeTools -configuration Debug -derivedDataPath build build
codesign -dv build/Build/Products/Debug/KonpeTools.app 2>&1 | grep -E "Identifier|TeamIdentifier"
echo "OK: build/Build/Products/Debug/KonpeTools.app"
