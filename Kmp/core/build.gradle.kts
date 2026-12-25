// :core — 純 Kotlin ロジック + kotlin.test（所有: エージェント A・P1）。
// 境界（D-7 の模倣）: ここから `platform.*` を import しない。OS 固有の穴は
// `KeyValueStore` / `PasteboardBridge` のような protocol を shell 側が実装して塞ぐ。
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    // 単一ターゲット（feasibility-kotlin-native）。commonMain に置いたものがそのまま macosArm64 でビルドされる。
    macosArm64 {
        binaries {
            // P0 足場: 「起動して終了する」だけのスタブ実行ファイル（link 検証用）。
            // 注意: K/N 2.4 で binaryOption("entryPoint") は廃止（Unknown binary option）。
            // Executable.entryPoint（コンパイラ `-e` に相当）で明示指定する（kb-kotlin-native）。
            executable("konpeCoreDemo") {
                entryPoint = "app.konpeto.konpetools.core.demo.main"
            }
        }
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
