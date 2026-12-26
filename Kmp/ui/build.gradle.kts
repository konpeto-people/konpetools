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

    sourceSets {
        named("macosArm64Main") {
            dependencies {
                // P2-V で core 依存を追加（タイル間取り図が core の Tile.unit を単一データ源に
                // するため）。依存方向は ui → core の一方向のみ（D-7 の境界は維持。core は
                // OS 非依存のまま）。P1 の「:core 非依存」はデモ足場の制約で、結線本体が
                // 実データ型を扱う P2 では境界を跨ぐ型が要る。
                implementation(project(":core"))
            }
        }
    }
}
