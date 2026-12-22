import Foundation

/// 保存場所・件数上限・ポーリング間隔などの設定。**UserDefaults ベースのユーザー上書き対応**（M3）。
///
/// 生整数のショートカット値もここに持つが、その数値が何を意味するか（Carbon 等）は
/// シェルの解釈に委ねる（D-11 — Core に OS 固有の型・定数を漏らさない）。
/// 壊れた値が読み込まれても clamp で救い、落ちない（常駐アプリは起動が最優先）。
/// 値の読み書きは即 UserDefaults に反映される（OK ボタン方式にしない）。
///
/// `UserDefaults` は実態スレッドセーフだが型としては Sendable でないため、unchecked で宣言する。
public struct AppSettings: @unchecked Sendable {
    /// UserDefaults のキー（bundle ID スコープ内の素朴なキー。プレフィックスは付けず素で）。
    private enum Key {
        static let maxHistoryCount = "maxHistoryCount"
        static let pollInterval = "pollInterval"
        static let shortcutKeyCode = "shortcutKeyCode"
        static let shortcutModifiers = "shortcutModifiers"
        static let shortcutDisplay = "shortcutDisplay"
        static let tilingDragRestoreEnabled = "tilingDragRestoreEnabled"
        static let debugLogEnabled = "debugLogEnabled"
        static let batteryMenuBarEnabled = "batteryMenuBarEnabled"
        static let presentationPort = "presentationPort"
        static let presentationBaseURL = "presentationBaseURL"
        static let presentationAutosaveEnabled = "presentationAutosaveEnabled"
        static let presentationAutoOpenHost = "presentationAutoOpenHost"
    }

    private let defaults: UserDefaults

    /// - Parameter defaults: 注入可能な UserDefaults。テストでは suiteName 注入で実設定を汚さない。
    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    // MARK: - 件数上限

    /// 履歴件数上限。既定 `defaultMaxHistoryCount`。`maxHistoryCountRange` に clamp。
    /// （下限 1 — M3 実機で「5 に変えても反映されない」となった原因は旧下限 10 のクランプ。
    /// 検証で触りやすいよう小さい値を許す。実害ある値でもない）
    ///
    /// 以下すべて `nonmutating set` — 実体は参照型 UserDefaults への書込で、
    /// struct 自身は不変（`let settings` からでも上書きできるようにするため）。
    public var maxHistoryCount: Int {
        get {
            let raw = defaults.object(forKey: Key.maxHistoryCount) as? Int
            return clamp(raw ?? Self.defaultMaxHistoryCount, Self.maxHistoryCountRange)
        }
        nonmutating set { defaults.set(clamp(newValue, Self.maxHistoryCountRange), forKey: Key.maxHistoryCount) }
    }

    // MARK: - ポーリング間隔

    /// ペーストボードポーリング間隔（秒）。既定 `defaultPollInterval`。`pollIntervalRange` に clamp。
    public var pollInterval: TimeInterval {
        get {
            let raw = defaults.object(forKey: Key.pollInterval) as? Double
            return clamp(raw ?? Self.defaultPollInterval, Self.pollIntervalRange)
        }
        nonmutating set { defaults.set(clamp(newValue, Self.pollIntervalRange), forKey: Key.pollInterval) }
    }

    // MARK: - ショートカット（生整数。解釈はシェル — D-11）

    /// ショートカットの key code（プラットフォーム側の生値）。未設定なら nil（シェルが既定を使う）。
    public var shortcutKeyCode: UInt32? {
        get { uint32(forKey: Key.shortcutKeyCode) }
        nonmutating set { setUint32(newValue, forKey: Key.shortcutKeyCode) }
    }

    /// ショートカットの修飾キー（プラットフォーム側の生値）。未設定なら nil。
    public var shortcutModifiers: UInt32? {
        get { uint32(forKey: Key.shortcutModifiers) }
        nonmutating set { setUint32(newValue, forKey: Key.shortcutModifiers) }
    }

    /// ショートカットの表示文字列（例 "⌥⌘V"）。メニューや録音コントロールの再表示用で、意味は持たせない。
    public var shortcutDisplay: String? {
        get { defaults.string(forKey: Key.shortcutDisplay) }
        nonmutating set { defaults.set(newValue, forKey: Key.shortcutDisplay) }
    }

    /// ショートカットのユーザー設定を消して「未設定（= シェルの既定）」に戻す。
    public func clearShortcut() {
        defaults.removeObject(forKey: Key.shortcutKeyCode)
        defaults.removeObject(forKey: Key.shortcutModifiers)
        defaults.removeObject(forKey: Key.shortcutDisplay)
    }

    // MARK: - タイルの振る舞い

    /// タイル済みウィンドウをドラッグしたときタイル前サイズへ戻すか（設定 UI のチェック、M10）。
    /// 既定 true。読み取りは `TilingCenter` が行う（値読み取り型で反映口クロージャ不要）。
    public var tilingDragRestoreEnabled: Bool {
        get { (defaults.object(forKey: Key.tilingDragRestoreEnabled) as? Bool) ?? Self.defaultTilingDragRestoreEnabled }
        nonmutating set { defaults.set(newValue, forKey: Key.tilingDragRestoreEnabled) }
    }

    /// 診断ログ（diag.log）を書くか（設定 UI「ヘルプ」タブのデバッグスイッチ、M11）。
    /// 既定 false。ON の間だけ `DiagLog` がファイルへ追記する。
    public var debugLogEnabled: Bool {
        get { (defaults.object(forKey: Key.debugLogEnabled) as? Bool) ?? Self.defaultDebugLogEnabled }
        nonmutating set { defaults.set(newValue, forKey: Key.debugLogEnabled) }
    }

    // MARK: - バッテリー稼働時間表示

    /// バッテリー稼働時間をメニューバーに表示するか（メニュー「メニューバー表示」、M12）。
    /// 既定 true。バッテリーが無い機械では値に関係なく非表示（`BatteryDisplay` が nil）。
    public var batteryMenuBarEnabled: Bool {
        get { (defaults.object(forKey: Key.batteryMenuBarEnabled) as? Bool) ?? Self.defaultBatteryMenuBarEnabled }
        nonmutating set { defaults.set(newValue, forKey: Key.batteryMenuBarEnabled) }
    }

    // MARK: - プレゼンツール（M17・D-18。設定は次回起動時に効く）

    /// リッスンポート。既定 `PresentationDefaults.port`（8787）。`PresentationDefaults.portRange` に clamp。
    public var presentationPort: Int {
        get {
            let raw = defaults.object(forKey: Key.presentationPort) as? Int
            return clamp(raw ?? PresentationDefaults.port, PresentationDefaults.portRange)
        }
        nonmutating set { defaults.set(clamp(newValue, PresentationDefaults.portRange), forKey: Key.presentationPort) }
    }

    /// base URL の手入力上書き（`PUBLIC_BASE_URL` の GUI 版）。空・未設定なら nil = 自動（LAN IP）。
    /// 末尾 `/` は混入防止で落として持つ（QR が `//p/` になった実測の回帰）
    public var presentationBaseURLOverride: String? {
        get {
            let raw = defaults.string(forKey: Key.presentationBaseURL)?
                .trimmingCharacters(in: .whitespaces)
                .replacingOccurrences(of: "/+$", with: "", options: .regularExpression)
            return (raw?.isEmpty ?? true) ? nil : raw
        }
        nonmutating set {
            let trimmed = (newValue ?? "").trimmingCharacters(in: .whitespaces)
                .replacingOccurrences(of: "/+$", with: "", options: .regularExpression)
            if trimmed.isEmpty { defaults.removeObject(forKey: Key.presentationBaseURL) }
            else { defaults.set(trimmed, forKey: Key.presentationBaseURL) }
        }
    }

    /// autosave を書くか。既定 true。OFF でも終了前「いま保存」はできる（設定の意図は自動保存の抑止）
    public var presentationAutosaveEnabled: Bool {
        get { (defaults.object(forKey: Key.presentationAutosaveEnabled) as? Bool) ?? Self.defaultPresentationAutosaveEnabled }
        nonmutating set { defaults.set(newValue, forKey: Key.presentationAutosaveEnabled) }
    }

    /// メニュー起動時に司会画面を localhost で自動で開くか（D-18）。既定 true
    public var presentationAutoOpenHost: Bool {
        get { (defaults.object(forKey: Key.presentationAutoOpenHost) as? Bool) ?? Self.defaultPresentationAutoOpenHost }
        nonmutating set { defaults.set(newValue, forKey: Key.presentationAutoOpenHost) }
    }

    // MARK: - per-id ユーザー上書きショートカット（M6・タイル等。生値のみ — D-11）

    /// 機能ごとのユーザー設定ショートカット（生値 3 つ）。未設定なら nil（シェルが既定を使う）。
    /// id はモジュール側の安定識別子（例 `"tile-left"`）。keyCode/modifiers の意味はシェル次第。
    public func userShortcut(id: String)
        -> (keyCode: UInt32, modifiers: UInt32, display: String)? {
        guard let keyCode = uint32(forKey: userKey(id, "keyCode")),
              let modifiers = uint32(forKey: userKey(id, "modifiers")),
              let display = defaults.string(forKey: userKey(id, "display")) else {
            return nil
        }
        return (keyCode, modifiers, display)
    }

    /// ユーザー設定ショートカットを書き込む（3 値揃って初めて「設定済み」になる）。
    public func setUserShortcut(id: String, keyCode: UInt32, modifiers: UInt32, display: String) {
        setUint32(keyCode, forKey: userKey(id, "keyCode"))
        setUint32(modifiers, forKey: userKey(id, "modifiers"))
        defaults.set(display, forKey: userKey(id, "display"))
    }

    /// ユーザー設定を消して「未設定（= シェルの既定）」に戻す。
    public func clearUserShortcut(id: String) {
        defaults.removeObject(forKey: userKey(id, "keyCode"))
        defaults.removeObject(forKey: userKey(id, "modifiers"))
        defaults.removeObject(forKey: userKey(id, "display"))
    }

    private func userKey(_ id: String, _ field: String) -> String {
        "shortcut.\(id).\(field)"
    }

    // MARK: - 補助

    private func clamp<T: Comparable>(_ value: T, _ range: ClosedRange<T>) -> T {
        min(max(value, range.lowerBound), range.upperBound)
    }

    /// 負数・型壊れ・範囲外は nil（= 未設定扱い）として救う。
    private func uint32(forKey key: String) -> UInt32? {
        guard let raw = defaults.object(forKey: key) as? Int, raw >= 0 else { return nil }
        return UInt32(exactly: raw)
    }

    private func setUint32(_ value: UInt32?, forKey key: String) {
        if let value {
            defaults.set(Int(value), forKey: key)
        } else {
            defaults.removeObject(forKey: key)
        }
    }
}

// MARK: - 既定値（プラットフォーム中立のもの。集約置き — AGENTS.md）

extension AppSettings {
    /// 履歴件数上限の既定値。JSON 全書き換え（D-4）が苦しくならない程度の余裕。
    public static let defaultMaxHistoryCount = 200

    /// 履歴件数上限のユーザー設定可能域。**散在リテラル禁止（AGENTS.md）の集約置き** —
    /// clamp（getter/setter）と設定 UI（stepper・手動 clamp）の双方がここを参照する。
    public static let maxHistoryCountRange: ClosedRange<Int> = 1...2000

    /// ペーストボードポーリング間隔の設定可能域（秒）。既定値 `defaultPollInterval` を含む。
    public static let pollIntervalRange: ClosedRange<TimeInterval> = 0.2...5.0

    /// ペーストボードポーリング間隔の既定値（D-5。実証済みの 0.5s）。
    public static let defaultPollInterval: TimeInterval = 0.5

    /// ドラッグ時浮元サイズ復帰の既定値（M10）。甜品として既定 ON。
    public static let defaultTilingDragRestoreEnabled = true

    /// 診断ログ（diag.log）の既定値（M11）。通常は書かない。
    public static let defaultDebugLogEnabled = false

    /// バッテリー稼働時間メニューバー表示の既定値（M12）。甜品として既定 ON。
    public static let defaultBatteryMenuBarEnabled = true

    /// プレゼンツール autosave の既定値（M17）。会場では落ちるわけにいかないので ON。
    public static let defaultPresentationAutosaveEnabled = true

    /// プレゼンツール メニュー起動時の司会画面自動 open の既定値（M17・D-18）。
    public static let defaultPresentationAutoOpenHost = true

    /// バッテリー表示のフォールバックポーリング間隔（秒、M12/M14）。主経路は IOPS 通知だが、
    /// Apple Silicon では通知がサードパーティに不達（M12 実測）なので実質このポーリングが
    /// 表示ラグを決める。5s の時点充電中 ⚡ の遅れがユーザー体感でラグ（M14 指摘）のため
    /// 0.5s まで下げたが、M15 完了後の実機運用で「もう少し長くできる」との要望により 1s に
    /// 緩和（ラグ ≤1s で体感ラグなし・ウェイクアップ半減）。IORegistry 辞書 1 件の読み取りは
    /// クリップボードポーリングより安い（kb-battery-menubar 実測）。
    public static let defaultBatteryPollInterval: TimeInterval = 1

    /// 「最大容量」のシステム情報直接取得の間隔（秒、M13）。Apple の表示値は内部平滑化で
    /// ほぼ動かず、取得に `system_profiler` のプロセス起動（数百 ms 〜 数秒）が要るため
    /// 残量ポーリングとは別に長く取る（`BatteryCenter` が使用）。
    public static let defaultBatteryHealthRefreshInterval: TimeInterval = 600

    /// アップデート確認ポーリング間隔（秒、R6）。1 日 1 回 + メニュー手動確認。
    /// 認証なし GitHub API の rate limit（60/h/IP）に対して桁違いに余裕のある頻度。
    public static let defaultUpdateCheckInterval: TimeInterval = 24 * 60 * 60

    /// 履歴ファイル名（JSON 1 ファイル。D-4）。
    public static let historyFileName = "history.json"

    /// アプリデータ標準ディレクトリ `~/Library/Application Support/KonpeTools`。
    /// テストでは専用の一時ディレクトリを注入してここは使わない。
    public static func defaultSupportDirectory(fileManager: FileManager = .default) -> URL {
        let base = fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fileManager.homeDirectoryForCurrentUser
        return base.appendingPathComponent("KonpeTools", isDirectory: true)
    }
}
