import CoreAPI
import CoreModel
import Testing
@testable import FeatureAlbums

/// The Albums list's search (search spec 6.9): the field filters the list by fuzzy matching in its sort, "@" narrows it to owners,
/// and ending the search gives the list back as it was.
@MainActor
struct AlbumsListSearchTests {
  private static let anna = AlbumUser(id: id(91), name: "Anna"), me = AlbumUser(id: id(90), name: "Maria")

  private func album(_ n: UInt64, _ name: String, last: Int64, owner: AlbumUser = me) -> Album {
    var album = makeAlbum(n, name, role: owner == Self.me ? .owner : .editor, last: last)
    album.owner = owner
    return album
  }

  private func list(_ desk: Desk, _ body: @MainActor (AlbumsModel) async throws -> Void) async throws {
    let model = AlbumsModel(desk.ports)
    try await running { await model.run() } _: { try await body(model) }
  }

  private var albums: [Album] {
    [album(1, "Summer 2024", last: 30), album(2, "Lisbon", last: 20, owner: Self.anna), album(3, "Summer in Portugal", last: 10)]
  }

  /// Given the list sorted by newest photo, when "sumer" is typed, then the summers stay in that order; when the sort changes
  /// while filtering, the filtered list follows the new sort.
  @Test func typingFiltersInTheListsSort() async throws {
    let desk = Desk()
    desk.list.set(.ready(albums))
    try await list(desk) { model in
      try await eventually { model.content == .albums }
      model.startSearch()
      model.listQuery = ListQuery(text: "sumer")
      #expect(model.shown.map(\.name) == ["Summer 2024", "Summer in Portugal"])
      model.choose(.title)
      #expect(model.shown.map(\.name) == ["Summer 2024", "Summer in Portugal"])
      model.choose(.title)
      #expect(model.shown.map(\.name) == ["Summer in Portugal", "Summer 2024"], "the sort kept while filtering")
    }
  }

  /// Given "@", then the owners are offered; picking Anna keeps her albums, and the "@…" text goes.
  @Test func anOwnerTokenKeepsTheirAlbums() async throws {
    let desk = Desk()
    desk.list.set(.ready(albums))
    try await list(desk) { model in
      try await eventually { model.content == .albums }
      model.startSearch()
      model.listQuery = ListQuery(text: "@an")
      #expect(model.people.map(\.name) == ["Anna", "Maria"])
      #expect(model.shown.count == 3, "what follows @ is not an album's name")
      var q = model.listQuery
      q.add(model.people[0])
      model.listQuery = q
      #expect(model.shown.map(\.name) == ["Lisbon"] && model.listQuery.text.isEmpty)
    }
  }

  /// Given a search, when it ends, then the list is the one before it: same albums in the same order, nothing typed, no token.
  @Test func endingGivesTheListBack() async throws {
    let desk = Desk()
    desk.list.set(.ready(albums))
    try await list(desk) { model in
      try await eventually { model.content == .albums }
      let before = model.shown
      model.startSearch()
      #expect(model.isSearching)
      model.listQuery = ListQuery(text: "lisbn", tokens: [ListToken(id: "\(Self.anna.id)", name: "Anna")])
      #expect(model.shown.map(\.name) == ["Lisbon"])
      model.endSearch()
      #expect(!model.isSearching && model.listQuery == ListQuery() && model.shown == before)
    }
  }

  /// Given nothing matches, then the list says so (its own empty state), and clearing keeps the search open with nothing in it.
  @Test func nothingMatchesThenClear() async throws {
    let desk = Desk()
    desk.list.set(.ready(albums))
    try await list(desk) { model in
      try await eventually { model.content == .albums }
      model.startSearch()
      model.listQuery = ListQuery(text: "zzzz", tokens: [ListToken(id: "\(Self.anna.id)", name: "Anna")])
      #expect(model.content == .empty(.noMatch))
      model.clearSearch()
      #expect(model.content == .albums && model.shown.count == 3 && model.isSearching && model.listQuery == ListQuery())
    }
  }

  /// Given a list still loading, then a search waits for it and filters it when it comes; given an empty list, it is the
  /// list's "no albums yet", not "nothing matches".
  @Test func aListStillLoadingOrEmpty() async throws {
    let desk = Desk()
    try await list(desk) { model in
      model.startSearch()
      model.listQuery = ListQuery(text: "lisbon")
      #expect(model.content == .loading)
      desk.list.set(.ready(albums))
      try await eventually { model.content == .albums }
      #expect(model.shown.map(\.name) == ["Lisbon"])
      desk.list.set(.ready([]))
      try await eventually { model.content != .albums }
      #expect(model.content == .empty(.none))
    }
  }
}
