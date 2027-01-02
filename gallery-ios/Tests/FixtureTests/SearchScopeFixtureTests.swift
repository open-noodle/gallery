@testable import CoreModel
import Foundation
import Testing

/// Whom each scope takes, and the way of a search through pages and back (gallery-android/fixtures/search_scope).
struct SearchScopeFixtureTests {
  static let suite = Fixtures.suite("search_scope")
  static let functions: Set<String> = ["moved", "filtersMoved", "session"]
  /// The one anchor the cases name, `a`: where the start page's grid stood.
  static let anchor = SearchAnchor(key: RowKey(low: 11), y: 240)

  @Test(arguments: suite.cases) func replay(_ c: Fixtures.Case) throws {
    for (at, step) in c.steps.enumerated() {
      let input = Self.suite.filled(step.input) as! [String: Any]
      #expect(try jsonText(Self.run(step.fn, input)) == jsonText(step.expected), "step \(at + 1), \(step.fn)")
    }
  }

  static func run(_ fn: String, _ input: [String: Any]) throws -> Any? {
    let isQuery = input["isQuery"] as? Bool == true, spaces = Self.spaces(input["spaces"])
    let from = (input["from"] as? String).map { SearchWords.scope($0) }
    switch fn {
    case "moved":
      let moved = person(input["person"]!).moved(from: from, to: SearchWords.scope(input["to"] as! String), isQuery: isQuery, spaces: spaces)
      return ["filterId": moved.map { $0.filterId as Any } ?? NSNull()]
    case "filtersMoved":
      let moved = filters(input["filters"]).moved(from: from, to: SearchWords.scope(input["to"] as! String), isQuery: isQuery, spaces: spaces)
      return ["kept": text(moved.kept), "dropped": text(moved.dropped)]
    case "session": return ["results": try session(input, spaces)]
    default: preconditionFailure("no function \(fn)")
    }
  }

  private static func session(_ input: [String: Any], _ spaces: SearchSpaces) throws -> [Any] {
    let start = input["start"] as! [String: Any]
    var s = SearchSession(
      place: start["place"] as? String ?? "photos", depth: start["depth"] as? Int ?? 0, scope: SearchWords.scope(start["scope"] as! String),
      anchor: anchor(start["anchor"]))
    s.state.filters = filters(start["filters"])
    return try (input["ops"] as! [[String: Any]]).map { op -> Any in
      if let to = op["move"] as? String {
        return ["dropped": text(s.move(to: SearchWords.scope(to), place: op["place"] as? String ?? "photos", depth: op["depth"] as! Int, spaces: spaces))]
      }
      if op["back"] != nil { return ["dropped": text(s.back(spaces: spaces))] }
      if let library = op["library"] as? String {
        return ["dropped": text(s.library(SearchWords.scope(library), place: "photos", anchor: anchor(op["anchor"]), spaces: spaces))]
      }
      if let edits = op["set"] as? [String: Any] {
        edit(&s.state.filters, edits)
        return NSNull()
      }
      if op["check"] != nil {
        return [
          "place": s.place, "depth": s.depth, "scope": SearchWords.scope(s.scope), "anchor": name(s.anchor),
          "backStop": s.backStop.map { SearchWords.scope($0.scope) as Any } ?? NSNull(), "trail": s.trail.map { SearchWords.scope($0.scope) },
          "filters": text(s.state.filters),
        ] as [String: Any]
      }
      if op["stop"] != nil {
        let stop = s.trail.last!
        return [
          "place": stop.place, "depth": stop.depth, "scope": SearchWords.scope(stop.scope), "anchor": name(stop.anchor), "dropped": text(stop.dropped),
        ] as [String: Any]
      }
      precondition(op["roundTrip"] != nil, "no op \(op)")
      return ["same": try JSONDecoder().decode(SearchSession.self, from: JSONEncoder().encode(s)) == s, "trail": s.trail.count] as [String: Any]
    }
  }

  // MARK: What the fixture says

  /// `[filterId, name, profile id, person or spacePerson, space]`, the last three only when known.
  private static func person(_ value: Any) -> SearchPerson {
    let p = value as! [Any]
    func part(_ at: Int) -> String? { at < p.count ? p[at] as? String : nil }
    let profile = part(2).map {
      PersonProfile(id: $0, kind: part(3) == "spacePerson" ? .spacePerson : .person, space: part(4).map { "\(SearchWords.id($0))" })
    }
    return SearchPerson(filterId: part(0)!, name: part(1)!, profile: profile)
  }

  private static func spaces(_ value: Any?) -> SearchSpaces {
    guard let shown = (value as? [String: Any])?["timeline"] as? [String] else { return SearchSpaces() }
    return SearchSpaces(timeline: Set(shown.map { "\(SearchWords.id($0))" }))
  }

  private static func anchor(_ value: Any?) -> SearchAnchor? { value as? String == "a" ? anchor : nil }
  private static func name(_ anchor: SearchAnchor?) -> Any { anchor.map { $0 == Self.anchor ? "a" : "?" } ?? NSNull() }

  private static let favorites: [String: SearchFavorites] = ["all": .all, "mine": .mine, "shared": .shared]

  private static func filters(_ value: Any?) -> SearchFilters {
    let o = value as? [String: Any] ?? [:]
    var f = SearchFilters()
    for p in o["people"] as? [Any] ?? [] { f.toggle(person(p)) }
    if let place = o["place"] as? [String] { f.place = SearchPlace(country: place[0], city: place.count > 1 ? place[1] : nil) }
    if let album = o["album"] as? String { f.album = album == "inAlbum" ? .inAlbum : .notInAlbum }
    edit(&f, o)
    return f
  }

  private static func edit(_ f: inout SearchFilters, _ o: [String: Any]) {
    if let added = o["addPerson"] { f.toggle(person(added)) }
    if o.keys.contains("minRating") { f.minRating = o["minRating"] as? Int }
    if let name = o["favorites"] as? String { f.favorites = favorites[name]! }
    if let only = o["archivedOnly"] as? Bool { f.archivedOnly = only }
    if let date = o["date"] as? String {
      precondition(date.hasPrefix("year "))
      f.date = .year(Int(date.dropFirst("year ".count))!)
    }
  }

  // MARK: What the app says

  /// Without what is as it is by default.
  private static func text(_ f: SearchFilters) -> [String: Any] {
    var out: [String: Any] = [:]
    if !f.people.isEmpty { out["people"] = f.people.map(\.filterId) }
    if let place = f.place { out["place"] = [place.country, place.city].compactMap { $0 } }
    if f.album != .any { out["album"] = f.album == .inAlbum ? "inAlbum" : "notInAlbum" }
    if let rating = f.minRating { out["minRating"] = rating }
    if let date = f.date { out["date"] = SearchWords.date(date) }
    if f.favorites != .all { out["favorites"] = favorites.first { $0.value == f.favorites }!.key }
    if f.archivedOnly { out["archivedOnly"] = true }
    if f.mediaType != .all { out["media"] = "\(f.mediaType)" }
    return out
  }
}
