import CoreModel
import Foundation
import Testing
@testable import FeatureShell

/// Search started from elsewhere: a photo's Similar photos, a tag chip and a person's menu open
/// search on the Library with what they name. The place left keeps its stack, as for the Library jump.
@MainActor
struct ShellSearchEntryTests {
  static let me = RemoteId(high: 7, low: 1), anna = RemoteId(high: 4, low: 1), family = RemoteId(high: 2, low: 1)
  static let anchor = SearchAnchor(key: RowKey(low: 11), y: 240)

  final class Told {
    var dropped: [(names: [String], into: SearchScope)] = []
  }

  private func model(readOnly: Bool = false, told: Told = Told(), timeline: Set<String> = ["work"]) -> ShellModel {
    let m = ShellModel(ShellBar(registered: Set(ShellPlace.allCases), readOnly: readOnly))
    m.searchable = { _, route in
      switch PageSearch(route, view: .both, user: Self.me) {
      case let .scope(scope): .page(scope, anchor: Self.anchor)
      case .list: .list
      case .none: .none
      }
    }
    m.searchSpaces = { SearchSpaces(timeline: timeline) }
    m.searchMoved = { dropped, into in if !dropped.people.isEmpty { told.dropped.append((dropped.people.map(\.name), into)) } }
    return m
  }

  /// Given the viewer open over an album in the Library tab, when Similar photos is tapped, then search opens on the Library in
  /// the Photos tab, photos like it, photos only, by relevance; the Library tab keeps its album.
  @Test func similarPhotosSearchesTheLibrary() {
    let m = model()
    m.select(.library)
    m.open(.album(RemoteId(high: 1, low: 2)))
    let photo = RemoteId(high: 8, low: 8)
    m.searchLibrary(.similar(to: photo))
    #expect(m.place == .photos && m.search?.scope == .photos() && m.search?.place == "photos" && m.search?.depth == 0)
    #expect(m.search?.state.query == .similar(photo) && m.search?.state.filters.mediaType == .image)
    #expect(m.search?.anchor == Self.anchor, "✕ brings the Library back where it stood")
    #expect(m.paths[.library] == [.album(RemoteId(high: 1, low: 2))], "the tab left keeps its stack")
  }

  /// Given a search already open on an album, when a tag chip is tapped, then the Library is searched with that tag alone,
  /// from the Photos tab's root.
  @Test func aTagReplacesTheOpenSearch() {
    let m = model()
    m.open(.album(RemoteId(high: 1, low: 2)))
    m.select(.search)
    m.changeSearch { $0.state.filters.favoritesOnly = true }
    m.searchLibrary(.tag(PhotoTag(id: RemoteId(high: 3, low: 1), value: "beach")))
    #expect(m.paths[.photos] == nil || m.paths[.photos] == [])
    #expect(m.search?.scope == .photos() && m.search?.state.filters.tags.map(\.value) == ["beach"])
    #expect(m.search?.state.filters.favoritesOnly == false && m.search?.trail.isEmpty == true)
  }

  /// Given a person's menu, then the Library is searched with them as the Library names them; a space's person whose space the
  /// timeline does not show would find nothing, so the search opens without them and says so.
  @Test func aPersonIsTranslatedIntoTheLibrary() {
    let m = model()
    m.searchLibrary(.person(Person(PersonRef(Self.anna), name: "Anna")))
    #expect(m.search?.state.filters.people.map(\.filterId) == ["person:\(Self.anna)"])
    let told = Told()
    let other = model(told: told)
    other.searchLibrary(.person(Person(PersonRef(Self.anna, space: Self.family), name: "Anna")))
    #expect(other.search?.scope == .photos() && other.search?.state.filters.people.isEmpty == true)
    #expect(told.dropped.map(\.names) == [["Anna"]])
  }

  @Test func openingAGroupKeepsEveryFilterEvenBeforeProfilesLoad() {
    let m = model()
    m.select(.library)
    m.open(.people())
    let ids = ["person:\(Self.anna)", "space-person:\(RemoteId(high: 4, low: 2))", "\(RemoteId(high: 4, low: 3))"]
    m.searchLibrary(.collection(PeopleCollection(name: "Family", personIds: ids), people: []))
    #expect(m.place == .photos && m.search?.scope == .photos())
    #expect(m.search?.state.filters.people.map(\.filterId) == ids)
  }

  /// Given read-only mode, then nothing is searched and the refusal is said.
  @Test func readOnlySearchesNothing() {
    var refused = 0
    let m = model(readOnly: true)
    m.onRefused = { refused += 1 }
    m.searchLibrary(.similar(to: RemoteId(high: 8, low: 8)))
    #expect(m.search == nil && refused == 1)
  }
}
