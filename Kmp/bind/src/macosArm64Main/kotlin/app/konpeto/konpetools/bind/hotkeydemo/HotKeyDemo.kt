package app.konpeto.konpetools.bind.hotkeydemo

import kotlin.concurrent.AtomicInt
import kotlinx.cinterop.CValuesRef
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.cValue
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.value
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
import platform.posix.fflush

/// デモ ①（P1-B）: Carbon `RegisterEventHotKey` + イベントコールバック（トランポリン）。
///
/// Swift 側 HotKeyCenter の対応物（ Sources/HotKeyCenter.swift ）:
/// 1. `InstallEventHandler(GetEventDispatcherTarget(), トランポリン, kEventClassKeyboard /
///    kEventHotKeyPressed)` — C コールバック入口は `staticCFunction`（コンテキストは
///    ファイルスコープ変数で回す。Swift の singleton 相当）。
/// 2. `RegisterEventHotKey(keyCode, modifiers, EventHotKeyID(signature, id), 目標, 0, &ref)`。
/// 3. イベントは `GetEventParameter(kEventParamDirectObject, typeEventHotKeyID)` で id を取る。
/// 4. イベント配送はメインの CFRunLoop 経由 → `CFRunLoopRunInMode` で待つ。
///
/// デモの自己検証範囲（plan の合意どおり）:
/// - **実機キー入力がない環境では「登録成功＋ハンドラ生存」まで**を green とする。
/// - ⌘⌥⇧H を実際に押せる環境（GUI セッションのターミナル）では "HOTKEY FIRED" が出る。
///   発火ログの提出手順は P1-REPORT.md（ユーザー実機待ち項目）に記載。
///
/// 注意: K/N の `staticCFunction` はローカルをキャプチャできない（C 関数ポインタは
/// クロージャを持てないため）。状態はトップレベルの AtomicInt で共有する。
private const val TAG = "bind-hotkey-demo"

/// トランポリンから叩く発火カウント（Swift の HotKeyCenter.shared 相当の全局状態）。
private val firedCount = AtomicInt(0)
private var lastHotKeyId = AtomicInt(0)

/// C 側イベントハンドラのトランポリン。GetEventParameter で EventHotKeyID.id を取り、
/// カウントする（ハンドラが生存していれば呼ばれる = 検証のポイント）。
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
            }
        }
    }
    0 // noErr
}

@OptIn(ExperimentalForeignApi::class)
fun main(args: Array<String>) {
    // --- 1) イベントハンドラをインストール（全キー共通の受け口・HotKeyCenter と同じ1個だけ）。
    memScoped {
        val eventType = alloc<EventTypeSpec>()
        eventType.eventClass = kEventClassKeyboard
        eventType.eventKind = kEventHotKeyPressed
        val handlerRef = alloc<platform.carbon.EventHandlerRefVar>()
        val installStatus = InstallEventHandler(
            GetEventDispatcherTarget(), hotKeyTrampoline, 1u, eventType.ptr, null, handlerRef.ptr
        )
        println("$TAG InstallEventHandler status=$installStatus handlerRef=${handlerRef.value != null}")
        if (installStatus != 0 || handlerRef.value == null) {
            println("$TAG FAIL: イベントハンドラを入れられなかった（GUI セッション外の可能性）")
            fflush(null)
            return
        }

        // --- 2) ホットキー登録（⌘⌥⇧H・衝突しにくい組合せ。signature="KPTD" id=1）。
        // pass-by-value の C 構造体は cValue ビルダで渡す（alloc 実体は使えない）。
        val hotKeyId = cValue<EventHotKeyID> {
            signature = 0x4B505444u // 'KPTD'
            id = 1u
        }
        val modifiers = (cmdKey or shiftKey or optionKey)
        val hkRef = alloc<platform.carbon.EventHotKeyRefVar>()
        val status = RegisterEventHotKey(
            kVK_ANSI_H.toUInt(), modifiers.toUInt(), hotKeyId,
            GetEventDispatcherTarget(), 0u, hkRef.ptr
        )
        if (status != 0 || hkRef.value == null) {
            println("$TAG FAIL: RegisterEventHotKey status=$status（衝突 -9873/eventHotKeyExistsErr 等）")
            fflush(null)
            return
        }
        println("$TAG REGISTERED ⌘⌥⇧H (keyCode=${kVK_ANSI_H}) — 発火待ち（押せる環境で ⌘⌥⇧H）")
        fflush(null)

        // --- 3) CFRunLoop で最大 waitSeconds（既定 5s）待つ（0.5s スライス。発火即終了）。
        // `wait:<秒>` 引数で延長可（ユーザー実機発火テスト用: `kexe wait:30`）。
        val waitSeconds = args.firstOrNull { it.startsWith("wait:") }
            ?.removePrefix("wait:")?.toDoubleOrNull() ?: 5.0
        val sliceSeconds = 0.5
        val maxSlices = (waitSeconds / sliceSeconds).toInt().coerceAtLeast(1)
        var waitedSlices = 0
        while (waitedSlices < maxSlices && firedCount.value == 0) {
            CFRunLoopRunInMode(kCFRunLoopDefaultMode, sliceSeconds, true)
            waitedSlices += 1
        }

        if (firedCount.value > 0) {
            println("$TAG HOTKEY FIRED count=${firedCount.value} hotKeyID=${lastHotKeyId.value}")
            println("$TAG demo-hotkey: GREEN（発火確認）")
        } else {
            println("$TAG 発火なし（${(sliceSeconds * waitedSlices)}s 待機）— 実機キー入力が無い環境では想定内。")
            println("$TAG 自己検証到達点: 登録成功 + ハンドラ生存 = HEADLESS-GREEN（発火ログはユーザー提出待ち）")
        }
        fflush(null)
    }
}
