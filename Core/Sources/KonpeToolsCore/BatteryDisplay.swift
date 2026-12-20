import Foundation

/// バッテリー稼働時間メニューバー表示の**表示規則（純関数）**。
///
/// 電源の実測値（IOKit 等から取った生値）を渡すと「出すテキスト + パーセント」を
/// 返す。OS 固有の型・定数は受け取らない（D-11 — シェルが生値に翻訳して渡す）。
/// パーセントは**アイコン（電池マーク内の数字）が担う**ので、テキストは残り時間と
/// `充電中 h:mm` だけ。何も出すものがないなら nil（= 非表示、バッテリー無し機械など）。
public enum BatteryDisplay {
    /// メニューバーに出す 1 表示。
    public struct MenuDisplay: Equatable {
        /// ボタンに出すテキスト。空ならアイコンのみ（パーセントはアイコン内に表示）。
        public let text: String
        /// 電池マーク内に描くパーセント。不明なら nil（マークだけ描く）。
        public let percent: Int?
        /// ⚡ を出すか（状態バッジ）。充電中フラグに加え「AC 接続中かつ満タン未満」も true
        /// （M15・Apple のメニューバーと同じ建て方。推定有無に関係ない）。
        public let isCharging: Bool

        public init(text: String, percent: Int?, isCharging: Bool = false) {
            self.text = text
            self.percent = percent
            self.isCharging = isCharging
        }
    }

    /// - Parameters:
    ///   - hasBattery: 内部バッテリーが存在するか。false なら nil（非表示）。
    ///   - isOnBattery: バッテリー駆動中か（AC 給電でないか）。
    ///   - isCharging: 充電中か。
    ///   - percent: 残量パーセント（不明なら nil）。
    ///   - remainingMinutes: 残り使用可能時間の推定（分）。不明・0 以下は nil で渡す。
    ///   - minutesToFull: 充電完了までの推定（分、充電中のみ）。不明・0 以下は nil。
    /// - Returns: 表示内容。出すものがないなら nil。
    public static func menuDisplay(
        hasBattery: Bool, isOnBattery: Bool, isCharging: Bool,
        percent: Int?, remainingMinutes: Int?, minutesToFull: Int? = nil
    ) -> MenuDisplay? {
        guard hasBattery else { return nil }
        if isCharging {
            // 充電中はテキスト=充電完了予測のみ（`1:20`）。未推定ならテキストなし
            // （⚡ はアイコン側が常に担う — ユーザー指示 2026-12-20）。
            let text = minutesToFull.map { duration($0) } ?? ""
            return MenuDisplay(text: text, percent: percent, isCharging: true)
        }
        if isOnBattery {
            // バッテリー駆動: 残り時間。不明ならアイコンのパーセントだけで戦う。
            if let minutes = remainingMinutes, minutes > 0 {
                return MenuDisplay(text: duration(minutes), percent: percent)
            }
            if let percent {
                return MenuDisplay(text: "", percent: percent)
            }
            return MenuDisplay(text: "バッテリー", percent: nil)
        }
        // AC 接続・非充電（満充電・充電保留・**接続直後で IsCharging がまだ立っていない**
        // 遷移の谷間）。⚡ は Apple のメニューバーと同じ建て方で「接続中かつ満タン未満」
        // （M15・ユーザー実機報告。IsCharging 待ちだと接続直後に何も出ない谷間ができる）
        if let percent {
            return MenuDisplay(text: "", percent: percent, isCharging: percent < 100)
        }
        return MenuDisplay(text: "AC", percent: nil)
    }

    /// クリックメニュー（情報表示・M13）の 1 表示。各行 nil は「その行を出さない」。
    public struct MenuInfo: Equatable {
        /// 例 `最大容量 94%`。健康度不明なら nil。
        public let healthLine: String?
        /// 例 `充電中 27.4 W`。充電中でない・実測不明・非常識値なら nil。
        public let chargePowerLine: String?
    }

    /// クリックメニューの行を作る**表示規則（純関数）**。
    /// - Parameters:
    ///   - healthPercent: 最大容量（満充電容量÷設計容量、0...100）。不明なら nil。
    ///   - isCharging: 充電中か。false ならワット行は出さない。
    ///   - voltageMillivolts: バッテリー電圧（mV）。不明なら nil。
    ///   - amperageMilliamps: バッテリー電流（mA・充電中は負値で渡っても絶対値で計算）。
    ///     不明なら nil。
    public static func menuInfo(healthPercent: Int?, isCharging: Bool,
                                voltageMillivolts: Int?, amperageMilliamps: Int?) -> MenuInfo {
        let healthLine = healthPercent.map { "最大容量 \($0)%" }
        var powerLine: String?
        if isCharging, let volts = voltageMillivolts, let amps = amperageMilliamps {
            let watts = Double(abs(volts)) * Double(abs(amps)) / 1_000_000
            // 常識域（0.05〜250W）外は単位疑いで行を出さない（実機で「出ない」ならここを疑う）
            if watts > 0.05, watts < 250 {
                powerLine = String(format: "充電中 %.1f W", watts)
            }
        }
        return MenuInfo(healthLine: healthLine, chargePowerLine: powerLine)
    }

    /// 分数 → `h:mm`（1 時間未満も `0:45` の形でそろえる）。
    public static func duration(_ minutes: Int) -> String {
        let h = minutes / 60
        let m = minutes % 60
        return m < 10 ? "\(h):0\(m)" : "\(h):\(m)"
    }
}
