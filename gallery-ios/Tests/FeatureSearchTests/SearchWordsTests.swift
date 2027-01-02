import CoreModel
@testable import FeatureSearch
import GalleryStrings
import Testing

/// What a search says on its page, in English.
struct SearchWordsTests {
  let en = StringCatalog.shared.strings(AppLocale.choose(["en"], from: StringCatalog.shared.locales))
  static let id = RemoteId(high: 1, low: 2), me = RemoteId(high: 7, low: 1)

  /// Each page says where the search looks.
  @Test func thePlaceholderSaysWhereTheSearchLooks() {
    func says(_ scope: SearchScope, _ name: String? = nil) -> String { SearchWords.placeholder(scope, name: name, en) }
    #expect(says(.photos()) == "Search in Library")
    #expect(says(.photos(.personal)) == "Search in Library")
    #expect(says(.album(Self.id)) == "Search here" && says(.space(Self.id)) == "Search here" && says(.spaceAlbum(Self.id)) == "Search here")
    #expect(says(.person(Self.id), "Anna") == "Search Anna's photos")
    #expect(says(.spacePerson(space: Self.id, person: Self.me), "") == "Search this person's photos")
    #expect(says(.person(Self.id)) == "Search this person's photos")
    #expect(says(.place("Lisbon")) == "Search in Lisbon")
    #expect(says(.favorites) == "Search favorites" && says(.videos) == "Search videos")
    #expect(says(.archive(owner: Self.me)) == "Search archive")
    #expect(says(.recentlyAdded(owner: Self.me)) == "Search recently added")
    #expect(says(.recentlyTaken(owner: Self.me)) == "Search recently taken")
  }

  /// Given a search that waits for its answer, the count says so; then it says the total, photos in the Library, matches on a
  /// page with something set, and names Months or Years when the page shows them.
  @Test func theCountSaysTheTotalOrThatItIsSearching() {
    var set = SearchState()
    set.filters.favoritesOnly = true
    func says(busy: Bool = false, _ total: Int?, shown: Int = 0, _ scope: SearchScope = .photos(), _ state: SearchState = SearchState(),
              _ grouping: String? = nil) -> String
    {
      SearchWords.count(busy: busy, total: total, shown: shown, scope: scope, state: state, grouping: grouping, en)
    }
    #expect(says(busy: true, 412) == "Searching…")
    #expect(says(412) == "412 photos")
    #expect(says(1) == "1 photo")
    #expect(says(412, .photos(), set) == "412 photos")
    #expect(says(38, .album(Self.id), set) == "38 matches")
    #expect(says(38, .album(Self.id)) == "38 photos", "nothing set yet: the page's photos")
    #expect(says(412, .photos(), set, "Months") == "412 photos · Months")
    #expect(says(nil, shown: 200, .photos(), set) == "200 photos", "a smart search without a total yet: what it shows")
  }

  /// Given a search whose answer failed before any of it came, then the count says it failed and gives no number: the photos
  /// under it are the page's or the previous answer's, not this one's (it read "0 photos" over a full grid).
  @Test func aFailureBeforeAnyAnswerIsNoCount() {
    let failed = SearchWords.count(busy: false, failed: true, total: nil, shown: 0, scope: .photos(), state: SearchState(), grouping: nil, en)
    #expect(failed == "Failed")
  }

  @Test func nothingMatchesOnlyOnceTheWholeAnswerIsIn() {
    #expect(SearchWords.isNothing(loading: false, total: 0, isComplete: true))
    #expect(!SearchWords.isNothing(loading: true, total: 0, isComplete: true))
    #expect(!SearchWords.isNothing(loading: false, total: 0, isComplete: false))
    #expect(!SearchWords.isNothing(loading: false, total: 3, isComplete: true))
    #expect(!SearchWords.isNothing(loading: false, total: nil, isComplete: true))
  }

  /// The catalogue's names and values in words: every widget's name is a key of en.json found by its name,
  /// and VoiceOver reads a quick filter's values as a list.
  @Test func theCataloguesWordsAndAQuickFiltersValues() {
    for widget in SearchWidget.all {
      #expect(S.named(widget.name) != nil && SearchWords.key(widget.name, en) != widget.name, "\(widget.id)")
    }
    #expect(S.named("people") == S.people && S.named("no such key") == nil)
    #expect(SearchWords.values([.verbatim("Anna"), .verbatim("Ben")], en) == "Anna and Ben")
    let hu = StringCatalog.shared.strings(AppLocale("hu"))
    #expect(SearchWords.text(.country("Germany"), hu) == "Németország")
    #expect(SearchWords.text(.country("The Netherlands"), en) == "The Netherlands", "in English as it is stored")
    #expect(SearchWords.text(.stars(3), en) == "≥ 3 stars" && SearchWords.text(.key("favorites"), en) == "Favorites")
    #expect(SearchWords.date(.month(year: 2024, month: 6), en) == "June 2024" && SearchWords.date(.quick(.thisWeek), en) == "This week")
    #expect(SearchWords.date(.decade(2020), en) == "2020s" && SearchWords.date(.year(2024), en) == "2024")
  }

  /// Given people dropped on a move, then the field says so briefly, naming them and where they aren't;
  /// nothing is said when nobody was dropped, or only a filter the new page fixes and leaves unsent.
  @Test func whoWasDroppedOnAMove() {
    func dropped(_ names: [String], album: SearchAlbumFilter = .any) -> SearchFilters {
      var f = SearchFilters()
      for name in names { f.toggle(SearchPerson(filterId: name, name: name)) }
      f.album = album
      return f
    }
    #expect(SearchWords.dropped(dropped(["Ben"]), into: .space(Self.id), en) == "Ben isn't in this space")
    #expect(SearchWords.dropped(dropped(["Ben", "Anna"]), into: .space(Self.id), en) == "Ben and Anna aren't in this space")
    #expect(SearchWords.dropped(dropped(["Pia"]), into: .album(Self.id), en) == "Pia isn't in this album")
    #expect(SearchWords.dropped(dropped(["Pia"]), into: .spaceAlbum(Self.id), en) == "Pia isn't in this album")
    #expect(SearchWords.dropped(dropped(["Pia"]), into: .photos(), en) == "Pia isn't in your Library")
    #expect(SearchWords.dropped(dropped(["Pia"]), into: .archive(owner: Self.me), en) == "Pia isn't searched here")
    #expect(SearchWords.dropped(dropped([""]), into: .space(Self.id), en) == "Unknown isn't in this space", "a person without a name")
    #expect(SearchWords.dropped(dropped([]), into: .space(Self.id), en) == nil)
    #expect(SearchWords.dropped(dropped([], album: .notInAlbum), into: .album(Self.id), en) == nil)
  }

  /// The scope control and "Back to …" name a page the albums list does not know by what it is.
  @Test func aPageWithoutANameIsCalledByWhatItIs() {
    #expect(SearchWords.typing(.backTo(.verbatim("Family")), en) == "Back to Family")
    #expect(SearchWords.typing(.backTo(.key("favorites")), en) == "Back to Favorites")
    #expect(SearchWords.scopeName(.space(Self.id), name: nil, en) == "Space")
    #expect(SearchWords.scopeName(.spaceAlbum(Self.id), name: nil, en) == "Album")
    #expect(SearchWords.scopeName(.album(Self.id), name: "Summer 2024", en) == "Summer 2024")
  }

  /// The month names are read once per language and follow the app's language when it changes.
  @Test func theMonthNamesAreTheLanguagesOwnAndFollowAChangeOfLanguage() {
    let de = StringCatalog.shared.strings(AppLocale("de")), fr = StringCatalog.shared.strings(AppLocale("fr"))
    #expect(SearchWords.monthName(3, en) == "March" && SearchWords.monthName(3, en, short: true) == "Mar")
    #expect(SearchWords.monthName(3, de) == "März" && SearchWords.monthName(12, de) == "Dezember")
    #expect(SearchWords.monthName(3, de, short: true) == "Mär")
    #expect(SearchWords.monthName(2, fr) == "février" && SearchWords.monthName(3, en) == "March")
    #expect(SearchWords.monthName(1, de) == "Januar" && SearchWords.monthName(13, de) == "13")
  }
}
