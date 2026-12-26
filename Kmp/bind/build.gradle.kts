// :bind — cinterop バインダ（所有: エージェント B・P1）。
// Carbon(HIToolbox) / AX(ApplicationServices) / IOKit など、K/N 同梱 platform に無い
// フレームワークの .def をここに起こす。各デモは `binaries { executable(...) }` を
// 1 個ずつ足して自己検証する（plan P1-B）。P1 中 :core には依存しない（自己完結）。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        // cinterop（P1-B デモ①）: Carbon HIToolbox は K/N 同梱 platform に無いため .def を起こす。
        // タスク名は `cinteropCarbon<Compilation>`（既定で macosArm64Main  compilation に紐づく）。
        compilations.getByName("main").cinterops.create("carbon") {
            defFile(project.file("src/nativeInterop/cinterop/carbon.def"))
            // 生成 package は .def 側で platform.carbon。ここでは追加の compilerOpts は不要
            //（Carbon.h 系は SDK sysroot から引ける）。
        }
        // P2-R1: ApplicationServices(HIServices) の 27.3 新シンボル補完 def（appservices.def 参照）。
        compilations.getByName("main").cinterops.create("appservices") {
            defFile(project.file("src/nativeInterop/cinterop/appservices.def"))
        }
        binaries {
            // P0 足場: link 検証用のスタブ実行ファイル。B は ①Carbon ②AX ③IOKit ④socket
            // の 4 デモを別名 executable として追加する（例: `executable("bindHotKeyDemo") { ... }`）。
            // 注意: K/N 2.4 で binaryOption("entryPoint") は廃止。Executable.entryPoint（`-e` 相当）で指定。
            executable("konpeBindDemo") {
                entryPoint = "app.konpeto.konpetools.bind.demo.main"
            }
            // ④ BSD socket HTTP/1.1 エコー（platform.posix のみ・cinterop 不要）
            executable("bindHttpDemo") {
                entryPoint = "app.konpeto.konpetools.bind.httpdemo.main"
            }
            // ③ IOKit 電源情報（platform.IOKit 同梱・cinterop 不要）
            executable("bindPsDemo") {
                entryPoint = "app.konpeto.konpetools.bind.psdemo.main"
            }
            // ② Accessibility focused window（platform.ApplicationServices 同梱）
            executable("bindAxDemo") {
                entryPoint = "app.konpeto.konpetools.bind.axdemo.main"
            }
            // ① Carbon ホットキー（bind-cinterop-carbon・唯一の自作 .def）
            executable("bindHotKeyDemo") {
                entryPoint = "app.konpeto.konpetools.bind.hotkeydemo.main"
            }
            // P2-R1 製品化 facade 自己検証（hotkey 一元管理 / AX / 電源 / LaunchAgent）
            executable("bindFacadeSelfTest") {
                entryPoint = "app.konpeto.konpetools.bind.facade.main"
            }
            // P2-R2 タイル書き込み実検証（コントローラ: 的プロセスの窓を AX で read→write→restore）
            executable("bindTilingDemo") {
                entryPoint = "app.konpeto.konpetools.bind.tilingdemo.main"
            }
            // P2-R2 タイルの的アプリ（NSWindow 1 枚・AX は呼ばない・frame 変化を Cocoa ログ）
            executable("bindTilingTarget") {
                entryPoint = "app.konpeto.konpetools.bind.tilingdemo.targetMain"
            }
            // P2-R3 自己アップデート機構検証（フェイクサーバー+使い捨て dir・本番バンドル非接触）
            executable("bindUpdateDemo") {
                entryPoint = "app.konpeto.konpetools.bind.updatedemo.main"
            }
        }
    }
}
