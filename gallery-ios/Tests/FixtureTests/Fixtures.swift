import Foundation
import Testing

/// The language-neutral fixtures Dart exports and checks, shared with the Android app. They are only read here: a new tag
/// or suite in them fails Android's coverage test. iOS-only ones live in gallery-ios/fixtures.
enum Fixtures {
  static let repo = URL(fileURLWithPath: #filePath)
    .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
  static let root = repo.appendingPathComponent("gallery-android/fixtures")
  static let iosRoot = repo.appendingPathComponent("gallery-ios/fixtures")

  static func suite(_ name: String) -> Suite { Suite(json: json("\(name)/\(name).json")) }

  static func json(_ path: String, in root: URL = root) -> [String: Any] {
    let data = try! Data(contentsOf: root.appendingPathComponent(path))
    return try! JSONSerialization.jsonObject(with: data) as! [String: Any]
  }

  /// Every file below `root`, relative to it.
  static func files(in root: URL = root) -> [String] {
    let walk = FileManager.default.enumerator(at: root, includingPropertiesForKeys: [.isRegularFileKey])!
    return walk.compactMap { $0 as? URL }.filter { (try? $0.resourceValues(forKeys: [.isRegularFileKey]).isRegularFile) == true }
      .map { String($0.path.dropFirst(root.path.count + 1)) }.filter { !$0.hasSuffix(".DS_Store") }.sorted()
  }

  // Parsed JSON is never changed after loading.
  struct Suite: @unchecked Sendable {
    let format: Int
    let datasets: [String: Any]
    let cases: [Case]

    init(json: [String: Any]) {
      format = json["format"] as! Int
      datasets = json["datasets"] as? [String: Any] ?? [:]
      cases = (json["cases"] as! [[String: Any]]).map { c in
        Case(id: c["id"] as! String, tags: c["tags"] as? [String] ?? [], steps: (c["steps"] as! [[String: Any]]).map {
          Step(fn: $0["fn"] as! String, input: $0["input"] as! [String: Any], expected: $0["expected"])
        })
      }
    }

    /// `{"dataset": "name"}` stands for that dataset.
    func resolve(_ value: Any?) -> Any? {
      guard let name = (value as? [String: Any])?["dataset"] as? String else { return value }
      return datasets[name]
    }
  }

  struct Case: @unchecked Sendable, CustomTestStringConvertible {
    let id: String
    let tags: [String]
    let steps: [Step]
    var testDescription: String { id }
  }

  struct Step {
    let fn: String
    let input: [String: Any]
    let expected: Any?
  }
}

/// JSON equality, where a missing value and null are the same.
func same(_ a: Any?, _ b: Any?) -> Bool {
  let x = a is NSNull ? nil : a, y = b is NSNull ? nil : b
  switch (x, y) {
  case (nil, nil): return true
  case let (x?, y?): return (x as! NSObject).isEqual(y)
  default: return false
  }
}
