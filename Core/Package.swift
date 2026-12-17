// swift-tools-version: 6.0
import PackageDescription

// KonpeTools 共有コア。プラットフォーム非依存（AppKit / UIKit を import しない）で、
// macOS シェルと将来の iPad シェルの両方から引かれる（D-7）。
let package = Package(
    name: "KonpeToolsCore",
    platforms: [
        .macOS(.v14),
        .iOS(.v17),
    ],
    products: [
        .library(name: "KonpeToolsCore", targets: ["KonpeToolsCore"]),
    ],
    targets: [
        .target(name: "KonpeToolsCore"),
        .testTarget(name: "KonpeToolsCoreTests", dependencies: ["KonpeToolsCore"]),
    ]
)
