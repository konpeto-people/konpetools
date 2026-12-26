package app.konpeto.konpetools.shell.system

import app.konpeto.konpetools.bind.facade.BindPowerReader
import app.konpeto.konpetools.bind.facade.PowerReading
import app.konpeto.konpetools.core.api.BatteryDisplay
import app.konpeto.konpetools.core.api.Utility
import kotlin.system.exitProcess

/// バッテリー稼働時間モジュール（P2-R1・B 領域 `shell/system`）。Swift `BatteryCenter` の
/// Utility 出稿形状の対応物（メニューバー UI 結線は C の領域と絡むため**まだやらない**・司会待ち）。
///
/// 結線の形（D-7 / D-9 の境界維持）:
/// `bind.BindPowerReader`（実測生値）→ `core.BatteryDisplay`（表示規則の純関数）→
/// ここで [MenuState]（メニューが出せる文字列・行）に畳む。**NSMenu/NSStatusItem には触らない**
/// （C のステータスメニュー枠ができた時点で [MenuState] を渡す結線例を司会へ提示済み）。
///
/// 更新の動かし方（UI 結線時・Swift 版 BatteryCenter と同じ運用を予定）:
/// IOPS 通知 + 60s フォールバックポーリングで [currentMenuState] を再評価し、
/// 前回 [MenuState] と違えば書き換える（無変化時に再描画しないガードは結線側で）。
/// `system_profiler` の「最大容量」表示値取得（Apple 内部平滑値・数百 ms かかる）は
/// P2-R2 で非同期キャッシュとして足す（メインスレッドで叩かないこと・Swift 版と同じ教訓）。
class BatteryModule : Utility {
    override val id: String = ID
    override val displayName: String = DISPLAY_NAME

    /// メニューバー/情報メニューが出せる状態（UI 結線側はこれだけ見ればよい）。
    data class MenuState(
        /** 表示するか（false=アイテム非表示。バッテリー無し機・設定 OFF）。 */
        val visible: Boolean,
        /** ボタンテキスト（Core の text。空ならアイコンのみ。`" 1:20"` の先頭空白は結線側の演出）。 */
        val buttonText: String,
        /** 電池アイコン内に焼く %（不明 null）。 */
        val percent: Int?,
        /** ⚡ バッジを出すか（充電中 or AC 接続・満タン未満・M15）。 */
        val isCharging: Boolean,
        /** 情報メニュー行「最大容量 …」（不明 null=行を出さない）。 */
        val healthLine: String?,
        /** 情報メニュー行「充電中 … W」（充電なし/不明/非常識値 null）。 */
        val chargePowerLine: String?,
        /** 生値（診断・ログ用）。 */
        val reading: PowerReading,
    ) {
        /** 無変化ガード用キー（Swift lastShownKey 相当。UI 結線側で保持して使う）。 */
        val changeKey: String get() = "$buttonText|$percent|$isCharging|$healthLine|$chargePowerLine"
    }

    /**
     * 現在の [MenuState] を作る。[settingsEnabled] は設定「メニューバー表示」の ON/OFF
     * （設定結線前は既定 true。結線後に AppSettings 値を渡す）。
     * バッテリー無し機は Core が null を返し visible=false（正常・失敗ではない）。
     */
    fun currentMenuState(settingsEnabled: Boolean = true): MenuState {
        val reading = BindPowerReader.read()
        val display = BatteryDisplay.menuDisplay(
            hasBattery = reading.hasBattery,
            isOnBattery = reading.isOnBattery,
            isCharging = reading.isCharging,
            percent = reading.percent,
            remainingMinutes = reading.remainingMinutes,
            minutesToFull = reading.minutesToFull,
        )
        if (display == null || !settingsEnabled) {
            // 非表示でも生値は残す（ログ/診断）＋情報行も出さない。
            return MenuState(
                visible = false, buttonText = "", percent = null, isCharging = false,
                healthLine = null, chargePowerLine = null, reading = reading,
            )
        }
        val info = BatteryDisplay.menuInfo(
            healthPercent = reading.healthPercent,
            isCharging = display.isCharging,
            voltageMillivolts = reading.voltageMillivolts,
            amperageMilliamps = reading.amperageMilliamps,
        )
        return MenuState(
            visible = true,
            buttonText = display.text,
            percent = display.percent,
            isCharging = display.isCharging,
            healthLine = info.healthLine,
            chargePowerLine = info.chargePowerLine,
            reading = reading,
        )
    }

    companion object {
        const val ID: String = "battery-menubar"
        const val DISPLAY_NAME: String = "バッテリー稼働時間"

        /**
         * 結線前自己検証（`konpeShell --battery-selftest` 等で呼べる口・R1）。
         * bind reader → core BatteryDisplay → MenuState の生成までを実データで通す。
         * デスクトップ（バッテリー無し）は visible=false が正解なので **GREEN**。
         * 返り値: 0=GREEN / 1=RED（呼び出し側 exit code に流用可）。
         */
        fun selftest(): Int {
            println("shell-system-battery: module id=$ID displayName=$DISPLAY_NAME")
            val state = BatteryModule().currentMenuState()
            val r = state.reading
            println("shell-system-battery: reading via=${r.via} hasBattery=${r.hasBattery} percent=${r.percent} remaining=${r.remainingMinutes} toFull=${r.minutesToFull}")
            println("shell-system-battery: menu visible=${state.visible} text='${state.buttonText}' percent=${state.percent} charging=${state.isCharging}")
            println("shell-system-battery: info health='${state.healthLine}' power='${state.chargePowerLine}' changeKey='${state.changeKey}'")
            // 検証基準: reader 完走 + Core 純関数が壊れていない（duration 既定を検証）。
            val coreOk = BatteryDisplay.duration(75) == "1:15" && BatteryDisplay.duration(5) == "0:05"
            val readerOk = r.via == "iops" || r.via == "registry" || r.via == "none"
            // バッテリー有りの実機では text/percent のどちらかが必ず入る。無し機は visible=false。
            val displayOk = if (state.visible) state.buttonText.isNotEmpty() || state.percent != null else !r.hasBattery
            val ok = coreOk && readerOk && displayOk
            println("shell-system-battery: ${if (ok) "battery-module: GREEN" else "battery-module: RED"}")
            return if (ok) 0 else 1
        }

        /** standalone 起動用（司会が main の引数分岐から呼ぶ想定）。selftest 結果で終了する。 */
        fun selftestExit(): Unit = exitProcess(selftest())
    }
}
