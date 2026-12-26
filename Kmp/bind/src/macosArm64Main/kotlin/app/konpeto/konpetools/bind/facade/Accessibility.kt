@file:OptIn(ExperimentalForeignApi::class)

package app.konpeto.konpetools.bind.facade

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.AppKit.NSRunningApplication
import platform.AppKit.NSWorkspace
import platform.ApplicationServices.AXIsProcessTrusted
import platform.ApplicationServices.AXIsProcessTrustedWithOptions
import platform.ApplicationServices.AXUIElementCopyAttributeValue
import platform.ApplicationServices.AXUIElementCreateApplication
import platform.ApplicationServices.AXUIElementRef
import platform.ApplicationServices.AXValueGetValue
import platform.ApplicationServices.AXValueRef
import platform.ApplicationServices.kAXFocusedAttribute
import platform.ApplicationServices.kAXFocusedWindowAttribute
import platform.ApplicationServices.kAXPositionAttribute
import platform.ApplicationServices.kAXSizeAttribute
import platform.ApplicationServices.kAXTitleAttribute
import platform.ApplicationServices.kAXTrustedCheckOptionPrompt
import platform.ApplicationServices.kAXValueTypeCGPoint
import platform.ApplicationServices.kAXValueTypeCGSize
import platform.ApplicationServices.kAXWindowsAttribute
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFBooleanGetValue
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetCStringPtr
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGPoint
import platform.CoreGraphics.CGSize
// 27.3 新シンボル（自作 appservices.def・extern 宣言 + framework リンク）。
import app.konpeto.konpetools.bind.appservices.kAXTrustedCheckOptionTargetBundleIdentifier
import app.konpeto.konpetools.bind.appservices.kAXTrustedCheckTargetAllApplications

/// 製品化 facade ②（P2-R1）: Accessibility（AXUIElement）読み取り。
///
/// 機能: 信頼判定（グローバル / **27.3 ターゲット単位**）+ frontmost アプリ +
/// focused window の position/size + ウィンドウ列挙（title/focused/rect）。
/// 書き込み（AXUIElementSetAttributeValue）は P2-R2 のタイル実装で足す（R1 は読み取りのみ）。
///
/// **許可モデル（macOS 27.3・ラウンド4で確定）**: 27.3 で AX 許可が分割され、
/// 「アクセシビリティ」ペインは支援技術専用。本 facade のような一般 AX アプリの許可先は
/// **「システムとアプリ保護のオーバーライド」（System & App Protection Override）**。
/// `prompt=true` のダイアログは 27.3 では出ず、要求は Recently Requested に記録されるだけ
/// （= 許可導線はアプリ側が持たないと詰まる。手順は `Kmp/bind/scripts/demo-ax.sh --grant-help`）。
/// 27.3 のオーバーライドは**ターゲット単位 scoped**（Ask First / At Any Time）で、
/// [isTrustedForTargets] がその判定口（新オプション kAXTrustedCheckOptionTargetBundleIdentifier、
/// 同定数 kAXTrustedCheckTargetAllApplications は**自作 .def 経由** — 同梱 klib は旧 SDK 生成で未収録）。
///
/// K/N 陷阱（実測済み・再現勿れ）: `kAX*Attribute`（CFSTR マクロ）は Kotlin String に畳まれる
/// → `CFStringCreateWithCString` で CFStringRef に変換して渡す。`CFDictionaryRef as? NSDictionary`
/// は不可（常に null）→ 辞書は素の CF API で組む/読む。AX/CF 参照の解放は K/N 自動 RC に任せる。
/// 座標系: **AX の position は左上原点**（kb-window-tiling）。

/// ウィンドウ矩形（AX 左上原点座標系）。
data class AxRect(val x: Double, val y: Double, val width: Double, val height: Double)

/// 対象アプリ（frontmost 選択・bundle id 名指しの結果）。
data class AxTarget(val name: String, val pid: Int, val bundleId: String?)

/// ウィンドウ 1 枚の情報。読み取り失敗要素は rect=null / errorCode に理由を残す。
data class AxWindow(
    val title: String?,
    val focused: Boolean,
    val rect: AxRect?,
    val errorCode: Int? = null,
)

/// focused window 読み取り結果（失敗理由を呼び出し側が判別できる形 — TCC ガイドの
/// 「許可なし=APIDisabled を分岐」要件対応）。
sealed interface AxFocusedWindowResult {
    data class Ok(val window: AxWindow) : AxFocusedWindowResult
    /** アクセシビリティ権限なし（kAXErrorAPIDisabled=-25211 等）。27.3 では Override ペインへ。 */
    data class PermissionDenied(val status: Int) : AxFocusedWindowResult
    /** 権限以外の失敗（対象無応答 / 属性なし 等）。 */
    data class Error(val status: Int, val reason: String) : AxFocusedWindowResult
}

/// AXError の代表値を人間可読に（facade 公開用 — demo 側の実装は demo のまま据え置き）。
fun axErrorReason(code: Int): String = when (code) {
    0 -> "kAXErrorSuccess"
    -25200 -> "kAXErrorFailure"
    -25202 -> "kAXErrorInvalidUIElement"
    -25204 -> "kAXErrorCannotComplete(対象アプリが無応答/タイミング)"
    -25205 -> "kAXErrorAttributeUnsupported"
    -25211 -> "kAXErrorAPIDisabled(アクセシビリティ権限なし — 27.3 では『システムとアプリ保護のオーバーライド』で許可)"
    -25212 -> "kAXErrorNoValue"
    else -> "AXError($code)"
}

/// Accessibility 読み取り facade（プロセス内グローバル・メインスレッド推奨）。
object BindAccessibility {
    /// グローバルな信頼判定（= 許可 ON か）。27.3 のターゲット単位許可は [isTrustedForTargets]。
    fun isTrusted(): Boolean = AXIsProcessTrusted()

    /**
     * 許可を要求する。`prompt=true` でも **macOS 27.3 ではダイアログは出ない**
     * （要求が設定の Recently Requested に記録されるだけ・ラウンド4実測）。
     * 戻り値は「現時点の trusted」で、要求後に変更が即反映される保証はない
     * （反映されたら次の [isTrusted] で true になる）。
     */
    @OptIn(ExperimentalForeignApi::class)
    fun requestAccess(prompt: Boolean = true): Boolean {
        val options = CFDictionaryCreateMutable(
            null, 0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        if (prompt) CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
        return AXIsProcessTrustedWithOptions(options)
    }

    /// 27.3 の**ターゲット単位**信頼: [bundleIds] の全アプリに対して今このプロセスが
    /// アクセス可能か。**新オプション定数が解決できない（27.3 未満 OS）なら null**（判定不能）。
    /// 戻り値は advisory（Apple リファレンス: 結果は参考値。実際の API 呼び出しは対象側で
    /// 再度拒否されうる。キャッシュ禁止 — Access can change at any time）。
    @OptIn(ExperimentalForeignApi::class)
    fun isTrustedForTargets(bundleIds: List<String>): Boolean? {
        if (bundleIds.isEmpty()) return null
        val key = kAXTrustedCheckOptionTargetBundleIdentifier ?: return null // weak import: 27.3 未満は null
        val value: platform.CoreFoundation.CFTypeRef? = memScoped {
            if (bundleIds.size == 1) {
                CFStringCreateWithCString(null, bundleIds.first(), kCFStringEncodingUTF8)
            } else {
                // CFArrayRef 版（複数指定）。kCFTypeArrayCallBacks は .ptr で渡せる（辞書 callbacks と同型）。
                val arr = platform.CoreFoundation.CFArrayCreateMutable(
                    null, 0L,
                    platform.CoreFoundation.kCFTypeArrayCallBacks.ptr,
                ) ?: return null
                for (b in bundleIds) {
                    platform.CoreFoundation.CFArrayAppendValue(
                        arr, CFStringCreateWithCString(null, b, kCFStringEncodingUTF8)
                    )
                }
                arr
            }
        } ?: return null
        val options = CFDictionaryCreateMutable(
            null, 0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
        CFDictionaryAddValue(options, key, value)
        return AXIsProcessTrustedWithOptions(options)
    }

    /// 「全アプリ対象」のターゲット単位信頼（27.3・kAXTrustedCheckTargetAllApplications）。
    /// 定数解決不能（27.3 未満 OS）なら null。
    @OptIn(ExperimentalForeignApi::class)
    fun isTrustedForAllApplications(): Boolean? {
        val key = kAXTrustedCheckOptionTargetBundleIdentifier ?: return null
        val all = kAXTrustedCheckTargetAllApplications ?: return null
        val options = CFDictionaryCreateMutable(
            null, 0L,
            kCFTypeDictionaryKeyCallBacks.ptr,
            kCFTypeDictionaryValueCallBacks.ptr,
        )
        CFDictionaryAddValue(options, kAXTrustedCheckOptionPrompt, kCFBooleanTrue)
        CFDictionaryAddValue(options, key, all)
        return AXIsProcessTrustedWithOptions(options)
    }

    /// 最前面アプリ（許可なしでも取れる — NSWorkspace 側）。取れなければ null。
    fun frontmostApplication(): AxTarget? =
        NSWorkspace.sharedWorkspace.frontmostApplication?.toTarget()

    /// bundle id 名指しで起動中アプリを引く（先頭）。
    fun application(bundleId: String): AxTarget? =
        NSRunningApplication.runningApplicationsWithBundleIdentifier(bundleId)
            .filterIsInstance<NSRunningApplication>().firstOrNull()?.toTarget()

    /// focused window を読む。失敗理由（権限なし/属性なし 等）は結果型で返す。
    @OptIn(ExperimentalForeignApi::class)
    fun focusedWindow(pid: Int): AxFocusedWindowResult {
        val app = AXUIElementCreateApplication(pid)
            ?: return AxFocusedWindowResult.Error(Int.MIN_VALUE, "AXUIElementCreateApplication -> null")
        val result = readFocusedWindow(app)
        return when {
            result.window.rect != null -> AxFocusedWindowResult.Ok(result.window)
            result.status == -25211 || result.status == -25204 && !isTrusted() ->
                AxFocusedWindowResult.PermissionDenied(result.status)
            result.status != null -> AxFocusedWindowResult.Error(result.status, axErrorReason(result.status))
            else -> AxFocusedWindowResult.Error(Int.MIN_VALUE + 1, "focused window の rect が読めない（null 要素）")
        }
    }

    /// アプリのウィンドウ列表（kAXWindowsAttribute）を列挙する。権限なしなら空 list。
    @OptIn(ExperimentalForeignApi::class)
    fun windows(pid: Int): List<AxWindow> {
        val app = AXUIElementCreateApplication(pid) ?: return emptyList()
        val arrayRef = copyAttributeValue(app, kAXWindowsAttribute) ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        val windowsArray = arrayRef as platform.CoreFoundation.CFArrayRef? ?: return emptyList()
        val out = mutableListOf<AxWindow>()
        val count = CFArrayGetCount(windowsArray)
        for (i in 0 until count) {
            val element = CFArrayGetValueAtIndex(windowsArray, i) ?: continue
            @Suppress("UNCHECKED_CAST")
            val win = element as AXUIElementRef? ?: continue
            out += readWindow(win)
        }
        return out
    }

    // ---- 内部 ----

    private fun NSRunningApplication.toTarget(): AxTarget =
        AxTarget(localizedName ?: bundleIdentifier ?: "?", processIdentifier, bundleIdentifier)

    private class FocusedRead(val window: AxWindow, val status: Int?)

    @OptIn(ExperimentalForeignApi::class)
    private fun readFocusedWindow(app: AXUIElementRef): FocusedRead {
        val ref = copyAttributeValue(app, kAXFocusedWindowAttribute)
            ?: return FocusedRead(AxWindow(null, true, null, lastStatus), lastStatus)
        @Suppress("UNCHECKED_CAST")
        val win = ref as AXUIElementRef?
            ?: return FocusedRead(AxWindow(null, true, null, null), null)
        return FocusedRead(readWindow(win, focused = true), null)
    }

    /// ウィンドウ要素 1 枚から title/focused/position/size を読む。
    @OptIn(ExperimentalForeignApi::class)
    private fun readWindow(win: AXUIElementRef, focused: Boolean? = null): AxWindow {
        val titleRef = copyAttributeValue(win, kAXTitleAttribute)
        val title = titleRef?.let {
            @Suppress("UNCHECKED_CAST")
            cfToKString(it as CFStringRef?)
        }
        val focusedValue = focused ?: copyAttributeValue(win, kAXFocusedAttribute)?.let {
            @Suppress("UNCHECKED_CAST")
            CFBooleanGetValue(it as platform.CoreFoundation.CFBooleanRef?)
        } ?: false
        val pos = copyAttributeValue(win, kAXPositionAttribute)?.let {
            @Suppress("UNCHECKED_CAST")
            val v = it as AXValueRef?
            memScoped {
                val p = alloc<CGPoint>()
                if (v != null && AXValueGetValue(v, kAXValueTypeCGPoint, p.ptr)) p.x to p.y else null
            }
        }
        val size = copyAttributeValue(win, kAXSizeAttribute)?.let {
            @Suppress("UNCHECKED_CAST")
            val v = it as AXValueRef?
            memScoped {
                val s = alloc<CGSize>()
                if (v != null && AXValueGetValue(v, kAXValueTypeCGSize, s.ptr)) s.width to s.height else null
            }
        }
        val rect = if (pos != null && size != null) AxRect(pos.first, pos.second, size.first, size.second) else null
        return AxWindow(title, focusedValue, rect, if (rect == null) lastStatus else null)
    }

    /** 属性値の読み出し。失敗時 [lastStatus] に AXError を残す（simple but explicit な理由:
     * facade の各戻り値に status を行き渡らせず簡潔に保つため、最後の失敗を参照できる形にする）。 */
    @OptIn(ExperimentalForeignApi::class)
    private fun copyAttributeValue(element: AXUIElementRef, attrName: String): platform.CoreFoundation.CFTypeRef? {
        return memScoped {
            val attr = CFStringCreateWithCString(null, attrName, kCFStringEncodingUTF8)
                ?: run { lastStatus = Int.MIN_VALUE; return@memScoped null }
            val out = alloc<CFTypeRefVar>()
            val st = AXUIElementCopyAttributeValue(element, attr, out.ptr)
            lastStatus = st
            if (st == 0) out.value else null
        }
    }

    /** 直近の AXUIElementCopyAttributeValue 失敗コード（内部用ミュータブル状態）。 */
    private var lastStatus: Int? = null
}

/** CFStringRef → Kotlin String（速路 CFStringGetCStringPtr。NULL 終端の確保は cinterop 型で可）。 */
@OptIn(ExperimentalForeignApi::class)
internal fun cfToKString(ref: CFStringRef?): String? {
    ref ?: return null
    return CFStringGetCStringPtr(ref, kCFStringEncodingUTF8)?.toKString()
}
