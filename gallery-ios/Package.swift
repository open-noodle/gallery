// swift-tools-version: 6.2
import Foundation
import PackageDescription

// modules.json is the module graph of specs/2026-12-01-native-ios-app-design.md, 4.1. GraphTests holds the sources to it.
struct Graph: Decodable { let modules: [String: [String]] }
let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
let graph = try! JSONDecoder().decode(Graph.self, from: Data(contentsOf: root.appendingPathComponent("modules.json")))

/// Drawing code keeps the prototype's language mode until it is ported (spec 4.1).
let swift5: Set<String> = ["UITimeline"]

let package = Package(
  name: "GalleryKit",
  platforms: [.iOS("26.5"), .macOS(.v26)],
  products: graph.modules.keys.sorted().map { .library(name: $0, targets: [$0]) },
  targets: graph.modules.sorted { $0.key < $1.key }.map { name, sees in
    .target(
      name: name,
      dependencies: sees.sorted().map { .target(name: $0) },
      resources: name == "GalleryStrings" ? [.copy("Generated/strings")] : [],
      swiftSettings: swift5.contains(name) ? [.swiftLanguageMode(.v5)] : []
    )
  } + [
    .testTarget(name: "CoreHTTPTests", dependencies: ["CoreHTTP", "CoreAPI"]),
    .testTarget(name: "CoreModelTests", dependencies: ["CoreModel"]),
    .testTarget(name: "CoreRESTTests", dependencies: ["CoreREST", "CoreHTTP", "CoreModel"]),
    .testTarget(name: "FixtureTests", dependencies: ["CoreModel"]),
    .testTarget(name: "GalleryStringsTests", dependencies: ["GalleryStrings"]),
    .testTarget(name: "GraphTests"),
    .testTarget(name: "UIMotionTests", dependencies: ["UIMotion"]),
  ]
)
