@file:OptIn(ExperimentalForeignApi::class) // cinterop 使用多数（R1 陷阱・ファイル先で一括）

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.staticCFunction
import platform.CoreFoundation.CFRunLoopAddSource
import platform.CoreFoundation.CFRunLoopGetMain
import platform.CoreFoundation.CFRunLoopRemoveSource
import platform.CoreFoundation.CFRunLoopSourceRef
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.IOKit.IOPSNotificationCreateRunLoopSource

/// 電源変更通知源（P2-V・正 `BatteryCenter.start` の IOPS 購読の対応物）。
///
/// 正は `IOPSNotificationCreateRunLoopSource(C関数pointer, context=self)` を
/// **メイン RunLoop（defaultMode）**に追加してプラグ抜差し/充電状態変化を受ける。
/// K/N でも同型が**実測で効いた**（2026-12-26・P2-V プローブ: source 生成 +
/// `CFRunLoopAddSource(CFRunLoopGetMain(), …, defaultMode)` 成功、pump で TimedOut=無イベント
/// （バッテリー無し機なので正常）。コールバック復号は下記のとおり context ではなく
/// ファイルスコープテーブル経由にした — この K/N 2.4.21 では `StableRef` が解決できず、
/// HotKeys と同じ「staticCFunction + ファイルスコープテーブル」教訓がそのまま効いた）。
///
/// 責務分担: [register] 時点で**メインスレッドの RunLoop が回っていること**が必要
/// （Swift の BatteryCenter.start が NSApplication 起動後に呼ばれるのと同じ前提）。
/// 追加先は正と同じメイン RunLoop・defaultMode なのでハンドラは**メインスレッドで直接**
/// 飛ぶ（正の `DispatchQueue.main.async` と同じ位置。K/N では追加ホップを置かない）。
/// ポーリングフォールバック（正の 5s Timer・`defaultBatteryPollInterval`）の Timer 生成は
/// **呼び出し側（司会）** — 結線例は報告 §P2-V。
object BindPowerNotifications {

    private var source: CFRunLoopSourceRef? = null

    /** 購読中か（register 成功後 true・unregister で false）。 */
    val isRegistered: Boolean get() = source != null

    /**
     * 電源変更通知の購読開始（正 BatteryCenter.start の IOPS 部分相当・スロット 1 個）。
     * 既に購読中ならそのまま true（再登録は no-op・Swift の start 一回呼びと同じ想定）。
     * source 生成に失敗した場合のみ false。
     */
    fun register(onChange: () -> Unit): Boolean {
        if (source != null) return true
        currentHandler = onChange // トップレベル保持（GC で閉じ Trap 対策・HotKeyDemo 教訓）
        val src = IOPSNotificationCreateRunLoopSource(IOPS_TRAMPOLINE, null)
            ?: run { currentHandler = null; return false }
        CFRunLoopAddSource(CFRunLoopGetMain(), src, kCFRunLoopDefaultMode)
        source = src
        return true
    }

    /** 購読解除（メイン RunLoop から除去・ハンドラ参照も離す）。 */
    fun unregister() {
        source?.let { CFRunLoopRemoveSource(CFRunLoopGetMain(), it, kCFRunLoopDefaultMode) }
        source = null
        currentHandler = null
    }

    /**
     * 最小検査口（P2-V）: IOPS が発火したのと同じ経路（C トランポリン → ハンドラ実行）を
     * 手動で叩く。**購読済みなら true で、ハンドラが実際に走る**（RunLoop の pump とは
     * 独立に、結線自体を headless で検証するための口）。
     */
    fun testFire(): Boolean {
        if (source == null) return false
        fireHandler() // トランポリンと同じ本体を発火（C pointer 自体は register で IOPS に渡済み）
        return true
    }
}

/// C コールバックから引くハンドラ（`staticCFunction` はキャプチャ不可 →
/// ファイルスコープ保持。HotKeys の entries テーブルと同型の教訓流用・スロット 1 個）。
private var currentHandler: (() -> Unit)? = null

/** トランポリンと testFire が共有する発火本体（末尾 Unit 明示は C 戻り値 non-null 合わせ・実測）。 */
private fun fireHandler() {
    currentHandler?.invoke()
    Unit
}

/// IOPS C コールバックのトランポリン（context 未使用・発火は追加先 RunLoop=メイン）。
private val IOPS_TRAMPOLINE = staticCFunction { _ctx: COpaquePointer? ->
    fireHandler()
    Unit
}
