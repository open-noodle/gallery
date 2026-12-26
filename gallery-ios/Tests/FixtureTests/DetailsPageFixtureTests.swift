import CoreModel
import Foundation
import Testing

/// Where the viewer's page of a picture and its details stops, as on Android.
struct DetailsPageFixtureTests {
  static let suite = Fixtures.suite("details_page")

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      let e = try #require(s.expected as? [String: Any])
      func number(_ from: [String: Any], _ name: String) throws -> Double { try #require((from[name] as? NSNumber)?.doubleValue, "\(name)") }
      let page = DetailsPage(window: try number(s.input, "window"), picture: try number(s.input, "picture"))
      switch s.fn {
      case "page":
        #expect(abs(page.begin - (try number(e, "begin"))) < 0.01)
        #expect(abs(page.stop - (try number(e, "stop"))) < 0.01)
        #expect(abs(page.least - (try number(e, "least"))) < 0.01)
      case "rest":
        let rest = page.rest(at: try number(s.input, "at"), speed: try number(s.input, "speed"), end: try number(s.input, "end"))
        #expect(rest == (e["rest"] is NSNull ? nil : try number(e, "rest")), "\(s.input)")
      case "rise":
        let at = try number(s.input, "at")
        #expect(abs(page.lag(at: at) - (try number(e, "lag"))) < 0.01, "\(s.input)")
        #expect(abs(page.shown(at: at) * 100 - (try number(e, "shown"))) < 0.01, "\(s.input)")
      default: Issue.record("no runner for \(s.fn)")
      }
    }
  }
}
