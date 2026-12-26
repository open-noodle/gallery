import CoreModel
import Foundation
import Testing

/// What is one emoji, and its skin tone, against what the web says.
struct StickersFixtureTests {
  static let suite = Fixtures.suite("stickers")

  @Test func theSuiteIsTheOneThisRunnerKnows() {
    #expect(Self.suite.format == 1)
    #expect(Self.suite.cases.count == 4)
    #expect(Self.suite.cases.allSatisfy { $0.tags == ["fork"] && !$0.steps.isEmpty })
  }

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      switch s.fn {
      case "isSticker": #expect(Emoji.isOne(try #require(s.input["text"] as? String)) == s.expected as? Bool, "\(s.input)")
      case "withTone":
        let emoji = Emoji(try #require(s.input["emoji"] as? String), hasTone: try #require(s.input["hasTone"] as? Bool))
        let shown = emoji.with(tone: try #require(s.input["tone"] as? Int))
        // Strings are equal when they look the same: the scalars have to be.
        #expect(Array(shown.unicodeScalars) == Array(try #require(s.expected as? String).unicodeScalars), "\(s.input) \(shown)")
      default: Issue.record("unknown \(s.fn)")
      }
    }
  }
}
