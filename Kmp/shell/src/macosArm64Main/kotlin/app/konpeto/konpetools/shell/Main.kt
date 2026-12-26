// :shell 結合本体の入口（所有: 司会・P2）。
// P2 の結線順は現行 Swift 版の機能依存と同じ（plan-kotlin-native-migration P2）:
//   クリップボード記録 → ホットキー → 履歴パネル+⌘V → タイル → バッテリー → 設定
//   → LaunchAgent/Updater → プレゼンサーバ
// 3 体の参加はパッケージ単位 path 排他（shell/build.gradle.kts のコメント参照）。
package app.konpeto.konpetools.shell

import app.konpeto.konpetools.core.api.BatteryDisplay
import app.konpeto.konpetools.shell.presentation.PresentationServe

/// 起動スモーク（P2 足場）: 3 モジュール（:core :bind :ui）を 1 つの実行ファイルに
/// 結線して link が通ることを証明する口。`:core` の純関数を実際に呼んで
/// **クロスモジュールのシンボル解決**を検証する。`:bind` `:ui` はまだデモ main しか
/// 持たないため、実 API 参照は各体の P2 ラウンド 1（`bind/system` facade・
/// `ui/components` 化）が入った時点で結線シームに置き換える。
fun main(args: Array<String>) {
    // --lt-serve は GUI と独立のサーバモード（A 結線依頼どおり。exitProcess で終わるため返らない）
    if ("--lt-serve" in args) {
        PresentationServe.run(args.toList()) // Nothing を返す（exitProcess で終わる）
    }
    println("konpe-shell: bootstrap ok")
    // :core 解決の証左 — 純ロジックを shell 側から呼ぶ（本番ではバッテリー表示がここを通る）
    println("konpe-shell: core probe BatteryDisplay.duration(75)=${BatteryDisplay.duration(75)}")
    // TODO(P2-B): bind facade 経由でホットキー一元管理（HotKeyCenter 相当）を結線
    // TODO(P2-C): ui コンポーネント経由でステータスメニュー/設定窓/履歴窓を結線
    // TODO(P2-A): presentation（--lt-serve / SSE / funnel）を結線
    // TODO(P2): NSApplication(.accessory) 常駐ループ（ラウンド2 の教訓: GUI セッション接続は
    // NSApplication 起動が唯一確実 — kb-kotlin-native §7）
    println("konpe-shell: exiting cleanly")
}
