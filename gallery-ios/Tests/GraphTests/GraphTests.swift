import Foundation
import Testing

/// Holds every import to modules.json, and the plain modules to Foundation and the like (spec 4.1). SwiftPM alone lets a
/// target import what a target it sees depends on.
struct GraphTests {
  struct Graph: Decodable {
    let modules: [String: [String]]
    let plain: [String]
    /// C targets, which only a module that names them sees.
    let c: [String: [String: String]]
    let appleInPlain: [String]
    /// Other people's packages, and the modules that may import them.
    let external: [String: External]
  }

  struct External: Decodable {
    let url: String
    let exact: String
    let `for`: [String]
  }

  static let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
  static let graph = try! JSONDecoder().decode(Graph.self, from: Data(contentsOf: root.appendingPathComponent("modules.json")))

  static func imports(_ source: String) -> [String] {
    let kinds: Set<Substring> = ["struct", "class", "enum", "protocol", "func", "typealias", "var", "let"]
    return source.split(separator: "\n").compactMap { line in
      let words = line.split { $0 == " " || $0 == "\t" }
      guard let at = words.firstIndex(of: "import"), at + 1 < words.count,
            words[..<at].allSatisfy({ $0.hasPrefix("@") || ["public", "package", "internal", "fileprivate", "private"].contains($0) })
      else { return nil }
      let name = kinds.contains(words[at + 1]) && at + 2 < words.count ? words[at + 2] : words[at + 1]
      return String(name.prefix { $0 != "." && $0 != ";" })
    }
  }

  static func violations(module: String, source: String) -> [String] {
    let allowed = Set(graph.modules[module] ?? [])
    return imports(source).filter { name in
      if graph.modules[name] != nil || graph.c[name] != nil { return !allowed.contains(name) }
      if let package = graph.external[name] { return !package.for.contains(module) }
      return graph.plain.contains(module) && !graph.appleInPlain.contains(name)
    }
  }

  @Test func everyImportIsAllowed() throws {
    let sources = Self.root.appendingPathComponent("Sources")
    let modules = try FileManager.default.contentsOfDirectory(atPath: sources.path).filter { !$0.hasPrefix(".") }
    #expect(Set(modules) == Set(Self.graph.modules.keys).union(Self.graph.c.keys))
    var files = 0
    for module in modules where Self.graph.c[module] == nil {
      let walk = FileManager.default.enumerator(at: sources.appendingPathComponent(module), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        files += 1
        let found = Self.violations(module: module, source: try String(contentsOf: file, encoding: .utf8))
        #expect(found.isEmpty, "\(module)/\(file.lastPathComponent) imports \(found)")
      }
    }
    #expect(files >= Self.graph.modules.count)
  }

  @Test func aFeatureNeverSeesAnotherFeatureOrAnImplementation() {
    let implementations: Set<String> = ["CoreDB", "CoreSync", "CoreDevice", "GalleryPhotos", "CoreHTTP"]
    for (module, sees) in Self.graph.modules where module.hasPrefix("Feature") {
      #expect(sees.allSatisfy { !$0.hasPrefix("Feature") && !implementations.contains($0) }, "\(module)")
    }
    for module in Self.graph.plain {
      #expect((Self.graph.modules[module] ?? ["?"]).allSatisfy { Self.graph.plain.contains($0) || Self.graph.c[$0] != nil }, "\(module)")
    }
  }

  /// Spec 4.1: an extension sees CoreModel, CoreHTTP and one small shared target of its own, which sees no more than they do
  /// (CoreHTTP brings CoreAPI). GalleryStrings, which sees nothing, gives the extensions' texts the nine locales (31).
  static let extensionTargets: [String: String] = ["Widgets": "HomeWidgets", "Share": "ShareHandOver", "BackgroundUpload": "ShareHandOver"]
  /// The one module of the app that reads what an extension hands over, where the app does not do it itself.
  static let receivers: [String: String] = ["ShareHandOver": "CoreBackup"]

  static func extensionViolations(_ name: String, source: String) -> [String] {
    let allowed = Set(["CoreModel", "CoreHTTP", "GalleryStrings"] + [extensionTargets[name]].compactMap { $0 })
    return imports(source).filter { (graph.modules[$0] != nil || graph.c[$0] != nil) && !allowed.contains($0) }
  }

  @Test func extensionsSeeLittle() throws {
    for shared in Self.extensionTargets.values {
      #expect(Set(Self.graph.modules[shared] ?? ["?"]).isSubset(of: ["CoreModel", "CoreAPI", "CoreHTTP"]), "\(shared)")
      let builders = Self.graph.modules.filter { $0.value.contains(shared) }.map(\.key)
      #expect(builders.allSatisfy { $0 == Self.receivers[shared] }, "\(shared) is the extension's: only its receiver builds on it")
    }
    var files = 0
    for name in ["Widgets", "Share", "BackgroundUpload"] {
      let walk = FileManager.default.enumerator(at: Self.root.appendingPathComponent("Extensions/\(name)"), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" {
        files += 1
        let found = Self.extensionViolations(name, source: try String(contentsOf: file, encoding: .utf8))
        #expect(found.isEmpty, "\(name)/\(file.lastPathComponent) imports \(found)")
      }
    }
    #expect(files >= 3)
    #expect(Self.extensionViolations("Widgets", source: "import HomeWidgets\nimport WidgetKit\nimport CoreModel").isEmpty)
    #expect(Self.extensionViolations("Widgets", source: "import CoreDB") == ["CoreDB"])
    #expect(Self.extensionViolations("Share", source: "import HomeWidgets") == ["HomeWidgets"])
  }

  @Test func theCheckCanFail() {
    #expect(Self.violations(module: "CoreModel", source: "import UIKit") == ["UIKit"])
    #expect(Self.violations(module: "CoreDevice", source: "import Foundation\nimport Photos\n") == ["Photos"])
    #expect(Self.violations(module: "FeatureConnect", source: "@testable import CoreDB") == ["CoreDB"])
    #expect(Self.violations(module: "FeatureConnect", source: "public import struct CoreSync.Engine") == ["CoreSync"])
    #expect(Self.violations(module: "CoreAPI", source: "  internal import CoreHTTP") == ["CoreHTTP"])
    #expect(Self.violations(module: "FeatureConnect", source: "import CSQLite") == ["CSQLite"])
    #expect(Self.violations(module: "CoreSync", source: "import CSQLite") == ["CSQLite"])
    #expect(Self.violations(module: "CoreDB", source: "import SQLite3") == ["SQLite3"])
    #expect(Self.violations(module: "CoreDB", source: "internal import CSQLite").isEmpty)
    #expect(Self.violations(module: "FeatureConnect", source: "import SwiftUI\nimport CoreAPI").isEmpty)
    #expect(Self.violations(module: "CoreModel", source: "// import UIKit").isEmpty)
    #expect(Self.violations(module: "FeaturePeople", source: "import MapLibre") == ["MapLibre"])
    #expect(Self.violations(module: "CoreModel", source: "import MapLibre") == ["MapLibre"])
    #expect(Self.violations(module: "FeaturePlaces", source: "#if canImport(MapLibre)\nimport MapLibre\n#endif").isEmpty)
  }

  /// Spec 4.8: a bundled SQLite and MapLibre, nothing else, each at one released version so a build is the same build.
  @Test func otherPeoplesPackagesAreFewAndPinned() {
    #expect(Set(Self.graph.external.keys) == ["MapLibre"])
    for (name, package) in Self.graph.external {
      #expect(package.exact.wholeMatch(of: /\d+\.\d+\.\d+/) != nil, "\(name) is not at one released version")
      #expect(package.url.hasPrefix("https://github.com/"), "\(name)")
      #expect(package.for.allSatisfy { $0.hasPrefix("Feature") }, "\(name) belongs behind a feature, not in the core")
    }
  }
}
