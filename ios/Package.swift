// swift-tools-version:5.7
import PackageDescription

let package = Package(
    name: "ClackpadCore",
    platforms: [.iOS(.v15), .macOS(.v12)],
    products: [
        .library(name: "ClackpadCore", targets: ["ClackpadCore"]),
    ],
    targets: [
        .target(name: "ClackpadCore"),
        .testTarget(name: "ClackpadCoreTests", dependencies: ["ClackpadCore"]),
    ]
)
