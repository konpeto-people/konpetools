import Foundation
import Darwin
import KonpeToolsCore

/// `KonpeTools --lt-serve` — プレゼンツールサーバの**ヘッドレスモード**（P23 §2.4 / plan P-C）。
/// メニューバー UI を立てずに HTTP サーバだけ起こして foreground で待つ。
/// ブラックボックス検査（`scripts/lt-check/check-api.sh`）はこのモードの stdout からトークンを読む。
/// 本来の運用（メニューのトグル）では P-E でこのオーケストレーションを UI 側から呼ぶ。
enum PresentationServe {
    /// 起動して返らない（exit するまで戻るな）
    static func run() -> Never {
        let envPort = ProcessInfo.processInfo.environment["PORT"]
        let port = UInt16(envPort ?? "") ?? 8787 // `PORT=` 空値は既定（TS と同じ読み方。0 扱いにしてポートを毎回ぶらせない）

        let state = PresentationState(baseUrl: "") // base は解決済みならその値。空の間はリクエスト origin に落ちる（P-D で funnel/LAN 解決）
        let server = PresentationServer(port: port, state: state)
        do {
            try server.start()
        } catch {
            FileHandle.standardError.write(Data("プレゼンツールサーバ起動失敗: \(error)\n".utf8))
            exit(1)
        }

        logURLs(state: state, port: port)

        // SIGINT/SIGTERM で素直に終わる（保存フックは P-D でここに繋ぐ。caffeinate 由来の子は子だけ死ぬ）
        for sig in [SIGINT, SIGTERM] {
            signal(sig) { _ in _exit(0) }
        }
        dispatchMain() // シリアルキューが生きている間 FOREGROUND で待つ。返ってはいけない
    }

    /// 4 URL を stdout へ。**検査スクリプトはここからトークンを拾う**（/p/…/d/…/h/…/m/… の 22 字）
    private static func logURLs(state: PresentationState, port: UInt16) {
        let base = LANOrigin(port: port) ?? "http://localhost:\(port)"
        let t = state.session.tokens
        let lines = [
            "プレゼンツールサーバ起動 \(base)",
            "  参加者 \(base)/p/\(t.p)",
            "  上映  \(base)/d/\(t.d)",
            "  司会  \(base)/h/\(t.h)",
            "  マイク \(base)/m/\(t.m)",
            "  この Mac  http://127.0.0.1:\(port)",
        ]
        FileHandle.standardOutput.write(Data((lines.joined(separator: "\n") + "\n").utf8))
    }

    /// LAN の IPv4（en0/en1 系の先頭）。無ければ nil（localhost 表示に落ちる）
    static func LANOrigin(port: UInt16) -> String? {
        var ifaddrPtr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddrPtr) == 0, let first = ifaddrPtr else { return nil }
        defer { freeifaddrs(ifaddrPtr) }
        var ip: String?
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let p = ptr {
            let flags = Int32(p.pointee.ifa_flags)
            let name = String(cString: p.pointee.ifa_name)
            if let addr = p.pointee.ifa_addr, addr.pointee.sa_family == UInt8(AF_INET),
               (flags & IFF_UP) != 0, (flags & IFF_LOOPBACK) == 0, name.hasPrefix("en") || name.hasPrefix("awdl") {
                var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 {
                    ip = String(cString: host)
                    if name == "en0" { break } // 有線/主インターフェース優先
                }
            }
            ptr = p.pointee.ifa_next
        }
        guard let found = ip else { return nil }
        return "http://\(found):\(port)"
    }
}
