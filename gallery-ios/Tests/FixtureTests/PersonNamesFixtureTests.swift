import CoreModel
import Foundation
import Testing

/// When a typed name is one somebody has already, as on Android and on the web.
struct PersonNamesFixtureTests {
  static let suite = Fixtures.suite("person_names")

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      let e = try #require(s.expected as? [String: Any])
      let a = try #require(s.input["a"] as? String), b = try #require(s.input["b"] as? String)
      switch s.fn {
      case "isSameName": #expect(isSameName(a, b) == (e["same"] as? Bool), "\(a) and \(b)")
      default: Issue.record("no runner for \(s.fn)")
      }
    }
  }
}
