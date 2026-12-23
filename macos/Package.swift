// swift-tools-version:5.9
import PackageDescription

// Clackpad for macOS. Reuses ClackpadCore (and the on-device model wrapper in ClackpadKit) from ../ios.
//  - ClackpadMacCore: Foundation-only logic of the input method (what to do with a key, which apps are
//    left alone, the tools panel's lists). Builds and tests on Linux too.
//  - ClackpadMacUI: AppKit/SwiftUI: the strip, the tools panel, the settings window, clipboard watching.
//  - ClackpadInput: the input method process (InputMethodKit).
//  - ClackpadMacApp: the app people open: turns the input method on, and holds the settings.
//  - ClackpadE2EHost: a plain text window the CI end-to-end check types into. Not shipped.
// scripts/build.sh turns the products into app bundles.
var targets: [Target] = [
    .target(name: "ClackpadMacCore", dependencies: [.product(name: "ClackpadCore", package: "ios")]),
    .testTarget(name: "ClackpadMacCoreTests", dependencies: ["ClackpadMacCore"]),
]
var products: [Product] = []

#if os(macOS)
targets += [
    .target(name: "ClackpadMacUI", dependencies: ["ClackpadMacCore", .product(name: "ClackpadKit", package: "ios")]),
    .executableTarget(name: "ClackpadInput", dependencies: ["ClackpadMacUI"]),
    .executableTarget(name: "ClackpadMacApp", dependencies: ["ClackpadMacUI"]),
    .executableTarget(name: "ClackpadE2EHost"),
    .testTarget(name: "ClackpadMacUITests", dependencies: ["ClackpadMacUI", "ClackpadInput"]),
]
#endif

let package = Package(
    name: "ClackpadMac",
    platforms: [.macOS(.v13)],
    products: products,
    dependencies: [.package(path: "../ios")],
    targets: targets
)
