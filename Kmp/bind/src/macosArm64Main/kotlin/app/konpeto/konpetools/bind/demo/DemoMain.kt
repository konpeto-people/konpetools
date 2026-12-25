package app.konpeto.konpetools.bind.demo

import platform.posix.getpid

/// P0 足場の最小 main。`platform.posix` が link まで通る証明（B の 4 デモの前提確認）。
fun main() {
    println("konpe-bind stub: pid=${getpid()}")
}
