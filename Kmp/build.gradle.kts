// ルートはプラグイン解決だけ担う。モジュール固有の設定は各 build.gradle.kts（所有モジュール側の責任）。
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
}
