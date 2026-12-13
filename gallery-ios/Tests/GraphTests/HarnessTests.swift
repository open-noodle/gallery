import Foundation
import Testing

/// The kill harness (G1) is a test's executable: it sees what modules.json gives it, no product names it, and nothing the app
/// is built from mentions it or a way to kill the process.
struct HarnessTests {
  struct Declared: Decodable {
    let harnesses: [String: [String]]
  }

  static let harnesses = try! JSONDecoder().decode(
    Declared.self, from: Data(contentsOf: GraphTests.root.appendingPathComponent("modules.json"))
  ).harnesses

  /// What only a harness may say.
  static let killing = #"\bSIGKILL\b|kill\(getpid|BackupKillHarness|Killer\b"#

  static func files(_ folder: String) throws -> [URL] {
    let walk = FileManager.default.enumerator(at: GraphTests.root.appendingPathComponent(folder), includingPropertiesForKeys: nil)
    return (walk?.allObjects as? [URL] ?? []).filter { $0.pathExtension == "swift" }
  }

  @Test func aHarnessImportsWhatItDeclares() throws {
    #expect(Set(Self.harnesses.keys) == ["BackupKillHarness"])
    for (name, sees) in Self.harnesses {
      #expect(GraphTests.graph.modules[name] == nil, "\(name) is no module of the app")
      #expect(Set(sees).isSubset(of: GraphTests.graph.modules.keys), "\(name) sees only modules")
      let files = try Self.files("Harness/\(name)")
      #expect(!files.isEmpty)
      for file in files {
        let known = GraphTests.imports(try String(contentsOf: file, encoding: .utf8)).filter {
          GraphTests.graph.modules[$0] != nil || GraphTests.graph.c[$0] != nil
        }
        #expect(Set(known).isSubset(of: sees), "\(name)/\(file.lastPathComponent) imports \(known)")
      }
    }
  }

  @Test func nothingOfTheAppKnowsAHarnessOrKillsItself() throws {
    var seen = 0
    for folder in ["Sources", "App", "Extensions", "Bench"] {
      for file in try Self.files(folder) where !file.path.contains("/Generated/") {
        seen += 1
        let text = try String(contentsOf: file, encoding: .utf8)
        #expect(text.range(of: Self.killing, options: .regularExpression) == nil, "\(file.lastPathComponent)")
      }
    }
    #expect(seen > 100)
    let project = try String(contentsOf: GraphTests.root.appendingPathComponent("project.yml"), encoding: .utf8)
    for name in Self.harnesses.keys { #expect(!project.contains(name), "project.yml names \(name)") }
    // The package's products are the modules: a harness is built for `swift test` and linked into nothing else.
    let manifest = try String(contentsOf: GraphTests.root.appendingPathComponent("Package.swift"), encoding: .utf8)
    #expect(manifest.contains("products: graph.modules.keys.sorted().map { .library(name: $0, targets: [$0]) }"))
  }

  @Test(arguments: ["kill(getpid(), SIGKILL)", "import BackupKillHarness", "let k = Killer(target: nil)"])
  func theRuleCanFail(_ code: String) { #expect(code.range(of: Self.killing, options: .regularExpression) != nil) }
}
