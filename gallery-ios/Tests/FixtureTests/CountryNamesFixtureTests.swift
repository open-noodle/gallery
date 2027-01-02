import CoreModel
import Foundation
import Testing

/// A photo's country in the reader's language, as on Android.
struct CountryNamesFixtureTests {
  static let suite = Fixtures.suite("country_names")

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for s in c.steps {
      func text(_ name: String) throws -> String { try #require(s.input[name] as? String, "\(name)") }
      func locale() throws -> Locale { Locale(identifier: try text("locale")) }
      switch s.fn {
      case "codes": #expect(CountryNames.codes == s.expected as? [String: String])
      case "untranslated":
        let names = CountryNames.names(in: try locale())
        #expect(CountryNames.codes.keys.filter { names[$0] == nil }.sorted() == s.expected as? [String], "\(s.input)")
      case "shown": #expect(CountryNames.shown(try text("name"), in: try locale()) == s.expected as? String, "\(s.input)")
      case "placeLabel": #expect(CountryNames.placeLabel(try text("label"), in: try locale()) == s.expected as? String, "\(s.input)")
      default: Issue.record("no runner for \(s.fn)")
      }
    }
  }
}
