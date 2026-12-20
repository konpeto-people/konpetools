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
/// アイコンはパーセントの数字を焼いた自作描画（`icon(percent:)`）。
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
        var minutesToFull: Int?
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
            remainingMinutes: raw.remainingMinutes, minutesToFull: raw.minutesToFull
        ), settings.batteryMenuBarEnabled else {
            item.isVisible = false
            return
        }
        item.isVisible = true
        guard let button = item.button else { return }
        // パーセントはアイコン（電池マーク内の数字）が担い、テキストは残り時間等だけ。
        button.image = Self.icon(percent: display.percent, isCharging: display.isCharging)
        button.imagePosition = display.text.isEmpty ? .imageOnly : .imageLeading
        button.title = display.text.isEmpty ? "" : " \(display.text)"
    }

    // MARK: - 実測読み取り（二段構え）

    private static func read() -> Reading {
        var reading = readViaIOPS() ?? readViaAppleSmartBattery() ?? Reading()
        // 残り時間はシステム統一推定（`pmset -g batt` と同じ系）を優先する。
        // registry 素の TimeRemaining は実機で 4:53 vs pmset 3:47 と 1 時間近く強気に
        // 出た（kb-battery-menubar）。システム推定が不明な時だけ素値に残る。
        if reading.isOnBattery, let system = systemRemainingMinutes() {
            reading.remainingMinutes = system
        }
        return reading
    }

    /// システム全体の残り時間推定（分）。充電中/不明時は負値（-1 不明 / -2 無制限）なので nil。
    /// 単位は分の仕様だが、常識域（24h）超は秒とみなして換算する（ponytail: 実機で
    /// おかしければここで疑う）。
    private static func systemRemainingMinutes() -> Int? {
        let raw = Int(IOPSGetTimeRemainingEstimate())
        guard raw > 0 else { return nil }
        return raw <= 1440 ? raw : raw / 60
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
            if let minutes = desc["TimeToFull"] as? Int, minutes > 0 {
                reading.minutesToFull = minutes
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
        // 充電完了予測。AvgTimeToFull の単位・妥当性は機種でブレるため常識域（6 時間以内）
        // を超えたら不明に落とす（実機で「出てない/変」なら kb-battery-menubar の単位疑い）。
        if let minutes = props["AvgTimeToFull"] as? Int, (1...360).contains(minutes) {
            reading.minutesToFull = minutes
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

    /// 電池マーク内にパーセントの数字を焼いたバッテリーアイコン（ユーザー要望 2026-12-20）。
    /// 数字入りバッテリーは SF Symbols に無いので**自作 template 画像**（tileDiagram と
    /// 同じ drawingHandler 方式。メニューバーの明暗に自動追従）。
    /// 改訂履歴: 初版（薄塗りバー＋素の数字）は「バーが見えない」実機指摘 — 公式風に見た目を
    /// 寄せる（枠=濃い線・内側左から**濃い塗り**で残量、余白は空のまま）。数字は
    /// 太字 10-11pt、**一回り大きい字形で背景を抜いてから**描くので濃い塗りの上でも読める。
    /// percent 不明は枠だけ描く。充電中はキャンバス左に ⚡（SF `bolt.fill`）を追加 —
    /// 完了推定の有無に関わらず充電中の状態バッジ（ユーザー指示 2026-12-20）。
    private static func icon(percent: Int?, isCharging: Bool) -> NSImage? {
        // ⚡ 区画ぶんの幅は充電中のときだけ広げる（非充電時の横幅は無駄にしない）。
        let boltZone: CGFloat = isCharging ? 10 : 0
        let image = NSImage(size: NSSize(width: 34 + boltZone, height: 20), flipped: false) { _ in
            if isCharging {
                Self.drawBolt(in: CGRect(x: 1, y: 3.5, width: 8, height: 13))
            }
            let body = CGRect(x: 1.5 + boltZone, y: 2.5, width: 26, height: 15)
            let lineWidth: CGFloat = 1.6
            let ink = NSColor.black.withAlphaComponent(0.85)
            // +極（右出っ張り）
            ink.setFill()
            NSBezierPath(roundedRect: CGRect(x: body.maxX + 1, y: body.midY - 2.5,
                                             width: 2.4, height: 5),
                         xRadius: 1.2, yRadius: 1.2).fill()
            if let percent {
                // 残量バー（内側の左から割合分）。枠線ストロークの**半分下まで**伸ばして
                // 先に塗り、後から枠線をなぞって覆う — 枠とバーの境目を一体化させる
                // （内側へ 1.6 inset していた旧版は隙間が見えた — 実機指摘 2026-12-20）。
                // 余白は塗らない = 公式風の「見たまま残量」。塗り端は角丸で充填キャップに寄せる。
                let inner = body.insetBy(dx: lineWidth / 2, dy: lineWidth / 2)
                let ratio = CGFloat(min(100, max(0, percent))) / 100
                if ratio > 0 {
                    ink.setFill()
                    NSBezierPath(roundedRect: CGRect(x: inner.minX, y: inner.minY,
                                                     width: inner.width * ratio, height: inner.height),
                                 xRadius: 2.6, yRadius: 2.6).fill()
                }
            }
            // 枠線（最後に塗りの上からなぞるので境目が見えない）。
            let outline = NSBezierPath(roundedRect: body, xRadius: 4, yRadius: 4)
            outline.lineWidth = lineWidth
            ink.setStroke()
            outline.stroke()
            guard let percent else { return true }
            let text = "\(percent)" as NSString
            let font = NSFont.systemFont(ofSize: text.length >= 3 ? 10 : 11, weight: .bold)
            let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: NSColor.black]
            let textSize = text.size(withAttributes: attrs)
            let origin = CGPoint(x: body.midX - textSize.width / 2,
                                 y: body.midY - textSize.height / 2 + 0.6)
            // 下地ハロー: 数字より一回り大きい字形で描画先を「透明に抜く」。
            // これにより濃い残量バーの上でも数字が背景色で浮いて読める。
            // 縁の太さは +5（「もうちょい太く」実機指摘 2026-12-20）。3 桁は枠に
            // 触れないよう +4 に落とす。
            let haloFont = NSFont.systemFont(ofSize: font.pointSize + (text.length >= 3 ? 4 : 5),
                                             weight: .black)
            let halo: [NSAttributedString.Key: Any] = [.font: haloFont, .foregroundColor: NSColor.black]
            let haloSize = text.size(withAttributes: halo)
            let haloOrigin = CGPoint(x: origin.x - (haloSize.width - textSize.width) / 2,
                                     y: origin.y - (haloSize.height - textSize.height) / 2)
            let context = NSGraphicsContext.current
            context?.compositingOperation = .clear
            text.draw(at: haloOrigin, withAttributes: halo)
            context?.compositingOperation = .sourceOver
            text.draw(at: origin, withAttributes: attrs)
            return true
        }
        image.isTemplate = true
        return image
    }

    /// ⚡ の充電中バッジ（SF `bolt.fill`）。template マスクを通常コンテキストへ描画すると
    /// 黒インクになる（電池マークと同じ色・alpha も 0.85 に寄せる）。シンボル解決失敗時は
    /// 描画なし（⚡ 抜きで表示は継続）。
    private static func drawBolt(in rect: CGRect) {
        guard let symbol = NSImage(systemSymbolName: "bolt.fill", accessibilityDescription: "充電中"),
              let bolt = symbol.withSymbolConfiguration(
                  NSImage.SymbolConfiguration(pointSize: 12, weight: .bold)) else { return }
        bolt.isTemplate = true
        bolt.draw(in: rect, from: .zero, operation: .sourceOver, fraction: 0.85)
    }
}
