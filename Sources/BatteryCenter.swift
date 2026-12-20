import AppKit
import IOKit
import IOKit.ps
import KonpeToolsCore

/// バッテリー稼働時間サブステータスアイテム（M12）。
///
/// 読み取りは**二段構え**:
/// 1. 旧電源情報 API（`IOPSCopyPowerSourcesInfo` 系。ドキュメント上 deprecated だが
///    ヘッダに指定はなく動作する）で internal 電源を探す。
/// 2. **Apple Silicon では 1 が空を返す実報がある**（搭載 MacBook で何も出なかった —
///    doc/kb-battery-menubar.md）ため、`AppleSmartBattery` IORegistry を直接読む。
/// 更新は IOPS 通知 + 60s フォールバックポーリング（`defaultBatteryPollInterval`。
/// 通知が飛ぶ環境でも無駄の少ない間隔）。表示規則は Core の `BatteryDisplay` 純関数。
/// 設定タブ「メニューバー表示」OFF・バッテリー無し機械ではアイテムを非表示にする。
/// メインスレッドからのみ触る前提（`@unchecked Sendable`）。
final class BatteryCenter: Utility, @unchecked Sendable {
    let id = "battery-menubar"
    let displayName = "バッテリー稼働時間"

    /// 電源実測の生値。hasBattery=false なら「出すものなし」（非表示）。
    private struct Reading {
        var hasBattery = false
        var isOnBattery = false
        var isCharging = false
        var percent: Int?
        var remainingMinutes: Int?
    }

    private let settings: AppSettings
    private var statusItem: NSStatusItem?
    /// メイン RunLoop に載せた通知ソース（生存確認用に保持）。
    private var notificationSource: CFRunLoopSource?
    private var pollTimer: Timer?

    init(settings: AppSettings) {
        self.settings = settings
    }

    /// サブステータスアイテムを作り、通知購読とフォールバックポーリングを開始して
    /// 初回表示を出す。
    func start() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        statusItem = item
        // IOPS 通知: プラグ/抜去/充電状態・分刻みの推定更新で飛ぶ（飛ぶ環境なら即反映）。
        // コールバックは C 関数 pointer なので context で self を回す（center は常駐）。
        let source = IOPSNotificationCreateRunLoopSource({ context in
            guard let context else { return }
            let center = Unmanaged<BatteryCenter>.fromOpaque(context).takeUnretainedValue()
            DispatchQueue.main.async { center.refresh() }
        }, Unmanaged.passUnretained(self).toOpaque()).takeRetainedValue()
        notificationSource = source
        CFRunLoopAddSource(CFRunLoopGetMain(), source, .defaultMode)
        // ponytail: 60s 保険のポーリング。通知だけで足りることが実機で確認できたら外す。
        pollTimer = Timer.scheduledTimer(withTimeInterval: AppSettings.defaultBatteryPollInterval,
                                         repeats: true) { [weak self] _ in
            self?.refresh()
        }
        refresh()
    }

    /// 設定値と実測から表示を作り直す（起動時・電源イベント・ポーリング・トグル後から呼ぶ）。
    /// 設定 OFF やバッテリー無しはアイテムごと隠す。
    func refresh() {
        guard let item = statusItem else { return }
        let raw = Self.read()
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

    // MARK: - 実測読み取り（二段構え）

    private static func read() -> Reading {
        readViaIOPS() ?? readViaAppleSmartBattery() ?? Reading()
    }

    /// 旧電源情報 API で internal 電源を探す。リストが空・internal 無しは nil
    /// （フォールバックへ回る）。キーは IOKit.ps の公開定数と同一の文字列（素で読む）。
    private static func readViaIOPS() -> Reading? {
        guard let blob = IOPSCopyPowerSourcesInfo()?.takeRetainedValue(),
              let list = IOPSCopyPowerSourcesList(blob)?.takeRetainedValue() as? [CFTypeRef] else {
            return nil
        }
        for ref in list {
            guard let desc = IOPSGetPowerSourceDescription(blob, ref)?.takeUnretainedValue()
                    as? [String: Any],
                  (desc["Name"] as? String) == "__PSInternalPowerSource" else { continue }
            var reading = Reading()
            reading.hasBattery = true
            reading.isOnBattery = (desc["PowerSourceState"] as? String) == "Battery"
            reading.isCharging = (desc["IsCharging"] as? Bool) ?? false
            reading.percent = percent(current: desc["CurrentCapacity"], capacity: desc["MaxCapacity"])
            if let minutes = desc["TimeRemaining"] as? Int, minutes > 0 {
                reading.remainingMinutes = minutes
            }
            return reading
        }
        return nil
    }

    /// `AppleSmartBattery` IORegistry 直接読み（Apple Silicon 向けの主経路になる機がある）。
    /// Intel は CurrentCapacity が mAh で MaxCapacity との割算、Apple Silicon は既に
    /// パーセント（MaxCapacity=100）なので同じ式で両対応になる。
    private static func readViaAppleSmartBattery() -> Reading? {
        let service = IOServiceGetMatchingService(kIOMainPortDefault, IOServiceMatching("AppleSmartBattery"))
        guard service != 0 else { return nil }
        defer { IOObjectRelease(service) }
        var propsRef: Unmanaged<CFMutableDictionary>?
        guard IORegistryEntryCreateCFProperties(service, &propsRef, kCFAllocatorDefault, 0) == KERN_SUCCESS,
              let props = propsRef?.takeRetainedValue() as? [String: Any] else { return nil }

        // デスクトップ機はノードだけ存在して BatteryInstalled=No（開発機で実測）。
        var reading = Reading()
        reading.hasBattery = (props["BatteryInstalled"] as? Bool) ?? true
        guard reading.hasBattery else { return reading }
        reading.isCharging = (props["IsCharging"] as? Bool) ?? false
        reading.isOnBattery = !((props["ExternalConnected"] as? Bool) ?? false)
        reading.percent = percent(current: props["CurrentCapacity"], capacity: props["MaxCapacity"])
        // TimeRemaining は分。-1（未計算）や 0 は不明として扱う（Core 側が % に代替）。
        if let minutes = props["TimeRemaining"] as? Int, minutes > 0 {
            reading.remainingMinutes = minutes
        }
        return reading
    }

    /// CurrentCapacity/MaxCapacity → パーセント（0...100 に収める）。
    private static func percent(current: Any?, capacity: Any?) -> Int? {
        guard let current = current as? Int else { return nil }
        if let capacity = capacity as? Int, capacity > 0 {
            return min(100, max(0, current * 100 / capacity))
        }
        return (0...100).contains(current) ? current : nil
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
