import Testing
@testable import CoreModel

/// What of the typing panel is this app's own. Its rules, shared with Android, are the cases of
/// `gallery-android/fixtures/search_typing` (`SearchTypingFixtureTests`).
struct TypingTests {
  static let summer = RemoteId(high: 1, low: 3), family = RemoteId(high: 2, low: 1)

  static func context(_ change: (inout TypingContext) -> Void = { _ in }) -> TypingContext {
    var c = TypingContext(scope: .photos(), words: .plain)
    c.server = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, features: ["smartSearch"])
    c.scopes = [
      SearchScopeEntry(.album(summer), name: "Summer 2024", count: 388),
      SearchScopeEntry(.album(RemoteId(high: 1, low: 5)), name: "Summer in Lisbon", count: 98),
      SearchScopeEntry(.space(family), name: "Family", count: 2642),
    ]
    c.actions = [
      TypingAction("selectAll", title: { _ in .plain(.verbatim("Select all")) }, icon: "checkmark.circle", target: .results),
      TypingAction("share", title: { _ in .plain(.verbatim("Share")) }, icon: "square.and.arrow.up", target: .results, needsServer: false),
    ]
    c.runnable = Set(c.actions.map(\.id) + ["moveScope", "back", "open"])
    change(&c)
    return c
  }

  /// Given a source registered with order 25, then its section stands between Albums & spaces and Actions, and the builder
  /// was not touched.
  @Test func aNewSourceFindsItsPlace() {
    var registry = TypingRegistry.standard
    registry.sources.append(TypingSource("memories", order: 25, title: { _ in .plain(.key("memories")) }, shows: [.typed]) { query, _ in
      [TypingItem(id: "m1", title: .plain(.verbatim("Memory of \(query.text)")), icon: .symbol("photo"), primary: .action("m1"))]
    })
    #expect(registry.sections("se", Self.context()).map(\.id) == ["memories", "actions", "smart"])
    #expect(registry.sections("summer", Self.context()).map(\.id) == ["topHit", "scopes", "memories", "smart"])
  }

  @Test func aSpacesWayBackShowsTheSpaceSymbol() {
    let list = TypingRegistry.standard.sections("/", Self.context { $0.scope = .album(Self.summer); $0.back = .space(Self.family) })
    if case .symbol("person.2") = list[0].items[1].icon {} else { Issue.record("\(list[0].items[1].icon)") }
  }

  /// Greyed for want of the server, a row says so on a line of its own.
  @Test func offlineARowSaysWhyItIsGreyed() {
    let rows = TypingRegistry.standard.sections(">", Self.context { $0.isOffline = true })[0].items
    #expect(rows.map(\.isGreyed) == [true, false])
    #expect(rows.map(\.subtitle) == [.plain(.key("search_action_offline")), nil])
  }
}
