package app.konpeto.konpetools.core.api

/**
 * KonpeTools に差し込む機能の登録単位（Swift `Utility` の契約写し）。
 *
 * 実装はシェル（AppKit 側）が行い、Core は登録の形だけを定義する。
 * メニュー・ホットキー・設定の出稿単位であり、モジュール同士が直接 import しない
 * ための境界にもなる（D-9）。
 */
interface Utility {
    /** 設定保存などに使う安定識別子（例: `"clipboard-history"`）。表示名が変わっても変えない。 */
    val id: String

    /** メニューバーに出す表示名。 */
    val displayName: String
}
