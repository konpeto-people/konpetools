// KonpeTools Kotlin/Native 再構築（P0 足場・司会専用ファイル）。
// 単一ターゲット `macosArm64`・外部依存ゼロ（doc/feasibility-kotlin-native.md / doc/plan-kotlin-native-migration.md）。
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // 解決先は mavenCentral のみ。依存ロック（gradle.lockfile）・監査は P2 で導入する。
    repositories {
        mavenCentral()
    }
}

rootProject.name = "konpetools-kmp"

// 所有権は plan の分担表どおり: core=A / bind=B / ui=C / 結合 shell=司会（P2 で新設）
include(
    ":core",
    ":bind",
    ":ui",
    ":shell",
)
