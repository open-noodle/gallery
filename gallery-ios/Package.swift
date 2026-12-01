// swift-tools-version: 6.2
import Foundation
import PackageDescription

// modules.json is the module graph of specs/2026-12-01-native-ios-app-design.md, 4.1. GraphTests holds the sources to it.
// A folder Tests/<Module>Tests is that module's tests; they may import what the module may. Any other folder in Tests
// names what it needs in modules.json under "tests".
struct Graph: Decodable {
  let modules: [String: [String]]
  let tests: [String: [String]]
}
let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
let graph = try! JSONDecoder().decode(Graph.self, from: Data(contentsOf: root.appendingPathComponent("modules.json")))

/// Drawing code keeps the prototype's language mode until it is ported (spec 4.1).
let swift5: Set<String> = ["UITimeline"]
let resources: [String: [Resource]] = ["GalleryStrings": [.copy("Generated/strings")]]

let testFolders = try! FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent("Tests").path)
  .filter { $0.hasSuffix("Tests") }.sorted()

func needs(_ tests: String) -> [String] {
  if let named = graph.tests[tests] { return named }
  let module = String(tests.dropLast("Tests".count))
  return graph.modules[module].map { [module] + $0 } ?? []
}

let package = Package(
  name: "GalleryKit",
  platforms: [.iOS("26.5"), .macOS(.v26)],
  products: graph.modules.keys.sorted().map { .library(name: $0, targets: [$0]) },
  targets: graph.modules.sorted { $0.key < $1.key }.map { name, sees in
    .target(
      name: name,
      dependencies: sees.sorted().map { .target(name: $0) },
      resources: resources[name] ?? [],
      swiftSettings: swift5.contains(name) ? [.swiftLanguageMode(.v5)] : []
    )
  } + testFolders.map { name in
    .testTarget(name: name, dependencies: needs(name).sorted().map { .target(name: $0) })
  }
)
