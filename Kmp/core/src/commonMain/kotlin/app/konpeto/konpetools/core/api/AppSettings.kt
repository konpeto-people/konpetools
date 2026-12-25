package app.konpeto.konpetools.core.api

/**
 * 保存場所・件数上限・ポーリング間隔などの設定（Swift `AppSettings` の契約写し）。
 *
 * 生整数のショートカット値もここに持つが、その数値が何を意味するか（Carbon 等）は
 * シェルの解釈に委ねる（D-11 — Core に OS 固有の型・定数を漏らさない）。
 * 壊れた値が読み込まれても clamp で救い、落ちない（常駐アプリは起動が最優先）。
 * 値の読み書きは即 [KeyValueStore] に反映される（OK ボタン方式にしない）。
 *
 * 恒久化の穴は [KeyValueStore] 経由（macOS 実装 = CFPreferences 直叩きをシェル側が注入。
 * テストではメモリ実装を注入して実設定を汚さない）。
 */
class AppSettings(private val store: KeyValueStore) {

    // MARK: - 件数上限

    /** 履歴件数上限。既定 [defaultMaxHistoryCount]。[maxHistoryCountRange] に clamp。 */
    var maxHistoryCount: Int
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    // MARK: - ポーリング間隔

    /** ペーストボードポーリング間隔（秒）。既定 [defaultPollInterval]。[pollIntervalRange] に clamp。 */
    var pollInterval: Double
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    // MARK: - ショートカット（生整数。解釈はシェル — D-11）

    /** ショートカットの key code（プラットフォーム側の生値）。未設定なら null（シェルが既定を使う）。 */
    var shortcutKeyCode: UInt?
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    /** ショートカットの修飾キー（プラットフォーム側の生値）。未設定なら null。 */
    var shortcutModifiers: UInt?
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    /** ショートカットの表示文字列（例 "⌥⌘V"）。メニューや録音コントロールの再表示用で、意味は持たせない。 */
    var shortcutDisplay: String?
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    /** ショートカットのユーザー設定を消して「未設定（= シェルの既定）」に戻す。 */
    fun clearShortcut() {
        TODO("P1-A")
    }

    // MARK: - タイルの振る舞い

    /** タイル済みウィンドウをドラッグしたときタイル前サイズへ戻すか。既定 true。 */
    var tilingDragRestoreEnabled: Boolean
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    /** 診断ログ（diag.log）を書くか。既定 false。ON の間だけシェル側ログがファイルへ追記する。 */
    var debugLogEnabled: Boolean
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    // MARK: - バッテリー稼働時間表示

    /** バッテリー稼働時間をメニューバーに表示するか。既定 true。バッテリーが無い機械では値に関係なく非表示。 */
    var batteryMenuBarEnabled: Boolean
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    // MARK: - プレゼンツール（設定は次回起動時に効く）

    /** リッスンポート。既定 [PresentationDefaults.port]。[PresentationDefaults.portRange] に clamp。 */
    var presentationPort: Int
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    /**
     * base URL の手入力上書き。空・未設定なら null = 自動（LAN IP）。
     * 末尾 `/` は混入防止で落として持つ（QR が `//p/` になった実測の回帰）。
     */
    var presentationBaseURLOverride: String?
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    /** メニュー起動時に司会画面を localhost で自動で開くか。既定 true。 */
    var presentationAutoOpenHost: Boolean
        get() = TODO("P1-A")
        set(value) { TODO("P1-A") }

    // MARK: - per-id ユーザー上書きショートカット（タイル等。生値のみ — D-11）

    /**
     * 機能ごとのユーザー設定ショートカット（生値 3 つ）。未設定なら null（シェルが既定を使う）。
     * id はモジュール側の安定識別子（例 `"tile-left"`）。keyCode/modifiers の意味はシェル次第。
     */
    fun userShortcut(id: String): UserShortcut? {
        TODO("P1-A")
    }

    /** ユーザー設定ショートカットを書き込む（3 値揃って初めて「設定済み」になる）。 */
    fun setUserShortcut(id: String, keyCode: UInt, modifiers: UInt, display: String) {
        TODO("P1-A")
    }

    /** ユーザー設定を消して「未設定（= シェルの既定）」に戻す。 */
    fun clearUserShortcut(id: String) {
        TODO("P1-A")
    }

    /** per-id ショートカットの生値 3 つ組。 */
    data class UserShortcut(val keyCode: UInt, val modifiers: UInt, val display: String)

    companion object {
        // MARK: 既定値（プラットフォーム中立のもの。集約置き — AGENTS.md）

        /** 履歴件数上限の既定値。JSON 全書き換え（D-4）が苦しくならない程度の余裕。 */
        const val DEFAULT_MAX_HISTORY_COUNT: Int = 200

        /** 履歴件数上限のユーザー設定可能域。**下限 1**（M3 実機で下限 10 クランプが不評だった）。 */
        val MAX_HISTORY_COUNT_RANGE: IntRange = 1..2000

        /** ペーストボードポーリング間隔の設定可能域（秒）。既定値を含む。 */
        val POLL_INTERVAL_RANGE: ClosedFloatingPointRange<Double> = 0.2..5.0

        /** ペーストボードポーリング間隔の既定値（D-5。実証済みの 0.5s）。 */
        const val DEFAULT_POLL_INTERVAL: Double = 0.5

        /** ドラッグ時浮元サイズ復帰の既定値。甜品として既定 ON。 */
        const val DEFAULT_TILING_DRAG_RESTORE_ENABLED: Boolean = true

        /** 診断ログ（diag.log）の既定値。通常は書かない。 */
        const val DEFAULT_DEBUG_LOG_ENABLED: Boolean = false

        /** バッテリー稼働時間メニューバー表示の既定値。甜品として既定 ON。 */
        const val DEFAULT_BATTERY_MENU_BAR_ENABLED: Boolean = true

        /** プレゼンツール メニュー起動時の司会画面自動 open の既定値。 */
        const val DEFAULT_PRESENTATION_AUTO_OPEN_HOST: Boolean = true

        /**
         * バッテリー表示のフォールバックポーリング間隔（秒）。主経路の IOPS 通知が
         * Apple Silicon で不達のため実質これが表示ラグを決める（1s・kb-battery-menubar）。
         */
        const val DEFAULT_BATTERY_POLL_INTERVAL: Double = 1.0

        /** 「最大容量」のシステム情報直接取得の間隔（秒）。`system_profiler` 起動が要るため長く取る。 */
        const val DEFAULT_BATTERY_HEALTH_REFRESH_INTERVAL: Double = 600.0

        /** アップデート確認ポーリング間隔（秒）。1 日 1 回 + メニュー手動確認。 */
        const val DEFAULT_UPDATE_CHECK_INTERVAL: Double = 24.0 * 60.0 * 60.0

        /** 履歴ファイル名（JSON 1 ファイル。D-4）。 */
        const val HISTORY_FILE_NAME: String = "history.json"

        /** アプリデータ標準ディレクトリ `<userHome>/Library/Application Support/KonpeTools`。 */
        fun defaultSupportDirectory(userHome: String): String =
            "$userHome/Library/Application Support/KonpeTools"
    }
}
