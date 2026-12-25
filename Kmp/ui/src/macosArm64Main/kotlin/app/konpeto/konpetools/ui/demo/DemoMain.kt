package app.konpeto.konpetools.ui.demo

import platform.Foundation.NSProcessInfo

/// P0 足場の最小 main。ObjC interop（platform.Foundation）が link まで通る証明。
/// C はここを「メニュー表示→窓開閉→終了」デモアプへ育てる（plan P1-C）。
fun main() {
    val name = NSProcessInfo.processInfo.processName ?: "?"
    println("konpe-ui stub: processName=$name")
}
