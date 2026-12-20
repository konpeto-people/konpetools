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
/// クリックで情報メニューを開く（M13: 最大容量 %・充電中ならワット数。行の組み立ては
/// Core の `BatteryDisplay.menuInfo` 純関数）。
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
        /// 最大容量 %（満充電容量÷設計容量・M13）。registry にのみ存在。
        var healthPercent: Int?
        /// クリックメニューのワット計算用（registry のみ）。
        var voltageMillivolts: Int?
        var amperageMilliamps: Int?
    }

    private let settings: AppSettings
    private var statusItem: NSStatusItem?
    /// クリックメニューの情報行（M13）。action なし＝自動グレーのインフォ表示。
    /// refresh ごとにメニューを作り直すと**開いているメニューが閉じる**ため、
    /// メニューは start 時に 1 回だけ付け、ここでは title / isHidden だけ書き換える。
    private let menuHealthItem = NSMenuItem(title: "", action: nil, keyEquivalent: "")
    private let menuPowerItem = NSMenuItem(title: "", action: nil, keyEquivalent: "")
    /// メイン RunLoop に載せた通知ソース（生存確認用に保持）。
    private var notificationSource: CFRunLoopSource?
    private var pollTimer: Timer?
    /// 前回表示内容のキー（M14）。0.5s ポーリングで無変化時にアイコンを再生成しないための
    /// ガード用。非表示の時は空欄に落とす（次回表示時に必ず一度描き直すため）。
    private var lastShownKey: String?
    /// システム情報が表示している「最大容量」%（M13）。IOKit フィールドの割り算では
    /// 再現できない Apple 内部平滑値なので、`system_profiler` から表示値そのものを拾う。
    /// ほぼ動かない値なので長間隔キャッシュ（`defaultBatteryHealthRefreshInterval`）。
    private var systemHealthPercent: Int?
    private var healthTimer: Timer?

    init(settings: AppSettings) {
        self.settings = settings
    }

    /// サブステータスアイテムを作り、通知購読とフォールバックポーリングを開始して
    /// 初回表示を出す。
    func start() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        statusItem = item
        // クリックで情報メニューを開く（.menu を付けると button の action は死む。
        // 情報行のみ・操作項目なし。更新は menuHealthItem/menuPowerItem の側でやる）。
        let menu = NSMenu()
        menu.addItem(menuHealthItem)
        menu.addItem(menuPowerItem)
        item.menu = menu
        // IOPS 通知: プラグ/抜去/充電状態・分刻みの推定更新で飛ぶ（飛ぶ環境なら即反映）。
        // コールバックは C 関数 pointer なので context で self を回す（center は常駐）。
        let source = IOPSNotificationCreateRunLoopSource({ context in
            guard let context else { return }
            let center = Unmanaged<BatteryCenter>.fromOpaque(context).takeUnretainedValue()
            DispatchQueue.main.async { center.refresh() }
        }, Unmanaged.passUnretained(self).toOpaque()).takeRetainedValue()
        notificationSource = source
        CFRunLoopAddSource(CFRunLoopGetMain(), source, .defaultMode)
        // ponytail: 保険のポーリング（既定 5s）。Apple Silicon で IOPS 通知が実質飛ぶとの
        // 確認が取れたら外す（外せるならプラグ抜差しが即反映になるのは通知側）。
        pollTimer = Timer.scheduledTimer(withTimeInterval: AppSettings.defaultBatteryPollInterval,
                                         repeats: true) { [weak self] _ in
            self?.refresh()
        }
        // 「最大容量」のシステム情報直接取得（M13）。起動時 + 長間隔タイマー。
        fetchSystemHealth()
        healthTimer = Timer.scheduledTimer(withTimeInterval: AppSettings.defaultBatteryHealthRefreshInterval,
                                           repeats: true) { [weak self] _ in
            self?.fetchSystemHealth()
        }
        refresh()
    }

    /// `system_profiler` の起動は数百 ms 〜 数秒かかるのでメインスレッドから離れて取り、
    /// 取れた時だけ反映（失敗時は前の値を維持。Apple 側が時折不可能にする操作なので
    /// 失敗を恐れて落とさない）。
    private func fetchSystemHealth() {
        DispatchQueue.global(qos: .utility).async { [weak self] in
            guard let pct = Self.readSystemHealthPercent() else { return }
            DispatchQueue.main.async {
                self?.systemHealthPercent = pct
                self?.refresh()
            }
        }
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
            lastShownKey = nil
            return
        }
        item.isVisible = true
        guard let button = item.button else { return }
        // 表示内容（テキスト・%・充電中）が無変化なら再描画しない（M14）。0.5s ポーリングで
        // 毎回アイコンを再生成すると無駄で、メニューバーの実体交換が延々と続くことになる。
        let key = "\(display.text)|\(display.percent ?? -1)|\(display.isCharging)"
        if key != lastShownKey {
            lastShownKey = key
            // パーセントはアイコン（電池マーク内の数字）が担い、テキストは残り時間等だけ。
            button.image = Self.icon(percent: display.percent, isCharging: display.isCharging)
            button.imagePosition = display.text.isEmpty ? .imageOnly : .imageLeading
            button.title = display.text.isEmpty ? "" : " \(display.text)"
        }
        // 情報行（M13）。不明の行は隠す（空タイトルのにやにや表示防止）。
        // 最大容量はシステム情報の表示値（system_profiler・長間隔キャッシュ）を優先し、
        // 取れていない間だけ registry 割算値（Nominal ベース・数 % 低めに出る癖あり）で繋ぐ。
        let info = BatteryDisplay.menuInfo(
            healthPercent: systemHealthPercent ?? raw.healthPercent, isCharging: display.isCharging,
            voltageMillivolts: raw.voltageMillivolts, amperageMilliamps: raw.amperageMilliamps
        )
        menuHealthItem.title = info.healthLine ?? ""
        menuHealthItem.isHidden = info.healthLine == nil
        menuPowerItem.title = info.chargePowerLine ?? ""
        menuPowerItem.isHidden = info.chargePowerLine == nil
    }

    // MARK: - 実測読み取り（二段構え）

    private static func read() -> Reading {
        // registry は main と配下 `AppleSmartBatteryPack` の 2 サービス読む
        // （容量キーの位置が macOS/機種で動くため。M13・plan-battery-menu-info）。
        let battery = registryProps("AppleSmartBattery")
        let pack = registryProps("AppleSmartBatteryPack")
        var reading = readViaIOPS() ?? parseAppleSmartBattery(battery) ?? Reading()
        if let battery {
            augmentAuxiliary(&reading, main: battery, pack: pack)
        }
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

    /// クラス名で IORegistry サービスを 1 個引いてプロパティ辞書を得る（存在無し/読取失敗 nil）。
    private static func registryProps(_ className: String) -> [String: Any]? {
        let service = IOServiceGetMatchingService(kIOMainPortDefault, IOServiceMatching(className))
        guard service != 0 else { return nil }
        defer { IOObjectRelease(service) }
        var propsRef: Unmanaged<CFMutableDictionary>?
        guard IORegistryEntryCreateCFProperties(service, &propsRef, kCFAllocatorDefault, 0) == KERN_SUCCESS,
              let props = propsRef?.takeRetainedValue() as? [String: Any] else { return nil }
        return props
    }

    /// `AppleSmartBattery` プロパティからの生値解析（Apple Silicon 向けの主経路になる機がある）。
    /// Intel は CurrentCapacity が mAh で MaxCapacity との割算、Apple Silicon は既に
    /// パーセント（MaxCapacity=100）なので同じ式で両対応になる。
    private static func parseAppleSmartBattery(_ props: [String: Any]?) -> Reading? {
        guard let props else { return nil }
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

    /// クリックメニュー用の補助項目（最大容量 %・電圧・電流）を registry から補う。
    /// IOPS 辞書には無いので IOPS 経路が成功した場合もここでマージする（M13）。
    /// 容量キーは macOS/機種で位置が動く（top-level → BatteryData 辞書 → macOS 27 では
    /// 配下 AppleSmartBatteryPack へ、という報告あり。plan-battery-menu-info）。
    private static func augmentAuxiliary(_ reading: inout Reading, main: [String: Any],
                                         pack: [String: Any]?) {
        // macOS 設定の「最大容量」に一致するという実測報告のある NominalChargeCapacity を筆頭に、
        // 未平滑/raw 候補へフォールバック。**MaxCapacity は Apple Silicon では常時 100 の
        // 正規化値**なので健康度の分子に使ってはいけない（kb-battery-menubar）。
        let nominal = intProp(main, pack, "NominalChargeCapacity")
            ?? intProp(main, pack, "AppleRawMaxCapacity")
            ?? intProp(main, pack, "FullChargeCapacity")
        if let nominal, let design = intProp(main, pack, "DesignCapacity"), design > 0, nominal > 0 {
            let pct = min(100, (nominal * 100 + design / 2) / design)
            // 10% 未満はほぼ単位/キー取り違えなので不明に落とす（実機で行が出なければここ疑い）
            if pct >= 10 { reading.healthPercent = pct }
        }
        if let volts = intProp(main, pack, "Voltage"), volts > 0 {
            reading.voltageMillivolts = volts
        }
        if let amps = signedProp(main, pack, "Amperage") {
            reading.amperageMilliamps = amps
        }
    }

    /// 整数プロパティ検索。main top-level → main の BatteryData 辞書 → Pack 側（同順）の順。
    /// （容量キーの引っ越し対策・plan-battery-menu-info）
    private static func intProp(_ main: [String: Any], _ pack: [String: Any]?, _ key: String) -> Int? {
        for props in [main, pack ?? [:]] {
            if let v = props[key] as? Int { return v }
            if let data = props["BatteryData"] as? [String: Any], let v = data[key] as? Int { return v }
        }
        return nil
    }

    /// `Amperage` は負値が 2 の補数の UInt64 で入る癖がある（kb-battery-menubar。実測
    /// `18446744073709550201` = -13975）。`as? Int` は桁あふれで nil になるので
    /// NSNumber の UInt64 をそのままのビットパターンで符号付き Int に縮む。
    private static func signedProp(_ main: [String: Any], _ pack: [String: Any]?, _ key: String) -> Int? {
        for props in [main, pack ?? [:]] {
            if let n = props[key] as? NSNumber { return Int(truncatingIfNeeded: n.uint64Value) }
            if let data = props["BatteryData"] as? [String: Any],
               let n = data[key] as? NSNumber { return Int(truncatingIfNeeded: n.uint64Value) }
        }
        return nil
    }

    /// システム情報 / 設定の「最大容量」% を `system_profiler SPPowerDataType -json` から
    /// 拾う（M13）。Apple の表示値は内部平滑化された推定で、IOKit フィールドの割り算では
    /// 再現できないことが実機で判明したため（ゲージ 87% に対しシステム情報 92%）、
    /// Apple 自身が表示に使っている値をそのまま借りる。SP の JSON キーは英語定数なので
    /// ロケールに依存しない。バッテリー無し / キー無し / 起動失敗は nil。
    private static func readSystemHealthPercent() -> Int? {
        let process = Process()
        // 実体は /usr/sbin（開発機実測。/usr/bin 版は存在しない）
        process.executableURL = URL(fileURLWithPath: "/usr/sbin/system_profiler")
        process.arguments = ["SPPowerDataType", "-json"]
        let out = Pipe()
        process.standardOutput = out
        process.standardError = Pipe()
        do { try process.run() } catch { return nil }
        // 終了待ちの前にパイプを読み切る（出力がパイプバッファを超えるとデッドロック）。
        let data = out.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        guard process.terminationStatus == 0,
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
        return firstMaximumCapacityPercent(in: json)
    }

    /// SP JSON を再帰走査して「maximum capacity」キー（`maximum_capacity` /
    /// `Maximum Capacity` の両形。区切りを _ に正規化して照合）の % を拾う。
    /// キーの正式名・位置は非公開 API なので表示用途の値として宽容に探す
    /// （ponytail: 別キーを掴む事故が出たら here と実 JSON dump で絞り込む）。
    private static func firstMaximumCapacityPercent(in value: Any) -> Int? {
        // SP JSON は配下を配列でネストする（`SPPowerDataType` の値が配列）。配列も潜る。
        if let array = value as? [Any] {
            for element in array {
                if let found = firstMaximumCapacityPercent(in: element) { return found }
            }
            return nil
        }
        guard let dict = value as? [String: Any] else { return nil }
        for (key, v) in dict
        where key.lowercased().replacingOccurrences(of: " ", with: "_").contains("maximum_capacity") {
            if let pct = intLikePercent(v), (1...100).contains(pct) { return pct }
        }
        for (_, v) in dict {
            if let found = firstMaximumCapacityPercent(in: v) { return found }
        }
        return nil
    }

    /// 数値らしき JSON スカラー → Int。文字列は数字以外の字を落として解釈
    /// （`"92"` / `"92%"` のどちらの形でも対応）。
    private static func intLikePercent(_ value: Any) -> Int? {
        if let i = value as? Int { return i }
        if let s = value as? String { return Int(s.filter(\.isNumber)) }
        return nil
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
    /// 見た目の最終形: 枠=細めの薄い線・残量バー=薄塗り・数字は素描き。バーを濃色化し
    /// 数字にハローを敷いた版は「数字が見づらい」との最終実機指摘で薄塗り版へ戻した
    /// （バーの視認性は数字優先で諦めた経緯は plan 追記）。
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
            let lineWidth: CGFloat = 1.4
            let ink = NSColor.black.withAlphaComponent(0.6)
            // +極（右出っ張り）
            ink.setFill()
            NSBezierPath(roundedRect: CGRect(x: body.maxX + 1, y: body.midY - 2.5,
                                             width: 2.4, height: 5),
                         xRadius: 1.2, yRadius: 1.2).fill()
            if let percent {
                // 薄塗りバー alpha 0.45（実機チューニング 2026-12-20）。バーは枠線
                // ストロークの**半分下まで**伸ばして先に塗り、後から枠線をなぞって
                // 境目を一体化する（余白なし）。
                let inner = body.insetBy(dx: lineWidth / 2, dy: lineWidth / 2)
                let ratio = CGFloat(min(100, max(0, percent))) / 100
                if ratio > 0 {
                    NSColor.black.withAlphaComponent(0.45).setFill()
                    NSBezierPath(roundedRect: CGRect(x: inner.minX, y: inner.minY,
                                                     width: inner.width * ratio, height: inner.height),
                                 xRadius: 2.6, yRadius: 2.6).fill()
                }
            }
            // 枠線（塗りの上から最後になぞるのでバーとの境目が見えない）。
            let outline = NSBezierPath(roundedRect: body, xRadius: 4, yRadius: 4)
            outline.lineWidth = lineWidth
            ink.setStroke()
            outline.stroke()
            guard let percent else { return true }
            // パーセント数字（素描き・ハローなし）。「100」だけ 1 段小さいフォント。
            let text = "\(percent)" as NSString
            let font = NSFont.systemFont(ofSize: text.length >= 3 ? 10 : 11, weight: .bold)
            let attrs: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: NSColor.black]
            let textSize = text.size(withAttributes: attrs)
            text.draw(at: CGPoint(x: body.midX - textSize.width / 2,
                                  y: body.midY - textSize.height / 2 + 0.6),
                      withAttributes: attrs)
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
