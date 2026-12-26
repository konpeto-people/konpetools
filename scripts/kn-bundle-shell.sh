#!/usr/bin/env bash
# kn-bundle-shell.sh — konpeShell.kexe を .app バンドル化する（P2・司会所有）。
#
# 用途: 常駐 GUI / クリップボード結線の検証は **.app にして open 起動が必須**。
# 開発シェル（launchd System domain）は GUI のペーストボードセッションに繋がらず
# NSPasteboard.general が空・changeCount 常に 0（実測）。AX デモと同じ教訓
# （bundling しないと OS のセッションに乗らない — doc/kb-kotlin-native.md §7）。
#
# 使い方:
#   bash scripts/kn-bundle-shell.sh          # Debug + ad-hoc 署名（開発シェルで可）
#
# ══ TCC 保護の絶対ルール（D-2 / kb-signing-tcc）══
# bundle ID は **app.konpeto.konpetools.shell.demo 固定**。
# 本番 ID `app.konpeto.konpetools` を流用すると現役アプリの TCC 許可が壊れる。改変禁止。
# （設定 plist の suiteName はコード側で明示的に本番 suite を指すため、
#  この demo ID とは独立に Swift 版設定/履歴を参照してよい）
#
# 成果物: Kmp/shell/build/bundle/KonpeShell.app
# ログ:   ~/Library/Logs/KonpeShell/konpeShell.log（open 起動でも追えるよう
#         konpeShell 側で tty でない stdout をファイルへ差し替え済み）
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$SCRIPT_DIR/.." && pwd)"
KMP_DIR="$REPO/Kmp"
CONFIG="${CONFIG:-Debug}"
KEXE="$KMP_DIR/shell/build/bin/macosArm64/konpeShell${CONFIG}Executable/konpeShell.kexe"

APP_NAME="KonpeShell"
BUNDLE_ID="app.konpeto.konpetools.shell.demo"   # ← 本番 ID 流用禁止（TCC 破壊）
VERSION="0.0.1-demo"
OUT_DIR="$KMP_DIR/shell/build/bundle"
APP="$OUT_DIR/$APP_NAME.app"

# --- 0) ビルド（無ければ作る）---
if [ ! -x "$KEXE" ]; then
  echo "-- kexe が無いのでビルド: :shell:linkKonpeShell${CONFIG}ExecutableMacosArm64"
  ( cd "$KMP_DIR" && ./gradlew ":shell:linkKonpeShell${CONFIG}ExecutableMacosArm64" --no-daemon ) | tail -n 3
fi

# --- 1) バンドル骨格 + 実行ファイル ---
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp "$KEXE" "$APP/Contents/MacOS/$APP_NAME"
chmod +x "$APP/Contents/MacOS/$APP_NAME"

# --- 1b) フロント成果物（コミット済み Resources/PresentationWeb・Swift .app と同経路）---
# 無いと --lt-serve で /p /m /d /h が 501（missingBuild）になる。署名前にコピーすること（A R2 引き継ぎ）
[ -d "$REPO/Resources/PresentationWeb" ] && ditto "$REPO/Resources/PresentationWeb" "$APP/Contents/Resources/PresentationWeb"

# --- 2) Info.plist（LSUIElement 常駐型。キー構成は本番 Resources/Info.plist 踏襲）---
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
codesign --verify --strict "$APP" && echo "-- codesign --verify: OK"
codesign -dv "$APP" 2>&1 | grep -E "Identifier|flags" | sed 's/^/   /'

echo ""
echo "bundled: $APP"
echo "常駐起動:  open \"$APP\""
echo "検査:      open \"$APP\" --args --clip-selftest   # then: cat ~/Library/Logs/KonpeShell/konpeShell.log"
echo "           open \"$APP\" --args --gui-selftest"
