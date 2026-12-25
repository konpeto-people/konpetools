// :ui — AppKit interop UI（所有: エージェント C・P1）。
// ステータスメニュー・設定窓・履歴パネル・録音部品。AppKit は K/N 同梱の
// `platform.AppKit`（ObjC interop）を直呼びする。.app バンドル化は scripts/kn-bundle.sh（C 所有）。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        binaries {
            // P0 足場: AppKit interop が link まで通ることを証明する最小実行ファイル。
            // 注意: K/N 2.4 で binaryOption("entryPoint") は廃止。Executable.entryPoint（`-e` 相当）で指定。
            executable("konpeUiDemo") {
                entryPoint = "app.konpeto.konpetools.ui.demo.main"
            }
        }
    }
}
