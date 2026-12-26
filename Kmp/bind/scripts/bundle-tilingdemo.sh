#!/usr/bin/env bash
# bundle-tilingdemo.sh — bindTilingDemo.kexe を .app バンドル化する（P2-R2・bind ローカル）。
#
# 目的: タイル書き込み実検証（demo-tile.sh）の**コントローラ側**にアクセシビリティ許可を
# 付けるための bundling。macOS 27.3 では .app でないと TCC が要求主体を登録できない
# （bundle-axdemo.sh と同じ理由・kb-kotlin-native §7）。AX を呼ぶのはコントローラだけなので
# **許可が要るのもコントローラ（KonpeTilingDemo）だけ**。的（bindTilingTarget）は許可不要。
#
# 使い方:
#   bash Kmp/bind/scripts/bundle-tilingdemo.sh
# 許可後の流れ:
#   1. 「システムとアプリ保護のオーバーライド」に KonpeTilingDemo を追加（＋/Add App →
#      この .app を選択 → Ask First/At Any Time・Bypass）
#   2. bash Kmp/bind/scripts/demo-tile.sh を再実行（bundle 内バイナリを自動優先して GREEN 狙い）
#
# ══ TCC 保護の絶対ルール（bundle-axdemo.sh / kb-signing-tcc / D-2 と同一）══
# bundle ID は **app.konpeto.konpetools.tilingdemo 固定**。
# 本番 ID `app.konpeto.konpetools` を流用すると現役アプリの TCC 許可が壊れる。改変禁止。
#
# 署名: ad-hoc（codesign --force --sign - --options runtime）。開発シェルで通る。
# 配置先: Kmp/bind/build/bundle/KonpeTilingDemo.app
set -euo pipefail

BIND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
KMP_DIR="$(cd "$BIND_DIR/.." && pwd)"
KEXE="$BIND_DIR/build/bin/macosArm64/bindTilingDemoDebugExecutable/bindTilingDemo.kexe"

APP_NAME="KonpeTilingDemo"
BUNDLE_ID="app.konpeto.konpetools.tilingdemo"   # ← 本番 ID 流用禁止（TCC 破壊）
VERSION="0.0.1-demo"
OUT_DIR="$BIND_DIR/build/bundle"
APP="$OUT_DIR/$APP_NAME.app"

# --- 0) ビルド（無ければ作る）---
if [ ! -x "$KEXE" ]; then
  echo "-- kexe が無いのでビルド: :bind:linkBindTilingDemoDebugExecutableMacosArm64"
  ( cd "$KMP_DIR" && ./gradlew :bind:linkBindTilingDemoDebugExecutableMacosArm64 --no-daemon ) | tail -n 3
fi

# --- 1) バンドル骨格 + 実行ファイル ---
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$KEXE" "$APP/Contents/MacOS/$APP_NAME"
chmod +x "$APP/Contents/MacOS/$APP_NAME"
echo "-- 依存ライブラリ（システム領域外が出ていたら注意）:"
otool -L "$APP/Contents/MacOS/$APP_NAME" | tail -n +2 | sed 's/^/   /'

# --- 2) Info.plist（LSUIElement 常駐型。キー構成は本番 Resources/Info.plist / bundle-axdemo.sh 踏襲）---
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

echo ""
echo "bundled: $APP"
echo "手順: 1) オーバーライド ペインにこの .app を追加（許可）"
echo "      2) bash Kmp/bind/scripts/demo-tile.sh 再実行 → tiling-demo: GREEN を確認"
echo "      ※ demo-tile.sh はバンドル内バイナリを自動優先する（TCC はバンドル ID 基準）"
