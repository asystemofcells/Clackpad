// swift-tools-version:5.9
import PackageDescription

// Two libraries:
//  - ClackpadCore: Foundation-only logic (typing engine, lexicon, notes, dictionary,
//    analytics, extensions, layout maths, tools logic). Builds and tests on Linux
//    (`swift test` inside the swift:6.0.3-noble image, see ios/README.md).
//  - ClackpadKit: UIKit/SwiftUI views shared by the keyboard extension and the
//    container app (board, tools panel, settings preview). Every file is wrapped in
//    `#if canImport(UIKit)`, so on Linux it compiles to an empty module.
let package = Package(
    name: "ClackpadCore",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [
        .library(name: "ClackpadCore", targets: ["ClackpadCore"]),
        .library(name: "ClackpadKit", targets: ["ClackpadKit"]),
    ],
    targets: [
        .target(name: "ClackpadCore"),
        .target(name: "ClackpadKit", dependencies: ["ClackpadCore"]),
        .testTarget(name: "ClackpadCoreTests", dependencies: ["ClackpadCore"]),
    ]
)
