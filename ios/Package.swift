// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "PokepokeKit",
    platforms: [.iOS(.v16), .macOS(.v13)],
    products: [
        .library(name: "PokepokeKit", targets: ["PokepokeKit"]),
        .library(name: "PokepokeUI", targets: ["PokepokeUI"]),
    ],
    targets: [
        // Pure logic: gestures, kiss detection, regions, heatmap, chat payloads, connectors. No UIKit.
        .target(name: "PokepokeKit"),
        // SwiftUI touch surface built on PokepokeKit.
        .target(name: "PokepokeUI", dependencies: ["PokepokeKit"], resources: [.process("Resources")]),
        .testTarget(name: "PokepokeKitTests", dependencies: ["PokepokeKit"]),
    ]
)
