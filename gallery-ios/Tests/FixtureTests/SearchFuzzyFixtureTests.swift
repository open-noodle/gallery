@testable import CoreModel
import Foundation
import Testing

/// How a typed text finds a name, and the lists' search with its "@" people (gallery-android/fixtures/search_fuzzy).
struct SearchFuzzyFixtureTests {
  static let suite = Fixtures.suite("search_fuzzy")
  static let functions: Set<String> = ["matches", "ranked", "isSame", "words", "kept", "listQuery", "listPeople", "peopleOf", "listSections"]

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) {
    for (at, step) in c.steps.enumerated() {
      #expect(jsonText(Self.run(step.fn, step.input)) == jsonText(step.expected), "step \(at + 1), \(step.fn) \(jsonText(step.input))")
    }
  }

  static func run(_ fn: String, _ input: [String: Any]) -> Any? {
    let name = input["name"] as? String ?? "", typed = input["typed"] as? String ?? ""
    let query = ListQuery(text: input["text"] as? String ?? "", tokens: tokens(input["tokens"]))
    switch fn {
    case "matches": return ["matches": Fuzzy.score(name, typed) != nil]
    case "isSame": return ["same": Fuzzy.isSame(name, typed)]
    case "words": return ["words": Fuzzy.words(query.text)]
    case "ranked":
      let items = (input["items"] as! [[Any]]).map { (name: $0[0] as! String, count: $0[1] as? Int) }
      return ["names": Fuzzy.ranked(items, typed, name: \.name, count: \.count).map(\.name)]
    case "kept":
      let items = (input["items"] as! [[String]]).enumerated().map { (at: $0.offset, names: $0.element) }
      return ["kept": ListMatch.kept(items, typed, names: \.names).map(\.at)]
    case "listQuery":
      guard let ops = input["ops"] as? [[String: Any]] else {
        return ["people": query.people.map { $0 as Any } ?? NSNull(), "words": query.words, "isEmpty": query.isEmpty]
      }
      var query = query
      for op in ops {
        if let added = op["add"] { query.add(person(added)) }
        if let text = op["type"] as? String { query.text = text }
        if let id = op["remove"] as? String { query.remove(id) }
      }
      return ["text": query.text, "tokens": query.tokens.map { [$0.id, $0.name] }, "isEmpty": query.isEmpty]
    case "listPeople": return ["names": ListMatch.people((input["people"] as! [Any]).map(person), query).map(\.name)]
    case "peopleOf":
      let people = ListMatch.people((input["items"] as! [Any]).map(tokens)) { $0 }
      return ["people": people.map { ["id": $0.id, "name": $0.name, "count": $0.count] as [String: Any] }]
    case "listSections":
      let sections = ListMatch.sections((input["people"] as! [Any]).map(person), query, counted: input["counted"] as! String)
      typealias T = SearchTypingFixtureTests
      return ["sections": sections.map { section in
        [
          "id": section.id, "title": T.raw(section.title),
          "rows": section.items.map { ["title": T.title($0.title, .plain), "subtitle": T.raw($0.subtitle), "primary": T.effect($0.primary)] },
        ] as [String: Any]
      }]
    default: preconditionFailure("no function \(fn)")
    }
  }

  private static func tokens(_ list: Any?) -> [ListToken] { (list as? [[String]] ?? []).map { ListToken(id: $0[0], name: $0[1]) } }

  private static func person(_ o: Any) -> ListPerson {
    let o = o as! [String: Any]
    return ListPerson(id: o["id"] as! String, name: o["name"] as! String, count: o["count"] as! Int)
  }
}
