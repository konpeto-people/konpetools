// :shell — 結合本体（所有: 司会・P2）。core+bind+ui を結線して常駐アプリにする。
// 3 体の参加は**パッケージ単位 path 排他**（plan P2 追加取り決め）:
//   shell/            … 司会専用（main・結線シーム・登録センター）
//   shell/presentation/ … A（プレゼンロジック / SSE / funnel / --lt-serve）
//   shell/system/     … B（AX タイル / IOKit バッテリー / LaunchAgent / ホットキー一元管理）
//   shell/uimods/     … C（設定窓 / 履歴パネル / メニュー出稿の結線）
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    macosArm64 {
        binaries {
            // 本番相当の実行ファイル。バンドル化（.app）は GUI セッションの正式署名経路で
            // scripts/kn-bundle.sh を :shell 対応させるのが P2-P3 の司会タスク。
            executable("konpeShell") {
                entryPoint = "app.konpeto.konpetools.shell.main"
            }
        }
    }

    sourceSets {
        named("macosArm64Main") {
            dependencies {
                // 依存方向は shell → {core, bind, ui} の一方向のみ（D-7 の模倣）。
                implementation(project(":core"))
                implementation(project(":bind"))
                implementation(project(":ui"))
            }
        }
    }
}
