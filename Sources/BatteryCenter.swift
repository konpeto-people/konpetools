import AppKit
import IOKit.ps
import KonpeToolsCore

/// バッテリー稼働時間サブステータスアイテム（M12）。
///
/// IOKit の旧電源情報 API（`IOPSCopyPowerSourcesInfo` 系。ドキュメント上 deprecated だが
/// ヘッダに指定はなく動作する — 廃止されたら AppleSmartBattery IORegistry 直接読みへ、
/// plan のリスク欄）で internal 電源を読み、表示規則は Core の `BatteryDisplay` 純関数。
/// 更新は `IOPSNotificationCreateRunLoopSource` の**イベント駆動**（抜去・充電状態・
/// 分刻みの推定更新で飛ぶ。ponytail: ポーリングは持たせない。表示が古いと実機で
/// 分かったら 60s タイマーを併設する）。
/// 設定「メニューバー表示」OFF・バッテリー無し機械ではアイテムを非表示にする。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class BatteryCenter: Utility, @unchecked Sendable {
    let id = "battery-menubar"
    let displayName = "バッテリー稼働時間"

    private let settings: AppSettings
    private var statusItem: NSStatusItem?
    /// メイン RunLoop に載せた通知ソース（生存確認用に保持）。
    private var notificationSource: CFRunLoopSource?

    init(settings: AppSettings) {
        self.settings = settings
    }

    /// サブステータスアイテムを作り、電源イベント購読を開始して初回表示を出す。
    func start() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        statusItem = item
        // コールバックは C 関数 pointer なので self を context で回す（center は常駐）。
        let source = IOPSNotificationCreateRunLoopSource({ context in
            guard let context else { return }
            let center = Unmanaged<BatteryCenter>.fromOpaque(context).takeUnretainedValue()
            DispatchQueue.main.async { center.refresh() }
        }, Unmanaged.passUnretained(self).toOpaque()).takeRetainedValue()
        notificationSource = source
        CFRunLoopAddSource(CFRunLoopGetMain(), source, .defaultMode)
        refresh()
    }

    /// 設定値と実測から表示を作り直す（起動時・電源イベント・トグル後から呼ぶ）。
    /// 設定 OFF やバッテリー無しはアイテムごと隠す。
    func refresh() {
        guard let item = statusItem else { return }
        let raw = Self.readInternalPowerSource()
        guard let display = BatteryDisplay.menuDisplay(
            hasBattery: raw.hasBattery, isOnBattery: raw.isOnBattery,
            isCharging: raw.isCharging, percent: raw.percent,
            remainingMinutes: raw.remainingMinutes
        ), settings.batteryMenuBarEnabled else {
            item.isVisible = false
            return
        }
        item.isVisible = true
        guard let button = item.button else { return }
        button.image = Self.icon(for: display.level)
        button.imagePosition = .imageLeading
        button.title = " \(display.text)"
    }

    // MARK: - 実測読み取り

    /// internal 電源の生値読み。キーは IOKit.ps の公開定数と同一の文字列（素直に素で読む）。
    /// 電源リストが空（デスクトップ機・バッテリー無し）は hasBattery=false。
    private static func readInternalPowerSource()
        -> (hasBattery: Bool, isOnBattery: Bool, isCharging: Bool, percent: Int?, remainingMinutes: Int?) {
        let nothing: (Bool, Bool, Bool, Int?, Int?) = (false, false, false, nil, nil)
        guard let blob = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let list = IOPSCopyPowerSourcesList(blob)?.takeRetainedValue() as? [CFTypeRef] else {
            return nothing
        }
        for ref in list {
            guard let desc = IOPSGetPowerSourceDescription(blob, ref)?.takeUnretainedValue()
                    as? [String: Any] else { continue }
            guard (desc["Name"] as? String) == "__PSInternalPowerSource" else { continue }

            let isOnBattery = (desc["PowerSourceState"] as? String) == "Battery"
            let isCharging = (desc["IsCharging"] as? Bool) ?? false

            // CurrentCapacity/MaxCapacity → パーセント（MaxCapacity=100 の機がほとんどだが割算で汎用に）。
            var percent: Int?
            if let current = desc["CurrentCapacity"] as? Int,
               let capacity = desc["MaxCapacity"] as? Int, capacity > 0 {
                percent = min(100, max(0, current * 100 / capacity))
            }
            // TimeRemaining は分。-1（未計算）や 0 は不明として扱う（Core 側が % に代替）。
            var remainingMinutes: Int?
            if let minutes = desc["TimeRemaining"] as? Int, minutes > 0 {
                remainingMinutes = minutes
            }
            return (true, isOnBattery, isCharging, percent, remainingMinutes)
        }
        return nothing
    }

    // MARK: - アイコン

    /// 残量段階 → SF Symbols のバッテリーアイコン（template。メニューバーの
    /// 明暗に自動追従）。`Core` の `BatteryDisplay.Level` からの翻訳はシェルの責任（D-11）。
    private static func icon(for level: BatteryDisplay.Level) -> NSImage? {
        let name: String
        switch level {
        case .charging: name = "battery.100.bolt"
        case .full: name = "battery.100"
        case .high: name = "battery.75"
        case .mid: name = "battery.50"
        case .low: name = "battery.25"
        case .empty: name = "battery.0"
        }
        let image = NSImage(systemSymbolName: name, accessibilityDescription: "バッテリー稼働時間")
        image?.isTemplate = true
        return image
    }
}
