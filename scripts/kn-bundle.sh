#!/bin/zsh
# kn-bundle.sh — Kotlin/Native 実行ファイル（.kexe）を .app バンドルにまとめる（P1-C・C 所有）。
#
# 使い方:
#   ./scripts/kn-bundle.sh                      # Debug + ad-hoc 署名（開発シェルで可）
#   ./scripts/kn-bundle.sh Release              # Release + ad-hoc
#   ./scripts/kn-bundle.sh Debug adhoc --zip    # 配布検証用 zip も出す（ditto・Gatekeeper 解凍運用の確認用）
#   KN_SIGN_IDENTITY="Apple Development" ./scripts/kn-bundle.sh Release official
#                                               # 正式署名経路（**GUI セッション必須**・下記）
#
# 署名の 2 経路（AGENTS.md / doc/kb-signing-tcc.md の約束を Kotlin 側に移植）:
#   adhoc   : codesign --force --sign - --options runtime
#             開発シェルで通る。ローカル検証専用（TeamIdentifier=not set）。
#   official: KN_SIGN_IDENTITY（既定 "Apple Development"）で sign + timestamp。
#             **正式署名は GUI セッション（Terminal.app）でのみ成功する** —
#             開発シェルは launchd System domain で login 鍵束を使えない（kb-signing-tcc）。
#             CI でビルドできない理由もこれと同じ。
#
# ══ TCC 保護の絶対ルール ══
# デモの bundle ID は **app.konpeto.konpetools.ui.demo 固定**。
# 本番 ID `app.konpeto.konpetools` / 本番の Team 署名 ID を流用すると、現役アプリの
# TCC 許可（アクセシビリティ等）が壊れる（bundle ID + 署名 ID 紐付け・D-2/kb-signing-tcc）。
# ここを改変しないこと。
#
# 配置先: Kmp/ui/build/bundle/（swift 側の build/ を上書きしない）。
# 参考: scripts/build.sh（ditto -c -k --keepParent の zip 作法）
set -euo pipefail
cd "$(dirname "$0")/.."

CONFIG="Debug"; MODE="adhoc"; WANT_ZIP=0
for arg in "$@"; do
  case "$arg" in
    Debug|Release) CONFIG="$arg" ;;
    adhoc|official) MODE="$arg" ;;
    --zip) WANT_ZIP=1 ;;
    *) echo "unknown arg: $arg" >&2; exit 2 ;;
  esac
done

APP_NAME="KonpeUiDemo"                 # バンドル名（デモ専用・本番 KonpeTools.app と別物）
BINARY="konpeUiDemo"                   # gradle の executable 名
BUNDLE_ID="app.konpeto.konpetools.ui.demo"
VERSION="0.0.1-demo"                   # 本番版数と見間違えないよう demo サフィックス（D-14 の対象外）

KEXE="Kmp/ui/build/bin/macosArm64/${BINARY}${CONFIG}Executable/${BINARY}.kexe"
if [[ ! -f "$KEXE" ]]; then
  echo "-- kexe が無いのでビルドする: $KEXE"
  ( cd Kmp && ./gradlew ":ui:link${(C)BINARY}${CONFIG}ExecutableMacosArm64" --no-daemon )
fi
[[ -f "$KEXE" ]] || { echo "-- 無い: $KEXE" >&2; exit 1; }

STAGE="Kmp/ui/build/bundle"
APP="$STAGE/${APP_NAME}.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"

# --- 1) 実行ファイル ---
# kexe は K/N ランタイム込みの単体バイナリ（@rpath 等の同梱 dylib 依存は無い想定。
# 下に otool -L で機械検査する — 系统領域外の依存が出たら配置設計を疑う）
cp "$KEXE" "$APP/Contents/MacOS/${APP_NAME}"
chmod +x "$APP/Contents/MacOS/${APP_NAME}"
echo "-- 依存ライブラリ（システム領域外が出ていたら注意）:"
otool -L "$APP/Contents/MacOS/${APP_NAME}" | tail -n +2 | sed 's/^/   /'

# --- 2) Info.plist（Resources/Info.plist のキー構成を踏襲。LSUIElement 常駐型） ---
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

# --- 3) 署名（2 経路） ---
case "$MODE" in
  adhoc)
    # 開発シェル可。hardened runtime は ad-hoc でも付けられる（entitlement 不要の構成）
    codesign --force --sign - --options runtime "$APP"
    ;;
  official)
    IDENT="${KN_SIGN_IDENTITY:-Apple Development}"
    # 正式署名は GUI セッション（Terminal.app）のみ。開発シェルだと
    # "errSecInternalComponent" 等で login 鍵束にアクセスできず失敗する（kb-signing-tcc）。
    codesign --force --sign "$IDENT" --options runtime --timestamp "$APP"
    ;;
esac
codesign -dv "$APP" 2>&1 | grep -E "Identifier=|TeamIdentifier|Signature" || true
codesign --verify --strict --verbose=2 "$APP" && echo "-- codesign 検証 OK"

# Gatekeeper 通過検証は ad-hoc では不可（spctl は notarize 済みしか通用扱いにしない）。
# 実機運用は「ローカルビルド = 即可信」で open 起動、配布は正式署名 + zip（下記）。

echo "-- バンドル完成: $APP"
echo "-- 起動:  open '$APP'   （LSUIElement。菜单栏に KD アイコン）"
echo "-- 自己検証:  '$APP/Contents/MacOS/${APP_NAME}' --selftest"
echo "-- 自動終了: touch /tmp/konpe-ui-demo-quit  （sentinel → terminate:）"
echo "-- ログ:      ~/Library/Logs/KonpeUiDemo/demo.log"

if [[ "$WANT_ZIP" == 1 ]]; then
  # zip は ditto（zip コマンド/Finder 圧縮はメタデータ・署名で事故る — build.sh と同じ理由）
  ZIP="$STAGE/${APP_NAME}-${CONFIG}.zip"
  ditto -c -k --keepParent "$APP" "$ZIP"
  echo "-- zip: $ZIP（解凍→起動の Gatekeeper 相当検証用）"
fi
