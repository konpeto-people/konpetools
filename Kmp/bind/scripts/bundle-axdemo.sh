#!/usr/bin/env bash
# bundle-axdemo.sh — bindAxDemo.kexe を .app バンドル化する（P1-B ラウンド3・bind ローカル）。
#
# 背景: macOS 27 のアクセシビリティ設定は「アクセスを要求したアプリ」しか一覧に出ない
# （＋ボタン無し）が、**bundling されていない kexe では TCC が要求主体を登録できない**
# （実機反馈の最有力原因）。本番 KonpeTools も .app なので許可が取れている。
# → K/N 産 .app で TCC 許可が取得できるかの **P3 事前検証**を兼ねる。
#
# 使い方:
#   bash Kmp/bind/scripts/bundle-axdemo.sh            # Debug + ad-hoc 署名（開発シェルで可）
#   bash Kmp/bind/scripts/bundle-axdemo.sh --zip      # 配布検証用 zip も出す（ditto）
#
# ══ TCC 保護の絶対ルール（kn-bundle.sh / kb-signing-tcc / D-2 と同一）══
# bundle ID は **app.konpeto.konpetools.axdemo 固定**。
# 本番 ID `app.konpeto.konpetools` を流用すると現役アプリの TCC 許可が壊れる。改変禁止。
#
# 署名: ad-hoc（codesign --force --sign - --options runtime）。開発シェルで通る。
# 正式署名（login 鍵束）は GUI セッション限定なのでここでは使わない。
# ad-hoc + hardened runtime の組み合わせが Gatekeeper/TCC にどう出るかは実機検証対象。
#
# 配置先: Kmp/bind/build/bundle/KonpeAxDemo.app（bind ローカル。C の build/bundle とは別物）
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
CONFIG="${CONFIG:-Debug}"
KEXE="$BIND_DIR/build/bin/macosArm64/bindAxDemoDebugExecutable/bindAxDemo.kexe"

APP_NAME="KonpeAxDemo"
BUNDLE_ID="app.konpeto.konpetools.axdemo"   # ← 本番 ID 流用禁止（TCC 破壊）
VERSION="0.0.1-demo"
OUT_DIR="$BIND_DIR/build/bundle"
APP="$OUT_DIR/$APP_NAME.app"
MAKE_ZIP=false
[ "${1:-}" = "--zip" ] && MAKE_ZIP=true

# --- 0) ビルド（無ければ作る）---
if [ ! -x "$KEXE" ]; then
  echo "-- kexe が無いのでビルド: :bind:linkBindAxDemoDebugExecutableMacosArm64"
  ( cd "$KMP_DIR" && ./gradlew :bind:linkBindAxDemoDebugExecutableMacosArm64 --no-daemon ) | tail -n 3
fi

# --- 1) バンドル骨格 + 実行ファイル ---
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$KEXE" "$APP/Contents/MacOS/$APP_NAME"
chmod +x "$APP/Contents/MacOS/$APP_NAME"
echo "-- 依存ライブラリ（システム領域外が出ていたら注意）:"
otool -L "$APP/Contents/MacOS/$APP_NAME" | tail -n +2 | sed 's/^/   /'

# --- 2) Info.plist（LSUIElement 常駐型。キー構成は本番 Resources/Info.plist / kn-bundle.sh 踏襲）---
cat > "$APP/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>CFBundleDevelopmentRegion</key>
	<string>ja</string>
	<key>CFBundleExecutable</key>
	<string>${APP_NAME}</string>
	<key>CFBundleIdentifier</key>
	<string>${BUNDLE_ID}</string>
	<key>CFBundleInfoDictionaryVersion</key>
	<string>6.0</string>
	<key>CFBundleName</key>
	<string>${APP_NAME}</string>
	<key>CFBundlePackageType</key>
	<string>APPL</string>
	<key>CFBundleShortVersionString</key>
	<string>${VERSION}</string>
	<key>CFBundleVersion</key>
	<string>1</string>
	<key>LSMinimumSystemVersion</key>
	<string>12.0</string>
	<key>LSUIElement</key>
	<true/>
	<key>NSPrincipalClass</key>
	<string>NSApplication</string>
</dict>
</plist>
PLIST
plutil -lint "$APP/Contents/Info.plist"
printf 'APPL????' > "$APP/Contents/PkgInfo"

# --- 3) ad-hoc 署名（hardened runtime 込み・開発シェルで通る）---
codesign --force --sign - --options runtime "$APP"
echo "-- codesign -dv:"
codesign -dv "$APP" 2>&1 | sed 's/^/   /'
codesign --verify --strict "$APP" && echo "-- codesign --verify: OK"

# --- 4) 任意: zip（ditto。Gatekeeper 解凍運用の確認用）---
if $MAKE_ZIP; then
  ZIP="$OUT_DIR/$APP_NAME-$VERSION.zip"
  ditto -c -k --sequesterRsrc "$APP" "$ZIP"
  echo "-- zip: $ZIP"
fi

echo ""
echo "bundled: $APP"
echo "要求を出す（TCC 一覧に KonpeAxDemo を出す）:"
echo "  open \"$APP\" --args --prompt"
echo "ログ: ~/Library/Logs/KonpeAxDemo/KonpeAxDemo.log"
