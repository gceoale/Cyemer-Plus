// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "CyemerApp",
    platforms: [.macOS(.v14)],
    targets: [
        .executableTarget(name: "Cyemer", path: "Sources/Cyemer")
    ]
)
