import Foundation
import Testing

/// An edit is the server's, kept beside the original: the editor never reaches the photo library, and moves only by the
/// motion tokens (LintTests holds the springs and durations; this holds what is the editor's own).
struct EditorSourceTests {
  static let folder = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
    .deletingLastPathComponent().appendingPathComponent("Sources/FeatureEditor")

  static func violations(_ source: String) -> [String] {
    let rules: [(String, String)] = [
      (#"import\s+(Photos|PhotosUI)\b"#, "the photo library"),
      (#"PHPhotoLibrary|PHAsset|performChanges"#, "the photo library"),
      (#"withAnimation\((?!policy\.)"#, "an animation outside the motion policy"),
      (#"\.animation\((?!policy\.)"#, "an animation outside the motion policy"),
    ]
    let code = source.split(separator: "\n").filter { !$0.drop { $0 == " " }.hasPrefix("//") }.joined(separator: "\n")
    return rules.filter { code.range(of: $0.0, options: .regularExpression) != nil }.map(\.1)
  }

  @Test func theEditorKeepsToItsRules() throws {
    let files = try FileManager.default.contentsOfDirectory(at: Self.folder, includingPropertiesForKeys: nil).filter { $0.pathExtension == "swift" }
    #expect(files.count >= 8)
    for file in files {
      let found = Self.violations(try String(contentsOf: file, encoding: .utf8))
      #expect(found.isEmpty, "\(file.lastPathComponent): \(found)")
    }
  }

  @Test(arguments: [
    "import Photos", "PHPhotoLibrary.shared()", "x.animation(.default, value: y)", "withAnimation(.bouncy) {}",
  ])
  func eachRuleCanFail(_ code: String) { #expect(!Self.violations(code).isEmpty) }

  @Test func whatIsFineIsFine() {
    #expect(Self.violations("withAnimation(policy.move(Motion.photo)) {}\n.animation(policy.fade(), value: x)").isEmpty)
  }
}
