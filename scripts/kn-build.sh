#!/bin/zsh
# Kotlin/Native（Kmp/）ビルド口（plan-kotlin-native-migration P0・司会専用）。
# 開発シェルでそのまま実行できる（ad-hoc な kexe 生成まで。正式署名の .app 化は
# GUI セッション制約が従来どおり残る — doc/kb-signing-tcc.md / kn-bundle.sh は P1-C 担当）。
#
# 使い方:
#   ./scripts/kn-build.sh                      # = `./gradlew build`（3 モジュール compile+link+test）
#   ./scripts/kn-build.sh :core:build          # モジュール指定（agent は自分の :module: だけをビルドする）
#   ./scripts/kn-build.sh run-stubs            # P0 のスタブ 3 本を起動して終了することを確認
#   追加引数はそのまま gradle へ渡す（agent は `--no-daemon` を付けること — plan のビルド競合）
#
# 成果物: Kmp/<mod>/build/bin/macosArm64/<binary名>{Debug,Release}Executable/<binary名>.kexe
set -e
cd "$(dirname "$0")/.."
cd Kmp

if [ "${1:-}" = "run-stubs" ]; then
  shift
  ./gradlew build "$@"
  # 成果物パスは `build/bin/macosArm64/<binary>DebugExecutable/<binary>.kexe`
  # （同一ターゲットに executable が複数ある場合の既定レイアウト）
  ./core/build/bin/macosArm64/konpeCoreDemoDebugExecutable/konpeCoreDemo.kexe
  ./bind/build/bin/macosArm64/konpeBindDemoDebugExecutable/konpeBindDemo.kexe
  ./ui/build/bin/macosArm64/konpeUiDemoDebugExecutable/konpeUiDemo.kexe
  echo "OK: stub 3 本すべて起動→終了"
  exit 0
fi

./gradlew "${@:-build}"
