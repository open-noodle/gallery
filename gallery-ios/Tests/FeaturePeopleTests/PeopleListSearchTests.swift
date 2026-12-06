import CoreAPI
import CoreModel
import Testing
@testable import FeaturePeople

/// The People list's search (search spec 6.9): the shell's field filters the page on top by fuzzy matching, in the page's sort,
/// and ending the search gives the page back as it was.
@MainActor struct PeopleListSearchTests {
  private static func person(_ n: UInt64, _ name: String, _ photos: Int) -> Person {
    Person(PersonRef(RemoteId(high: 4, low: n)), name: name, photos: photos)
  }

  private let people = [person(1, "Zoë", 40), person(2, "", 30), person(3, "Łukasz", 20), person(4, "Anna", 10), person(5, "Annabel", 50)]

  private func page() async -> (PeopleBook, PeopleModel) {
    let server = PeopleModelTests.Server()
    server.state.withLock { $0.everybody = .success(people) }
    let book = PeopleModelTests().book(server)
    let model = PeopleModel(book)
    model.appear()
    await PeopleModelTests().settle { model.list.origin == .server }
    return (book, model)
  }

  /// Given the page by most photos, when a name is typed with its accents left out or with a typo, then the people who match
  /// stay in that order; an unnamed person shows only while nothing is typed.
  @Test func typingFiltersThePageInItsSort() async {
    let (book, model) = await page()
    let before = model.shown
    #expect(before.count == 5 && before.contains { !$0.hasName })
    book.startSearch()
    book.search = "zoe"
    #expect(model.shown.map(\.name) == ["Zoë"])
    book.search = "lukas"
    #expect(model.shown.map(\.name) == ["Łukasz"])
    book.search = "anna"
    #expect(model.shown.map(\.name) == ["Annabel", "Anna"], "the most photos first, as the page sorts: never best match first")
    book.search = "zoee"
    #expect(model.shown.map(\.name) == ["Zoë"], "one typo")
    book.search = "zzz"
    #expect(model.shown.isEmpty)
  }

  /// Given a search, when it ends, then the page is as before it: nothing typed, everybody in the same order.
  @Test func endingGivesThePageBack() async {
    let (book, model) = await page()
    let before = model.shown
    book.startSearch()
    #expect(model.isSearching)
    book.search = "anna"
    book.endSearch()
    #expect(!model.isSearching && book.search.isEmpty && model.shown == before)
  }
}
