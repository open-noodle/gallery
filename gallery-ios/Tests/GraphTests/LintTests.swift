import Foundation
import Testing

/// Rules about sources that a compiler does not hold (spec 2.5, 4.6).
struct LintTests {
  struct Rule {
    let pattern: String
    let why: String
    /// Modules that may.
    let except: Set<String>
  }

  static let rules = [
    Rule(pattern: #"\.(spring|bouncy|snappy|smooth|interpolatingSpring|interactiveSpring)\("#, why: "a spring outside UIMotion", except: ["UIMotion"]),
    Rule(pattern: #"\.(easeInOut|easeIn|easeOut|linear|timingCurve)(\(duration|\b(?=\s*[,)]))"#, why: "a duration outside UIMotion", except: ["UIMotion"]),
    Rule(pattern: #"UI(Impact|Selection|Notification)FeedbackGenerator|\.sensoryFeedback\(|CHHaptic"#, why: "a haptic outside UIMotion", except: ["UIMotion"]),
    Rule(pattern: #"URLSession\b|URLSessionConfiguration"#, why: "a URLSession outside CoreHTTP and CoreBackup", except: ["CoreHTTP", "CoreBackup"]),
    Rule(pattern: #"JSONSerialization\.jsonObject"#, why: "JSON whose depth nobody checked (parsedJSON)", except: []),
    Rule(pattern: #"HTTPCookieStorage"#, why: "a cookie store", except: []),
    Rule(pattern: #"\bprint\(|\bNSLog\("#, why: "a log that is not redacted", except: []),
    // Nothing writes to the photo library before 16 and 31 say what may, and nothing deletes from it before 11.
    Rule(
      pattern: #"performChanges|PHAsset(Collection|Creation)?(Change|Creation)Request|PHContentEditingOutput"#,
      why: "a change to the photo library", except: []
    ),
    Rule(pattern: #"try!|as!|fatalError\("#, why: "a crash", except: []),
  ]

  static func violations(module: String, source: String) -> [String] {
    let code = source.split(separator: "\n", omittingEmptySubsequences: false).filter { !$0.drop { $0 == " " }.hasPrefix("//") }.joined(separator: "\n")
    return rules.filter { rule in
      !rule.except.contains(module) && code.range(of: rule.pattern, options: .regularExpression) != nil
    }.map(\.why)
  }

  @Test func sourcesFollowTheRules() throws {
    let sources = GraphTests.root.appendingPathComponent("Sources")
    var files = 0
    for module in GraphTests.graph.modules.keys {
      let walk = FileManager.default.enumerator(at: sources.appendingPathComponent(module), includingPropertiesForKeys: nil)
      for case let file as URL in try #require(walk) where file.pathExtension == "swift" && !file.path.contains("/Generated/") && file.lastPathComponent != "SafeJSON.swift" {
        files += 1
        let found = Self.violations(module: module, source: try String(contentsOf: file, encoding: .utf8))
        #expect(found.isEmpty, "\(module)/\(file.lastPathComponent): \(found)")
      }
    }
    #expect(files > 10)
  }

  @Test(arguments: [
    "withAnimation(.spring(duration: 1)) {}", "x.animation(.snappy(extraBounce: 1), value: y)", ".easeInOut(duration: 0.2)",
    "UIImpactFeedbackGenerator()", ".sensoryFeedback(.success, trigger: x)", "URLSession.shared", "HTTPCookieStorage.shared",
    "JSONSerialization.jsonObject(with: x)", "print(token)", "PHPhotoLibrary.shared().performChanges {}",
    "PHAssetChangeRequest.deleteAssets(x)", "PHAssetCollectionChangeRequest(for: x)", "PHAssetCreationRequest.forAsset()",
    "PHContentEditingOutput(contentEditingInput: x)", "try! x()", "y as! Z", "fatalError()",
  ])
  func eachRuleCanFail(_ code: String) { #expect(!Self.violations(module: "FeatureConnect", source: code).isEmpty) }

  @Test(arguments: ["// print(x)", "let spring = Motion.photo", "policy.move(Motion.flight)", "Motion.snappy", "LinearGradient(colors: x)", "try? y as? Z"])
  func whatIsFineIsFine(_ code: String) { #expect(Self.violations(module: "FeatureConnect", source: code).isEmpty) }
}
