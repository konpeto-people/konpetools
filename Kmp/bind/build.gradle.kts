// :bind — cinterop バインダ（所有: エージェント B・P1）。
// Carbon(HIToolbox) / AX(ApplicationServices) / IOKit など、K/N 同梱 platform に無い
// フレームワークの .def をここに起こす。各デモは `binaries { executable(...) }` を
// 1 個ずつ足して自己検証する（plan P1-B）。P1 中 :core には依存しない（自己完結）。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        binaries {
            // P0 足場: link 検証用のスタブ実行ファイル。B は ①Carbon ②AX ③IOKit ④socket
            // の 4 デモを別名 executable として追加する（例: `executable("bindHotKeyDemo") { ... }`）。
            // 注意: K/N 2.4 で binaryOption("entryPoint") は廃止。Executable.entryPoint（`-e` 相当）で指定。
            executable("konpeBindDemo") {
                entryPoint = "app.konpeto.konpetools.bind.demo.main"
            }
        }
    }
}
