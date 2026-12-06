import CoreModel
import GalleryStrings
import Testing
@testable import FeatureSearch

/// The field of a list's search (search spec 6.9): it follows the shell's list search, drives the list's own query through
/// the port App gives, offers "@" people as typing's rows, and ✕ asks the shell to end it.
@MainActor struct ListSearchModelTests {
  final class List {
    var query = ListQuery()
    var started = 0, ended = 0
    var people: [ListPerson] = []
  }

  private func model(_ list: List, people: Bool = true) -> ListSearchModel {
    let m = ListSearchModel()
    m.port = { route in
      guard route == .albums else { return nil }
      return ListSearchPort(
        query: { list.query }, set: { list.query = $0 }, people: people ? { list.people } : nil, counted: "albums_count",
        placeholder: S.search_albums, start: { list.started += 1 }, end: { list.ended += 1 })
    }
    return m
  }

  /// Given the shell opens a list's search, then the list's search starts and the keyboard opens at once; an item opened over
  /// the list hides the field and the keyboard, and back brings the field without the keyboard; when it ends, the list's
  /// search ends.
  @Test func itFollowsTheShell() {
    let list = List(), m = model(list)
    m.change(to: .albums, shown: true)
    #expect(m.route == .albums && m.isShown && m.isTyping && list.started == 1 && m.placeholder == S.search_albums)
    m.change(to: .albums, shown: false)
    #expect(!m.isShown && !m.isTyping && list.started == 1 && list.ended == 0)
    m.change(to: .albums, shown: true)
    #expect(m.isShown && !m.isTyping && list.started == 1)
    m.change(to: nil, shown: false)
    #expect(m.route == nil && list.ended == 1)
  }

  /// Given a list without a port of its own, then nothing is searched.
  @Test func aListWithoutAPortIsNotSearched() {
    let list = List(), m = model(list)
    m.change(to: .places, shown: true)
    #expect(m.placeholder == nil && list.started == 0)
  }

  /// Given text typed, then it goes to the list; "@" lists the people as typing's rows; tapping one adds their token and the
  /// "@…" goes; a token taken out of the field leaves the list's query.
  @Test func typingAndTokens() {
    let list = List(), m = model(list)
    list.people = [ListPerson(id: "1", name: "Anna", count: 2), ListPerson(id: "2", name: "Ben", count: 1)]
    m.change(to: .albums, shown: true)
    m.text = "lisbn"
    #expect(list.query.text == "lisbn" && m.sections.isEmpty)
    m.text = "@an"
    #expect(m.sections.first?.items.map(\.id) == ["list-person-1"])
    m.perform(.addFilter(.people, WidgetOption(id: "1", label: .verbatim("Anna"), count: 2)))
    #expect(list.query == ListQuery(tokens: [ListToken(id: "1", name: "Anna")]) && m.text.isEmpty)
    m.remove("1")
    #expect(list.query.tokens.isEmpty)
  }

  /// Given a list with no "@" (People, Places), then "@" offers nobody.
  @Test func aListWithoutPeopleOffersNone() {
    let list = List(), m = model(list, people: false)
    list.people = [ListPerson(id: "1", name: "Anna", count: 2)]
    m.change(to: .albums, shown: true)
    m.text = "@"
    #expect(m.sections.isEmpty)
  }

  /// Given Return, then "@" with one person left picks them and the keyboard stays; otherwise the keyboard goes and the
  /// list shows.
  @Test func returnPicksTheOnePersonOrHidesTheKeyboard() {
    let list = List(), m = model(list)
    list.people = [ListPerson(id: "1", name: "Anna", count: 2), ListPerson(id: "2", name: "Ben", count: 1)]
    m.change(to: .albums, shown: true)
    m.text = "@ben"
    #expect(!m.submit() && list.query.tokens.map(\.name) == ["Ben"])
    m.text = "summer"
    #expect(m.submit())
  }

  /// Given ✕, then the shell is asked to end it.
  @Test func closeAsksTheShell() {
    let list = List(), m = model(list)
    var closed = 0
    m.close = { closed += 1 }
    m.change(to: .albums, shown: true)
    m.closeSearch()
    #expect(closed == 1)
  }
}
