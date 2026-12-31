// swift-tools-version: 6.2
import Foundation
import PackageDescription

// modules.json is the module graph. GraphTests holds the sources to it.
// A folder Tests/<Module>Tests is that module's tests; they may import what the module may. Any other folder in Tests
// names what it needs in modules.json under "tests".
struct Graph: Decodable {
  var modules: [String: [String]]
  let tests: [String: [String]]
  /// Targets of C sources, with what they are compiled with.
  var c: [String: [String: String]]
  /// Other people's packages, at an exact version, for the modules named (SQLite and MapLibre only).
  var external: [String: External]?
  /// Executables for tests only, in Harness/<name>, with what they see. No product names them, so no app links one.
  var harnesses: [String: [String]]?
}
struct External: Decodable {
  let url: String
  let exact: String
  let platforms: [String]
  let `for`: [String]
  var package: String { String(url.split(separator: "/").last ?? "") }
  var condition: TargetDependencyCondition? {
    let named: [Platform] = platforms.compactMap { ["iOS": .iOS, "macOS": .macOS][$0] }
    return named.isEmpty ? nil : .when(platforms: named)
  }
}
let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
let graph: Graph = {
  var graph = try! JSONDecoder().decode(Graph.self, from: Data(contentsOf: root.appendingPathComponent("modules.json")))
  #if os(Linux)
    // The app's rules need nothing of Apple's, so a Linux machine builds and tests them (gallery-ios.yml, "Rules on Linux").
    graph.modules = graph.modules.filter { ["CoreModel", "CoreAPI"].contains($0.key) }
    (graph.c, graph.external, graph.harnesses) = ([:], nil, nil)
  #endif
  return graph
}()

/// Drawing code keeps the prototype's language mode until it is ported.
let swift5: Set<String> = ["UITimeline"]
let resources: [String: [Resource]] = ["GalleryStrings": [.copy("Generated/strings")], "UIDesign": [.copy("Logo")]]

let testFolders = try! FileManager.default.contentsOfDirectory(atPath: root.appendingPathComponent("Tests").path)
  .filter { folder in
    #if os(Linux)
      ["CoreModelTests", "CoreAPITests", "FixtureTests", "GraphTests"].contains(folder)
    #else
      folder.hasSuffix("Tests")
    #endif
  }.sorted()

func needs(_ tests: String) -> [String] {
  if let named = graph.tests[tests] { return named }
  let module = String(tests.dropLast("Tests".count))
  return graph.modules[module].map { [module] + $0 } ?? []
}

let package = Package(
  name: "GalleryKit",
  platforms: [.iOS("26.5"), .macOS(.v26)],
  products: graph.modules.keys.sorted().map { .library(name: $0, targets: [$0]) },
  dependencies: (graph.external ?? [:]).sorted { $0.key < $1.key }.map { .package(url: $0.value.url, exact: Version($0.value.exact)!) },
  targets: graph.modules.sorted { $0.key < $1.key }.map { name, sees in
    .target(
      name: name,
      dependencies: sees.sorted().map { .target(name: $0) } + (graph.external ?? [:]).sorted { $0.key < $1.key }
        .filter { $0.value.for.contains(name) }
        .map { .product(name: $0.key, package: $0.value.package, condition: $0.value.condition) },
      resources: resources[name] ?? [],
      swiftSettings: swift5.contains(name) ? [.swiftLanguageMode(.v5)] : []
    )
  } + graph.c.sorted { $0.key < $1.key }.map { name, defines in
    .target(
      name: name,
      exclude: ["README.md"],
      // Other people's code, taken as it is, so its warnings are not ours.
      cSettings: defines.sorted { $0.key < $1.key }.map { .define($0.key, to: $0.value) }
        + ["shorten-64-to-32", "ambiguous-macro", "#warnings"].map { .disableWarning($0) }
    )
  } + (graph.harnesses ?? [:]).sorted { $0.key < $1.key }.map { name, sees in
    .executableTarget(name: name, dependencies: sees.sorted().map { .target(name: $0) }, path: "Harness/\(name)")
  } + testFolders.map { name in
    .testTarget(name: name, dependencies: needs(name).sorted().map { .target(name: $0) })
  }
)
