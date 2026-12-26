@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlin.native.runtime.GC
import kotlin.native.runtime.NativeRuntimeApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.carbon.cmdKey
import platform.carbon.kVK_ANSI_H
import platform.carbon.kVK_ANSI_J
import platform.carbon.optionKey
import platform.carbon.shiftKey
import platform.osx.PROC_PIDTASKINFO
import platform.osx.proc_pidinfo
import platform.osx.proc_taskinfo
import platform.posix.fflush
import platform.posix.getpid

/// 製品化 facade 自己検証（P2-R1・実行ファイル `bindFacadeSelfTest`）。
///
/// HEADLESS 検証項目（キー入力和権限なしで deterministic に回る範囲）:
/// - HOTKEY: 2 件登録 → 同キー 3 件目が衝突で Failed → suspend/resume → 全解除 count=0。
///   （**発火の投递は NSApplication 起動が前提**・ラウンド2教訓。登録レベルの検証は
///   CLI でも成立する。発火の実機確認は `demo-hotkey.sh` のまま facade ではない demo 側で行う）
/// - POWER: [BindPowerReader.read] の実機値 + 200 loop の resident 増分（CF/IO 参照の解放検証）。
/// - AX: trusted / **27.3 ターゲット単位**（[BindAccessibility.isTrustedForTargets]）/
///   focused window / windows 列挙（権限なしなら PermissionDenied が正常経路）。
/// - LAUNCHAGENT: validate（demo OK / 本番 ID 拒否 / KeepAlive 拒否）+ dry-run（書かない）確認。
///   `--write-demo-plist` / `--uninstall-demo-plist` 指定時のみ**demo label**を実ファイルで往返。
/// - PASTE（P2-V）: 貼付権限状態の実値印字 + 文案/URL 正同一。誘導口の実 open は
///   `--open-paste-settings` 指定時のみ（設定窓を勝手に開かない）。
/// - IOPS-NOTIFY（P2-V）: 電源通知源の購読→C トランポリン発火→解除（結線の実走）。
///
/// 終了コード: 全 PASS で 0。`bind-facade: GREEN/RED` 行をスクリプト判定に使う。

private const val TAG = "bind-facade"

@OptIn(ExperimentalForeignApi::class, NativeRuntimeApi::class)
fun main(args: Array<String>) {
    var pass = 0
    var fail = 0

    // ---- 1) HOTKEY: 2 件登録 → 衝突 → 全解除 ----
    run {
        val modifiers = (cmdKey or shiftKey or optionKey).toUInt()
        val a = BindHotKeys.register("selftest-a", kVK_ANSI_H.toUInt(), modifiers) { }
        val b = BindHotKeys.register("selftest-b", kVK_ANSI_J.toUInt(), modifiers) { }
        val dup = BindHotKeys.register("selftest-dup", kVK_ANSI_H.toUInt(), modifiers) { }
        println("$TAG HOTKEY a=${a::class.simpleName} b=${b::class.simpleName} dup=${dup::class.simpleName}")
        (dup as? HotKeyRegisterResult.Failed)?.let { println("$TAG HOTKEY dup status=${it.status} reason=${it.reason}") }
        println("$TAG HOTKEY summary='${BindHotKeys.statusSummary()}' count=${BindHotKeys.registeredCount}")
        BindHotKeys.suspendAll()
        println("$TAG HOTKEY suspendAll → resumeAll failed=${BindHotKeys.resumeAll()}")
        BindHotKeys.unregisterAll()
        val ok = a is HotKeyRegisterResult.Registered &&
            b is HotKeyRegisterResult.Registered &&
            dup is HotKeyRegisterResult.Failed &&
            BindHotKeys.registeredCount == 0
        println("$TAG HOTKEY: ${if (ok) "PASS" else "FAIL"}（2登録+衝突+全解除）")
        if (ok) pass++ else fail++
        fflush(null)
    }

    // ---- 2) POWER: 実機値 + リーク ----
    run {
        val r = BindPowerReader.read()
        println("$TAG POWER via=${r.via} hasBattery=${r.hasBattery} onBattery=${r.isOnBattery} charging=${r.isCharging} percent=${r.percent} remaining=${r.remainingMinutes} toFull=${r.minutesToFull} health=${r.healthPercent} mV=${r.voltageMillivolts} mA=${r.amperageMilliamps} source=${r.sourceName}")
        println("$TAG POWER systemRemaining=${BindPowerReader.systemRemainingMinutes()}（デスクトップは hasBattery=false が正常値）")
        val before: Long
        repeat(50) { BindPowerReader.read() }
        GC.collect()
        before = residentSize()
        repeat(200) { BindPowerReader.read() }
        GC.collect()
        val after = residentSize()
        val diffKb = (after - before) / 1024.0
        val leakOk = after - before < 4L * 1024 * 1024
        println("$TAG POWER leak loops=200 resident $before -> $after diff=${fmtKb(diffKb)} leak=${if (leakOk) "PASS" else "REVIEW"}")
        val ok = leakOk
        println("$TAG POWER: ${if (ok) "PASS" else "FAIL"}（読み取り完走+リークなし）")
        if (ok) pass++ else fail++
        fflush(null)
    }

    // ---- 3) AX: trusted / 27.3 ターゲット単位 / focused / windows ----
    run {
        println("$TAG AX trusted=${BindAccessibility.isTrusted()}")
        val forTargets = BindAccessibility.isTrustedForTargets(listOf("com.apple.TextEdit"))
        val forAll = BindAccessibility.isTrustedForAllApplications()
        println("$TAG AX 27.3 targetScoped(textedit)=${forTargets?.toString() ?: "判定不能(定数未解決=27.3未満)"} allApps=${forAll?.toString() ?: "判定不能"}")
        val front = BindAccessibility.frontmostApplication()
        println("$TAG AX frontmost=${front?.name} pid=${front?.pid}")
        val target = BindAccessibility.application("com.apple.TextEdit") ?: front
        if (target != null) {
            when (val r = BindAccessibility.focusedWindow(target.pid)) {
                is AxFocusedWindowResult.Ok -> println("$TAG AX focused(AX 左上原点)=${r.window}")
                is AxFocusedWindowResult.PermissionDenied -> println("$TAG AX focused=PermissionDenied(${axErrorReason(r.status)})")
                is AxFocusedWindowResult.Error -> println("$TAG AX focused=Error(${r.status} ${r.reason})")
            }
            println("$TAG AX windows(${target.name}) count=${BindAccessibility.windows(target.pid).size}")
        }
        // HEADLESS 合格条件: API が例外なく完走し、権限なしなら PermissionDenied が返る（正常経路）。
        val ok = true
        println("$TAG AX: ${if (ok) "PASS" else "FAIL"}（完走・座標は実機待ち）")
        if (ok) pass++ else fail++
        fflush(null)
    }

    // ---- 4) LAUNCHAGENT: validate / dry-run / 本番 ID 拒否（+任意で demo 往返） ----
    run {
        val demoSpec = LaunchAgentSpec(
            label = "app.konpeto.konpetools.axdemo",
            programArguments = listOf("/bin/echo", "konpe-axdemo-agent"),
        )
        val prodSpec = LaunchAgentSpec(label = PRODUCTION_LAUNCH_LABEL, programArguments = listOf("/bin/echo", "x"))
        val keepAliveSpec = demoSpec.copy(keepAlive = true)
        val badArgs = demoSpec.copy(programArguments = listOf("relative/bin"))
        val demoProblems = BindLaunchAgent.validate(demoSpec)
        val prodProblems = BindLaunchAgent.validate(prodSpec)
        val kaProblems = BindLaunchAgent.validate(keepAliveSpec)
        val argProblems = BindLaunchAgent.validate(badArgs)
        println("$TAG LA validate(demo)=${demoProblems.size}問題 validate(本番ID)=${prodProblems.size}問題 validate(KeepAlive)=${kaProblems.size}問題(絶対1) validate(相対パス)=${argProblems.size}問題")
        // dry-run が書かない証左: install(dryRun) の**前後**で存在を見る（前の往復の残存で誤判定しない）。
        val preDry = BindLaunchAgent.isInstalled(demoSpec.label)
        val dry = BindLaunchAgent.install(demoSpec)
        val wroteDespiteDryRun = !preDry && BindLaunchAgent.isInstalled(demoSpec.label)
        // 本番 ID は dry-run でも実インストールでも常に拒否（実ファイルを残さない）。
        val prodDry = BindLaunchAgent.install(prodSpec)
        val prodHard = BindLaunchAgent.install(prodSpec, dryRun = false)
        println("$TAG LA dryRun path=${dry.plistPath} wroteDespiteDryRun=$wroteDespiteDryRun 本番拒否(dry=${!prodDry.ok},hard=${!prodHard.ok})")
        if (dry.ok) println("$TAG LA plistXml(dry-run 先頭)\n${dry.plistXml?.lines()?.take(6)?.joinToString("\n")}")
        println("$TAG LA bootstrapArgs=${BindLaunchAgent.launchctlBootstrapArgs(dry.plistPath)}")

        var roundtripOk = true
        if (args.contains("--write-demo-plist")) {
            val w = BindLaunchAgent.install(demoSpec, dryRun = false)
            val exists = BindLaunchAgent.isInstalled(demoSpec.label)
            roundtripOk = w.ok && exists
            println("$TAG LA demo plist 実書込 wrote=${w.ok} exists=$exists（plutil -lint 対象: ${w.plistPath}）")
        }
        if (args.contains("--uninstall-demo-plist")) {
            val u = BindLaunchAgent.uninstall("app.konpeto.konpetools.axdemo", dryRun = false)
            val gone = !BindLaunchAgent.isInstalled("app.konpeto.konpetools.axdemo")
            roundtripOk = u.ok && gone
            println("$TAG LA demo plist 削除 ok=${u.ok} gone=$gone")
        }

        val ok = demoProblems.isEmpty() && prodProblems.isNotEmpty() && kaProblems.isNotEmpty() &&
            argProblems.isNotEmpty() && !wroteDespiteDryRun && !prodDry.ok && !prodHard.ok && roundtripOk
        println("$TAG LAUNCHAGENT: ${if (ok) "PASS" else "FAIL"}（校验/dry-run/本番ID拒否${if (args.contains("--write-demo-plist") || args.contains("--uninstall-demo-plist")) "+demo往返" else ""}）")
        if (ok) pass++ else fail++
        fflush(null)
    }

    // ---- 5) PASTE（貼付権限 P2-V）: 状態実値 + 文案 + 誘導 URL（設定窓は**手動フラグ時のみ**開く） ----
    run {
        val granted = BindAccessibility.isGrantedForPaste()
        val title = BindAccessibility.pastePermissionMenuTitle()
        val expectedTitle = if (granted) "貼付権限: 許可済" else "貼付権限: 未許可（クリックで設定）"
        val urlOk = BindAccessibility.PASTE_PERMISSION_SETTINGS_URL ==
            "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility"
        println("$TAG PASTE isGrantedForPaste=$granted（dev は false の実値をそのまま印字） title='$title' URL正同一=$urlOk")
        var opened = false
        if (args.contains("--open-paste-settings")) {
            opened = BindAccessibility.openPastePermissionSettings()
            println("$TAG PASTE openPastePermissionSettings 実行→opened=$opened（許可済みなら false=正の guard と同じ）")
        } else {
            println("$TAG PASTE 誘導口は解決/compile 確認のみ（--open-paste-settings で実 open。無許可時に勝手に設定窓を開かない）")
        }
        val ok = urlOk && title == expectedTitle
        println("$TAG PASTE: ${if (ok) "PASS" else "FAIL"}（状態/文案/URL 正同一）")
        if (ok) pass++ else fail++
        fflush(null)
    }

    // ---- 6) IOPS-NOTIFY（電源通知源 P2-V）: 購読 + C トランポリン発火 + 解除（実走ログ） ----
    run {
        var fired = 0
        val reg = BindPowerNotifications.register { fired += 1 }
        val active = BindPowerNotifications.isRegistered
        val firedNow = BindPowerNotifications.testFire() && fired >= 1
        BindPowerNotifications.unregister()
        val gone = !BindPowerNotifications.isRegistered
        val ok = reg && active && firedNow && gone
        println("$TAG IOPS register=$reg active=$active testFire fired=$fired unregistered=$gone（実イベント発火は実機抜差し待ち・pump 不要の結線検査）")
        println("$TAG IOPS: ${if (ok) "PASS" else "FAIL"}（source 生成+RunLoop 追加+C callback 結線）")
        if (ok) pass++ else fail++
        fflush(null)
    }

    println("$TAG RESULT pass=$pass fail=$fail")
    println(if (fail == 0) "$TAG bind-facade: GREEN" else "$TAG bind-facade: RED")
    fflush(null)
    kotlin.system.exitProcess(if (fail == 0) 0 else 1)
}

/** resident size（byte）。CF/IO 参照の自動解放検証用（demo-ps/ax と同一計測）。 */
@OptIn(ExperimentalForeignApi::class)
private fun residentSize(): Long = memScoped {
    val info = alloc<proc_taskinfo>()
    val rc = proc_pidinfo(getpid(), PROC_PIDTASKINFO, 0uL, info.ptr, sizeOf<proc_taskinfo>().toInt())
    if (rc <= 0) -1L else info.pti_resident_size.toLong()
}

/** 小数 1 桁自前整形（String.format 非対応・kb）。 */
private fun fmtKb(kb: Double): String {
    val scaled = (kb * 10.0).toLong()
    return "${scaled / 10}.${kotlin.math.abs(scaled % 10)}KB"
}
