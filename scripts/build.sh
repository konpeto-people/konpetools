#!/bin/zsh
# 正式署名ビルド。login 鍵束の鍵が使える **GUI セッション（Terminal.app）でのみ**成功する
# （開発シェルは launchd System domain で鍵束を使えない — doc/kb-signing-tcc.md）。
# 使い方: GUI の Terminal.app で `./scripts/build.sh`（既定 Debug）
#         `./scripts/build.sh Release` なら dist/ に配布用 zip も作る（配布の作法: doc/kb-signing-tcc.md）
set -e
cd "$(dirname "$0")/.."
CONFIG="${1:-Debug}"
# 検証用に env で版数を上書きできる（例: MARKETING_VERSION=0.3.0 ./scripts/build.sh Release
# → 古い版数を装うビルドで自己アップデートのフル経路を試す。通常は指定しない = pbxproj の版数）
xcodebuild -project KonpeTools.xcodeproj -scheme KonpeTools -configuration "$CONFIG" -derivedDataPath build build ${MARKETING_VERSION:+"MARKETING_VERSION=$MARKETING_VERSION"}
APP="build/Build/Products/$CONFIG/KonpeTools.app"
codesign -dv "$APP" 2>&1 | grep -E "Identifier=|TeamIdentifier"
codesign --verify --strict "$APP"
echo "OK: $APP"
if [ "$CONFIG" = "Release" ]; then
  VER=$(plutil -extract CFBundleShortVersionString raw "$APP/Contents/Info.plist")
  mkdir -p dist
  # ditto は署名・メタデータを保持したまま zip 化できる（zip コマンド/Finder 圧縮は事故る）
  ditto -c -k --keepParent "$APP" "dist/KonpeTools-$VER-Release.zip"
  echo "OK: dist/KonpeTools-$VER-Release.zip"
  # ドラフト Release は Action が更新済み（D-14）。人が Publish したらこのコマンドで添付。
  echo "次の手: Releases 画面で v$VER を Publish 後、"
  echo "  gh release upload v$VER dist/KonpeTools-$VER-Release.zip --clobber"
fi
