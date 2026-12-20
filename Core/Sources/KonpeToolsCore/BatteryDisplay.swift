import Foundation

/// バッテリー稼働時間メニューバー表示の**表示規則（純関数）**。
///
/// 電源の実測値（IOKit 等から取った生値）を渡すと「出すテキスト + アイコン段階」を
/// 返す。OS 固有の型・定数は受け取らない（D-11 — シェルが生値に翻訳して渡す）。
/// nil を返したら**非表示**（バッテリーが無い機械など出すものがない状態）。
public enum BatteryDisplay {
    /// メニューバーに出す 1 表示。テキストと、アイコンの残量段階。
    public struct MenuDisplay: Equatable {
        /// ボタンに出すテキスト（`2:05` / `87%` / `充電中` など）。
        public let text: String
        /// アイコンの残量段階（シェルが平台のアイコン名へ翻訳する）。
        public let level: Level

        public init(text: String, level: Level) {
            self.text = text
            self.level = level
        }
    }

    /// アイコンの残量段階。5 段階 + 充電中。
    public enum Level: Equatable {
        case charging
        case full
        case high
        case mid
        case low
        case empty
    }

    /// - Parameters:
    ///   - hasBattery: 内部バッテリーが存在するか。false なら nil（非表示）。
    ///   - isOnBattery: バッテリー駆動中か（AC 給電でないか）。
    ///   - isCharging: 充電中か。
    ///   - percent: 残量パーセント（不明なら nil）。
    ///   - remainingMinutes: 残り使用可能時間の推定（分）。不明・0 以下は nil で渡す。
    /// - Returns: 表示内容。出すものがないなら nil。
    public static func menuDisplay(
        hasBattery: Bool, isOnBattery: Bool, isCharging: Bool,
        percent: Int?, remainingMinutes: Int?
    ) -> MenuDisplay? {
        guard hasBattery else { return nil }
        if isCharging {
            return MenuDisplay(text: "充電中", level: .charging)
        }
        // バッテリー駆動: まず残り時間、無ければパーセント、それも無ければ「バッテリー」。
        if isOnBattery {
            if let minutes = remainingMinutes, minutes > 0 {
                return MenuDisplay(text: duration(minutes), level: bucket(percent))
            }
            if let percent {
                return MenuDisplay(text: "\(percent)%", level: bucket(percent))
            }
            return MenuDisplay(text: "バッテリー", level: .full)
        }
        // AC 接続・非充電（実質満充電か充電停止）。パーセントだけ出す。
        if let percent {
            return MenuDisplay(text: "\(percent)%", level: bucket(percent))
        }
        return MenuDisplay(text: "AC", level: .full)
    }

    /// 分数 → `h:mm`（1 時間未満も `0:45` の形でそろえる）。
    public static func duration(_ minutes: Int) -> String {
        let h = minutes / 60
        let m = minutes % 60
        return m < 10 ? "\(h):0\(m)" : "\(h):\(m)"
    }

    /// パーセント → アイコン段階。ponytail: しきい値は SF Symbols の段階描画に寄せた概算。
    /// 実機で「目盛と体感がズレる」ならここだけ調整する。percent 不明は満タン扱い。
    public static func bucket(_ percent: Int?) -> Level {
        guard let percent else { return .full }
        switch percent {
        case 88...: return .full
        case 63...: return .high
        case 38...: return .mid
        case 13...: return .low
        default: return .empty
        }
    }
}
