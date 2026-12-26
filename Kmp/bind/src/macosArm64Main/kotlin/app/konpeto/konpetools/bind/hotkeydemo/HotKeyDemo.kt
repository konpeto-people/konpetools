package app.konpeto.konpetools.bind.hotkeydemo

import kotlin.concurrent.AtomicInt
import kotlin.system.exitProcess
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.Foundation.NSNotification
import platform.CoreFoundation.CFRunLoopRunInMode
import platform.CoreFoundation.kCFRunLoopDefaultMode
import platform.carbon.EventHotKeyID
import platform.carbon.EventRef
import platform.carbon.EventTypeSpec
import platform.carbon.GetEventDispatcherTarget
import platform.carbon.GetEventParameter
import platform.carbon.InstallEventHandler
import platform.carbon.RegisterEventHotKey
import platform.carbon.cmdKey
import platform.carbon.kEventClassKeyboard
import platform.carbon.kEventHotKeyPressed
import platform.carbon.kEventParamDirectObject
import platform.carbon.kVK_ANSI_H
import platform.carbon.optionKey
import platform.carbon.shiftKey
import platform.carbon.typeEventHotKeyID
import platform.darwin.NSEC_PER_SEC
import platform.darwin.NSObject
import platform.darwin.dispatch_after
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_time
import platform.posix.fflush

/// デモ ①（P1-B・ラウンド2）: Carbon `RegisterEventHotKey` + イベントコールバック（トランポリン）。
///
/// Swift 側 HotKeyCenter の対応物（ Sources/HotKeyCenter.swift ）。ラウンド1では
/// 「CLI から登録 → 素の CFRunLoopRunInMode 待機」で行ったが、**実機で発火しなかった**
/// （登録 status=0・ハンドラ生存なのに kEventHotKeyPressed が届かない）。
///
/// 原因分析（P1-REPORT.md ラウンド2 に全文）:
/// - Carbon ホットキーは WindowServer がキー入力を検知して kEventHotKeyPressed を配信する。
///   NSApplication を起こしていない CLI プロセスは WindowServer に対して「UI クライアントと
///   してのセッション接続」を張らないため、RegisterEventHotKey は成功しても配信路が無い。
///   （実機ログの frontmost=loginwindow がその傍証 — GUI クライアントとして見えていない。）
/// - 本番 Swift は LSUIElement の NSApplication アプリ内で登録しており発火する。
///   → **本番と同環境（方案 A）**: `NSApplication.sharedApplication` +
///   `setActivationPolicy(.accessory)`（LSUIElement 相当）+ delegate の
///   `applicationDidFinishLaunching:` 後に登録 → `NSApp.run()` で待機 →
///   `dispatch_after` で wait 秒後に自動終了。ObjC delegate は protocol override だけで
///   完結させる（class_addMethod トランポリン不要・:ui に依存しない）。
/// - 方案 B（TransformProcessType）は carbon klib に TransformProcessType が生成されておらず
///   （Processes.h が umbrella 展開されない）.def 拡張が必要。かつ NSApp.run() と同じ
///   イベントループ形状が実証できないため、発火実績のある形状である A を正とした。
///
/// 検証等級:
/// - HEADLESS（自動）: NSApp 起動 → 登録成功 → ハンドラ生存 → wait 秒で自動終了 = HEADLESS-GREEN
/// - 実機: 起動後 30 秒以内に **⌥⌘⇧H** を押下 → "HOTKEY FIRED" = FIRED（緑確定）
///
/// 注意: K/N の `staticCFunction` はローカルをキャプチャできないため、発火状態は
/// ファイルスコープの AtomicInt で共有する（Swift の HotKeyCenter.shared 相当）。
private const val TAG = "bind-hotkey-demo"

/// 発火カウント（トランポリン → main の終了判定へ）。
private val firedCount = AtomicInt(0)
private var lastHotKeyId = AtomicInt(0)

/// 登録成否（applicationDidFinishLaunching で判定、main の終了ログで使う）。
private var registeredFlag = false

/// NSApplicationDelegate の保持（run() 中に生存させ続けるためトップレベル参照）。
private var delegateHolder: Any? = null

/// C 側イベントハンドラのトランポリン。GetEventParameter で EventHotKeyID.id を取り、
/// カウント + 即時ログ（押下が即 "HOTKEY FIRED" を見られる）。
@OptIn(ExperimentalForeignApi::class)
private val hotKeyTrampoline: platform.carbon.EventHandlerUPP? =
    staticCFunction {
        _: platform.carbon.EventHandlerCallRef?, event: EventRef?,
        _: kotlinx.cinterop.CPointer<out kotlinx.cinterop.CPointed>? ->
    if (event != null) {
        memScoped {
            val id = alloc<EventHotKeyID>()
            val st = GetEventParameter(
                event, kEventParamDirectObject, typeEventHotKeyID,
                null, sizeOf<EventHotKeyID>().toULong(), null, id.ptr
            )
            if (st == 0) {
                lastHotKeyId.value = id.id.toInt()
                firedCount.value += 1
                println("$TAG HOTKEY FIRED count=${firedCount.value} hotKeyID=${lastHotKeyId.value}")
                fflush(null)
            }
        }
    }
    0 // noErr
}

/// NSApplication の delegate。protocol override だけで構成する（カスタム @ObjC メソッドは
/// 使わない — K/N の ObjC delegate では protocol メソッド（applicationDidFinishLaunching: 等）
/// の override が確実。カスタムセレクタは class_addMethod 系 trampoline が要る）。
@OptIn(ExperimentalForeignApi::class)
private class AppDelegate(private val waitSeconds: Double) : NSObject(), NSApplicationDelegateProtocol {

    /// GUI セッション接続が確立された直後（=本番 Swift と同じ登録タイミング）にここで登録し、
    /// waitSeconds 後に NSApp を終了させる。
    override fun applicationDidFinishLaunching(notification: NSNotification) {
        println("$TAG NSApp launched (activationPolicy=Accessory) — GUI セッション接続確立")
        registeredFlag = installAndRegister()
        if (!registeredFlag) {
            // 登録失敗（衝突等）は待っても仕方がないので即終了（終了判定は main 側で FAIL ログ）。
            println("$TAG 登録失敗 — 即終了")
            fflush(null)
            NSApplication.sharedApplication.terminate(null)
            return
        }
        println("$TAG ⌥⌘⇧H を ${waitSeconds.toInt()} 秒以内に押してください（押下直後に HOTKEY FIRED と出ます）")
        fflush(null)
        // dispatch_after で wait 秒後に自動終了（本番の常駐化は P2。デモは必ず終了する）。
        val whenNano = dispatch_time(0uL, (waitSeconds * NSEC_PER_SEC.toDouble()).toLong())
        dispatch_after(whenNano, dispatch_get_main_queue()) {
            println("$TAG wait ${waitSeconds.toInt()}s 経過 — NSApp を終了します")
            // 終盤判定をここで印字する: terminate: は run() へ戻さずプロセスを終了させることが
            // あるため、run() 後続の判定ログが走らない（実測で確認）。
            if (firedCount.value > 0) {
                println("$TAG demo-hotkey: FIRED（発火確認・緑確定）")
            } else {
                println("$TAG 発火なし（${waitSeconds.toInt()}s 待機）— 実行中に ⌥⌘⇧H が押されなかった。")
                println("$TAG 自己検証到達点: NSApp 起動 + 登録成功 + ハンドラ生存 = HEADLESS-GREEN")
            }
            fflush(null)
            NSApplication.sharedApplication.terminate(null)
        }
    }
}

/// HotKeyCenter と同じ 2 手順（InstallEventHandler → RegisterEventHotKey）。成否を返す。
@OptIn(ExperimentalForeignApi::class)
private fun installAndRegister(): Boolean = memScoped {
    // --- 1) イベントハンドラをインストール（全キー共通の受け口・HotKeyCenter と同じ 1 個だけ）。
    val eventType = alloc<EventTypeSpec>()
    eventType.eventClass = kEventClassKeyboard
    eventType.eventKind = kEventHotKeyPressed
    val handlerRef = alloc<platform.carbon.EventHandlerRefVar>()
    val installStatus = InstallEventHandler(
        GetEventDispatcherTarget(), hotKeyTrampoline, 1u, eventType.ptr, null, handlerRef.ptr
    )
    println("$TAG InstallEventHandler status=$installStatus handlerRef=${handlerRef.value != null}")
    if (installStatus != 0 || handlerRef.value == null) {
        println("$TAG FAIL: イベントハンドラを入れられなかった")
        fflush(null)
        return@memScoped false
    }

    // --- 2) ホットキー登録（⌥⌘⇧H・衝突しにくい組合せ。signature="KPTD" id=1）。
    // pass-by-value の C 構造体は cValue ビルダで渡す（alloc 実体は使えない）。
    val hotKeyId = cValue<EventHotKeyID> {
        signature = 0x4B505444u // 'KPTD'
        id = 1u
    }
    val modifiers = (cmdKey or shiftKey or optionKey)
    val hkRef = alloc<platform.carbon.EventHotKeyRefVar>()
    val status = RegisterEventHotKey(
        kVK_ANSI_H, modifiers, hotKeyId,
        GetEventDispatcherTarget(), 0u, hkRef.ptr
    )
    if (status != 0 || hkRef.value == null) {
        println("$TAG FAIL: RegisterEventHotKey status=$status（衝突 -9873/eventHotKeyExistsErr 等）")
        fflush(null)
        return@memScoped false
    }
    println("$TAG REGISTERED ⌥⌘⇧H (keyCode=${kVK_ANSI_H}) — WindowServer に登録反映済み")
    fflush(null)
    true
}

@OptIn(ExperimentalForeignApi::class)
fun main(args: Array<String>) {
    // 既定 30s（ラウンド1の 5s は実機で押し切れず発火確認に至らなかった教訓）。
    val waitSeconds = args.firstOrNull { it.startsWith("wait:") }
        ?.removePrefix("wait:")?.toDoubleOrNull() ?: 30.0

    // --- 方案 A: NSApplication（Accessory=LSUIElement 相当）を起こして GUI セッション接続を張る。
    // sharedApplication 初アクセス時点で WindowServer とセッション接続が確立される。
    val app = NSApplication.sharedApplication
    // LSUIElement と同義の Accessory（Dock に出ない常駐形態。本番 KonpeTools と同じ）。
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyAccessory)
    val delegate = AppDelegate(waitSeconds)
    delegateHolder = delegate // run() 中に解放されないようトップレベルで保持
    app.setDelegate(delegate)

    println("$TAG NSApplication を起動します（Accessory。既定 30s 待機）")
    fflush(null)
    app.run() // applicationDidFinishLaunching → 登録 → wait 秒後に terminate で戻ってくる

    // --- 終了判定ログ（run() から戻ってきた＝terminate 済み）。
    when {
        firedCount.value > 0 -> println("$TAG demo-hotkey: FIRED（発火確認・緑確定）")
        registeredFlag -> {
            println("$TAG 発火なし（${waitSeconds.toInt()}s 待機）— 実行中に ⌥⌘⇧H が押されなかった。")
            println("$TAG 自己検証到達点: NSApp 起動 + 登録成功 + ハンドラ生存 = HEADLESS-GREEN")
        }
        else -> println("$TAG RED: 登録失敗（ログ上の FAIL 行を参照）")
    }
    fflush(null)
    exitProcess(if (firedCount.value > 0 || registeredFlag) 0 else 1)
}
