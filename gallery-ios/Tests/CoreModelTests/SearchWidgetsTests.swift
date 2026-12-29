import Foundation
import Testing
@testable import CoreModel

/// The widget catalogue: every filter is one descriptor, and the catalogue can't ship a widget that
/// breaks the rules everything else relies on.
struct SearchWidgetsTests {
  static let server = SearchStateTests.newest

  /// Every stored property set in one of them: tags and untagged exclude each other.
  static let samples: [SearchFilters] = {
    var full = SearchFilters()
    full.toggle(SearchPerson(filterId: "person:a", name: "Anna", profile: PersonProfile(id: "a", kind: .person)))
    full.toggle(SearchPerson(filterId: "person:b", name: "Ben"))
    full.toggle(SearchTag(id: "t1", value: "beach"))
    full.toggle(SearchTag(id: "t2", value: "food"))
    full.place = SearchPlace(country: "Japan", city: "Kyoto")
    full.camera = SearchCamera(make: "Sony", model: "A7")
    full.minRating = 3
    full.mediaType = .video
    full.favoritesOnly = true
    full.album = .notInAlbum
    full.archivedOnly = true
    full.unidentifiedPeople = true
    full.text = SearchText(ocr: "menu", fileName: "IMG", description: "dinner")
    full.date = .year(2024)
    var untagged = SearchFilters()
    untagged.setUntagged(true)
    untagged.mediaType = .image
    untagged.album = .inAlbum
    untagged.date = .custom(from: SearchStateTests.today, to: nil)
    untagged.favorites = .shared
    return [full, untagged]
  }()

  /// Every list loaded, with counts.
  static let loaded = SearchListsTests.options {
    $0.availability = SearchListsTests.everything
    $0.total = 9
    $0.months = [SearchMonth(year: 2024, month: 6, count: 4), SearchMonth(year: 2023, month: 1, count: 5)]
    $0.people = [
      SearchListsTests.person("Anna", 4, token: "person:a", profile: "a"),
      SearchListsTests.person("Rex", 2, token: "person:r", pet: true),
    ]
    $0.tags = [SearchTagOption(SearchTag(id: "t1", value: "beach"), count: 3)]
    $0.countries = [SearchCountry("Japan", count: 5, cities: [SearchNamedCount("Kyoto", count: 3)])]
    $0.cameras = [SearchCameraMake("Sony", count: 2, models: [SearchNamedCount("A7", count: 2)])]
    $0.ratings = [SearchRating(5, count: 1), SearchRating(3, count: 2)]
    $0.mediaTypes = [SearchNamedCount("IMAGE", count: 6), SearchNamedCount("VIDEO", count: 3)]
  }

  /// Search's symbols.
  static let symbols: Set<String> = [
    "person.crop.circle", "pawprint", "calendar", "mappin.and.ellipse", "tag", "tag.slash", "camera", "star", "star.fill", "heart",
    "heart.fill", "archivebox", "photo", "video", "rectangle.stack", "person.2", "text.viewfinder",
    "person.crop.circle.badge.questionmark",
  ]

  static func children(_ filters: SearchFilters) -> [String: String] {
    Dictionary(uniqueKeysWithValues: Mirror(reflecting: filters).children.map { ($0.label ?? "?", "\($0.value)") })
  }

  // MARK: The catalogue test

  @Test func idsAreUniqueAndStable() {
    // What `searchLayout` stores: renaming one loses its place in every saved layout.
    let stored = [
      "people", "when", "places", "favorites", "mediaType", "archived", "rating", "tags", "camera", "text", "albums", "untagged", "unidentifiedPeople",
    ]
    #expect(SearchWidgetID.allCases.map(\.rawValue) == stored)
    #expect(Set(stored).count == stored.count)
    for id in SearchWidgetID.allCases { #expect(id.descriptor.id == id, "\(id)") }
  }

  @Test func sizesAreOfferedByAreaAndHoldTheDefault() {
    for widget in SearchWidget.all {
      #expect(widget.sizes.contains(widget.defaultSize), "\(widget.id)")
      #expect(Set(widget.sizes).count == widget.sizes.count, "\(widget.id)")
      #expect(zip(widget.sizes, widget.sizes.dropFirst()).allSatisfy { $0.area <= $1.area }, "\(widget.id)")
      if case let .custom(sizes) = widget.content { #expect(sizes.isSubset(of: widget.sizes), "\(widget.id)") }
    }
    #expect(WidgetSize.allCases.map { "\($0.columns)x\($0.rows)" } == ["1x1", "2x1", "2x2", "4x1", "4x2", "4x4"])
  }

  @Test func everyStringKeyIsInEnglish() throws {
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
      .deletingLastPathComponent()
    var english: Set<String> = []
    for file in ["i18n/en.json", "i18n/gallery/en.json"] {
      english.formUnion(
        (try JSONSerialization.jsonObject(with: Data(contentsOf: repo.appendingPathComponent(file))) as! [String: Any]).keys)
    }
    for widget in SearchWidget.all {
      var keys = [widget.name, widget.shortName]
      let texts = Self.samples.flatMap(widget.tokens).map(\.text) + (widget.options(Self.loaded) ?? []).map(\.label)
      for case let .key(key) in texts { keys.append(key) }
      for key in keys { #expect(english.contains(key), "\(widget.id): \(key)") }
    }
  }

  @Test func everySymbolIsFromTheList() {
    for widget in SearchWidget.all {
      let shown = [widget.icon] + ([SearchFilters()] + Self.samples).map(widget.symbol)
        + (widget.options(Self.loaded) ?? []).compactMap(\.symbol)
      for symbol in shown { #expect(Self.symbols.contains(symbol), "\(widget.id): \(symbol)") }
    }
  }

  @Test func clearMakesItInactive() {
    for widget in SearchWidget.all {
      // Not vacuous: each widget is on in some sample.
      #expect(Self.samples.contains(where: widget.isActive), "\(widget.id)")
      #expect(!widget.isActive(SearchFilters()), "\(widget.id)")
      for var filters in Self.samples where widget.isActive(filters) {
        widget.clear(&filters)
        #expect(!widget.isActive(filters), "\(widget.id)")
      }
    }
  }

  @Test func listsThatGrowWithTheLibraryAreSearchable() {
    for widget in SearchWidget.all {
      switch (widget.kind, widget.optionsFrom) {
      case (.multi, _), (.single, .server): #expect(widget.searchable, "\(widget.id)")
      case (.toggle, _), (_, .fixed): #expect(!widget.searchable, "\(widget.id)")
      default: break
      }
    }
  }

  /// A filter no widget binds could never be shown, cleared or counted.
  @Test func everyFilterIsSomeWidgets() {
    let empty = Self.children(SearchFilters()), labels = Set(empty.keys)
    // The samples set every stored property, so a new one fails here until it is added to them.
    for label in labels {
      #expect(Self.samples.contains { Self.children($0)[label] != empty[label] }, "no sample sets \(label)")
    }
    let bound = SearchWidget.all.reduce(into: Set<String>()) { $0.formUnion($1.binds) }
    #expect(labels.subtracting(bound) == [], "bound by no widget")
    #expect(bound.subtracting(labels) == [], "not a filter")
    // What a widget says it binds is what clearing it changes.
    for widget in SearchWidget.all {
      var changed: Set<String> = []
      for sample in Self.samples {
        var cleared = sample
        widget.clear(&cleared)
        let before = Self.children(sample), after = Self.children(cleared)
        changed.formUnion(labels.filter { before[$0] != after[$0] })
      }
      #expect(changed == widget.binds, "\(widget.id)")
    }
  }

  // MARK: Defaults

  @Test func theFirstRunIsTheCatalogueAtItsDefaults() {
    #expect(SearchWidget.defaultLayout.map(\.id) == SearchWidgetID.allCases)
    #expect(
      SearchWidget.defaultLayout.map(\.size) == [
        .small, .small, .medium, .tile, .strip, .tile, .row, .strip, .strip, .row, .tile, .tile, .row,
      ])
    #expect(SearchWidget.defaultQuick == [.people, .when, .places])
    #expect(SearchWidget.all.allSatisfy { $0.introduced == .shown })
  }

  // MARK: Binding

  @Test func choosingAnOptionAndChoosingItAgain() {
    for widget in SearchWidget.all {
      for option in widget.options(Self.loaded) ?? [] {
        var filters = SearchFilters()
        widget.select(option, in: &filters)
        #expect(widget.selected(filters) == [option.id] && widget.isActive(filters), "\(widget.id) \(option.id)")
        widget.select(option, in: &filters)
        #expect(widget.selected(filters).isEmpty && !widget.isActive(filters), "\(widget.id) \(option.id)")
      }
    }
    // A multi keeps the others; a single replaces its value.
    var filters = SearchFilters()
    let people = SearchWidgetID.people.descriptor, places = SearchWidgetID.places.descriptor
    for option in people.options(Self.loaded) ?? [] { people.select(option, in: &filters) }
    #expect(people.selected(filters) == ["person:a", "person:r"] && filters.people.first?.profile?.id == "a")
    for option in places.options(Self.loaded) ?? [] { places.select(option, in: &filters) }
    #expect(filters.place == SearchPlace(country: "Japan", city: "Kyoto"))
    // Choosing a tag turns untagged off, and the reverse.
    let untagged = SearchWidgetID.untagged.descriptor, tags = SearchWidgetID.tags.descriptor
    untagged.select(WidgetOption(id: "on", label: .key("untagged")), in: &filters)
    tags.select(tags.options(Self.loaded)![0], in: &filters)
    #expect(!untagged.isActive(filters) && tags.isActive(filters))
  }

  /// Where a member shares theirs, favorites are a choice of two: one's own, or also those.
  @Test func favoritesDivideInTwoWhereAMemberSharesTheirs() {
    let widget = SearchWidget.dividedFavorites, options = widget.options(Self.loaded) ?? []
    #expect(options.map(\.label) == [.key("search_mode_favorites_mine"), .key("search_mode_favorites_shared")] && widget.kind == .single)
    var filters = SearchFilters()
    widget.select(options[0], in: &filters)
    #expect(filters.favorites == .mine && widget.selected(filters) == ["on"])
    widget.select(options[1], in: &filters)
    #expect(filters.favorites == .shared && widget.selected(filters) == ["shared"], "one in place of the other")
    #expect(widget.tokens(filters).map(\.text) == [.key("filter_shared_favorites")])
    widget.select(options[1], in: &filters)
    #expect(filters.favorites == .all, "chosen again it is taken back")
    // Everything else about it is the switch's.
    let plain = SearchWidgetID.favorites.descriptor
    #expect(plain.kind == .toggle && plain.options(Self.loaded)?.count == 1)
    #expect(widget.id == plain.id && widget.name == plain.name && widget.sizes == plain.sizes && widget.defaultSize == plain.defaultSize)
    filters.favorites = .shared
    #expect(plain.tokens(filters) == widget.tokens(filters))
    plain.clear(&filters)
    #expect(filters.isEmpty)
  }

  /// Divided in Photos and in a space only, and only while the server says a member shares theirs: one that does not say (an older
  /// server) has the switch alone. Chosen, it stays whatever the server says, so that it can be changed back.
  @Test func whereFavoritesAreDivided() {
    func shown(
      _ scope: SearchScope, whole: Bool? = nil, now: Bool? = nil, mine: Bool = true, _ favorites: SearchFavorites = .all
    ) -> SearchWidgetState? {
      func availability(_ shared: Bool?) -> SearchAvailability? {
        shared.map { shared in SearchListsTests.without { $0.hasFavorites = mine; $0.hasSharedFavorites = shared } }
      }
      var state = SearchState()
      state.filters.favorites = favorites
      let options = SearchListsTests.options { $0.availability = availability(now) }
      return state.widgets([.favorites], in: scope, on: Self.server, options: options, wholeScope: availability(whole)).first
    }
    let space = SearchScope.space(RemoteId(high: 1, low: 1)), album = SearchScope.album(RemoteId(high: 1, low: 2))
    for scope in [SearchScope.photos(), space] {
      #expect(shown(scope, whole: true, now: true)?.isDivided == true, "\(scope)")
      #expect(shown(scope, now: true)?.isDivided == true, "the whole scope not read yet: \(scope)")
      #expect(shown(scope, whole: true, now: false)?.isDivided == true, "other filters leave none of them: \(scope)")
      #expect(shown(scope, whole: false, now: false)?.isDivided == false, "\(scope)")
      #expect(shown(scope)?.isDivided == false, "nothing read: \(scope)")
      #expect(shown(scope, whole: false, now: false, .shared)?.isDivided == true, "chosen: \(scope)")
      // Somebody else's alone are reason enough to show it, and not to grey it.
      #expect(shown(scope, whole: true, now: true, mine: false)?.isEnabled == true, "\(scope)")
      #expect(shown(scope, whole: true, now: false, mine: false)?.isEnabled == false, "\(scope)")
      #expect(shown(scope, whole: false, now: false, mine: false) == nil, "\(scope)")
    }
    #expect(shown(album, whole: true, now: true)?.isDivided == false)
    #expect(shown(album, whole: true, now: true, mine: false) == nil)
    #expect(shown(.favorites, whole: true, now: true) == nil, "the page is that filter")
  }

  @Test func optionsWaitForTheirList() {
    let pending = SearchOptions()
    let waiting = SearchWidget.all.filter { $0.options(pending) == nil }.map(\.id)
    #expect(waiting == [.people, .when, .places, .tags, .camera])
    // Five stars always, with what the server counted.
    #expect(SearchWidgetID.rating.descriptor.options(Self.loaded)?.map(\.count) == [nil, nil, 2, nil, 1])
    #expect(SearchWidgetID.mediaType.descriptor.options(Self.loaded)?.map(\.count) == [6, 3])
    #expect(SearchWidgetID.people.descriptor.options(Self.loaded)?.map(\.symbol) == [nil, "pawprint"])
  }

  @Test func tokensAreOnePerValueAndGoOneByOne() {
    var state = SearchState()
    state.filters = Self.samples[0]
    let tokens = state.tokens(in: .photos())
    #expect(
      tokens.map(\.text) == [
        .verbatim("Anna"), .verbatim("Ben"), .date(.year(2024)), .verbatim("Kyoto"), .key("favorites"),
        .key("filter_sheet_media_videos"), .key("archived"), .stars(3), .verbatim("#beach"), .verbatim("#food"),
        .verbatim("A7"), .verbatim("“menu”"), .verbatim("“IMG”"), .verbatim("“dinner”"), .key("filter_has_no_album"), .key("filter_unidentified_people"),
      ])
    #expect(tokens.first?.face?.id == "a" && SearchWidgetID.people.descriptor.activeFace(state.filters)?.id == "a")
    // A page's own value is no token: it cannot be removed.
    #expect(!state.tokens(in: .place("Kyoto")).contains { $0.widget == .places })
    state.remove(tokens[0])
    #expect(state.filters.people.map(\.name) == ["Ben"])
    state.remove(tokens[12])
    #expect(state.filters.text == SearchText(ocr: "menu", description: "dinner"))
    for token in state.tokens(in: .photos()) { state.remove(token) }
    #expect(state.filters.isEmpty && state.tokens(in: .photos()).isEmpty)
  }

  @Test func theActiveSymbol() {
    var filters = SearchFilters()
    #expect(SearchWidget.all.map { $0.symbol(filters) } == SearchWidget.all.map(\.icon))
    filters.favoritesOnly = true
    filters.minRating = 2
    filters.mediaType = .video
    #expect(
      [SearchWidgetID.favorites, .rating, .mediaType].map { $0.descriptor.symbol(filters) } == ["heart.fill", "star.fill", "video"])
    filters.mediaType = .image
    #expect(SearchWidgetID.mediaType.descriptor.symbol(filters) == "photo")
  }

  @Test func theCountWithoutIsOnlyWhatAListCanTell() {
    let counts = SearchWidget.all.map { $0.countWithout(Self.loaded) }
    // Every photo has a month and is a photo or a video; places, cameras, tags and the rest leave some out or count twice.
    #expect(counts == [nil, 9, nil, nil, 9, nil, nil, nil, nil, nil, nil, nil, nil])
    #expect(SearchWidget.all.allSatisfy { $0.countWithout(SearchOptions()) == nil })
  }

  /// Typing's Filters section: each widget suggests its own options by the fuzzy rule, as rows that add
  /// it; a pet shows its paw; nothing typed is nothing; ratings are not typed.
  @Test func suggestionsComeFromTheWidgets() {
    let words = TypingTests.words
    let people = SearchWidgetID.people.descriptor.suggest("an", Self.loaded, words)
    #expect(people.map(\.primary) == [.addFilter(.people, WidgetOption(
      id: "person:a", label: .verbatim("Anna"), count: 4, face: PersonProfile(id: "a", kind: .person)))])
    #expect(SearchWidgetID.people.descriptor.suggest("rex", Self.loaded, words).first?.icon == .face(nil, isPet: true))
    #expect(SearchWidgetID.places.descriptor.suggest("kyo", Self.loaded, words).map(\.name) == ["Kyoto"])
    #expect(SearchWidgetID.places.descriptor.suggest("kyto", Self.loaded, words).map(\.name) == ["Kyoto"], "one typo")
    #expect(SearchWidgetID.people.descriptor.suggest(" ", Self.loaded, words).isEmpty)
    #expect(SearchWidgetID.rating.descriptor.suggest("3", Self.loaded, words).isEmpty)
    #expect(SearchWidgetID.text.descriptor.suggest("beach", Self.loaded, words).isEmpty, "a text has no options")
    // Every widget is asked: none is named by the typing panel.
    #expect(SearchWidget.all.flatMap { $0.suggest("beach", Self.loaded, words) }.map(\.name) == ["beach"])
  }

  @Test func accessibilityReadsTheValues() {
    #expect(SearchWidgetID.people.descriptor.accessibilityValue(Self.samples[0]) == [.verbatim("Anna"), .verbatim("Ben")])
    #expect(SearchWidget.all.filter(\.adjustable).map(\.id) == [.mediaType, .rating])
  }

  // MARK: Where a widget shows

  @Test func unidentifiedPeopleShowWhereTheServerHasThemAndAPhotoOfTheScopeHasOneOnEveryPage() {
    let widget = SearchWidgetID.unidentifiedPeople.descriptor, none = SearchListsTests.without { $0.hasUnidentifiedPeople = false }
    let me = SearchStateTests.photo
    let pages: [SearchScope] = [
      .photos(), .album(me), .spaceAlbum(me), .space(me), .place("Kyoto"), .favorites, .videos, .archive(owner: me), .person(me),
      .spacePerson(space: me, person: me), .recentlyAdded(owner: me), .recentlyTaken(owner: me),
    ]
    for scope in pages {
      func state(_ server: SearchServer, whole: SearchAvailability?, current: SearchAvailability? = nil) -> SearchSectionState {
        widget.availability(SearchFilters(), in: scope, on: server, wholeScope: whole, current: current)
      }
      #expect(state(Self.server, whole: SearchListsTests.everything) == .available)
      #expect(state(Self.server, whole: none) == .hidden)
      #expect(state(Self.server, whole: SearchListsTests.everything, current: none) == .greyed)
      #expect(state(SearchStateTests.older, whole: nil) == .hidden && state(.stock, whole: nil) == .hidden)
      var on = SearchState()
      on.filters.unidentifiedPeople = true
      let clock = SearchClock(today: SearchStateTests.today, zone: .gmt)
      #expect(SearchParams(scope, on, on: Self.server, clock: clock).hasUnidentifiedPeople == true)
      #expect(SearchParams(scope, on, on: SearchStateTests.older, clock: clock).hasUnidentifiedPeople == nil, "it would show every photo")
    }
  }

  @Test func serverGatesFailClosed() {
    // A widget of a newer server: its gate is a feature, and an answer without its dimension hides it.
    let lens = SearchWidget(
      .tags, name: "tags", icon: "tag", kind: .multi, section: .tags, binds: [], sizes: [.tile], defaultSize: .tile,
      isActive: { _ in false }, clear: { _ in }, tokens: { _ in [] }, has: { _, _ in nil },
      requires: { $0.features.contains("lensSearch") })
    let newer = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, features: ["lensSearch"])
    func state(_ server: SearchServer, whole: SearchAvailability?) -> SearchSectionState {
      lens.availability(SearchFilters(), in: .photos(), on: server, wholeScope: whole, current: nil)
    }
    #expect(state(Self.server, whole: nil) == .hidden && state(.stock, whole: nil) == .hidden)
    #expect(state(newer, whole: nil) == .available && state(newer, whole: SearchListsTests.everything) == .hidden)
    // A page that does not support it hides it, as one that fixes it does.
    let here = SearchWidget(
      .tags, name: "tags", icon: "tag", kind: .multi, section: .tags, binds: [], sizes: [.tile], defaultSize: .tile,
      isActive: { _ in true }, clear: { _ in }, tokens: { _ in [] }, has: { _, _ in true },
      supports: { if case .photos = $0 { true } else { false } })
    #expect(here.availability(SearchFilters(), in: .photos(), on: newer, wholeScope: nil, current: nil) == .available)
    #expect(here.availability(SearchFilters(), in: .favorites, on: newer, wholeScope: nil, current: nil) == .hidden)
    // Stock Immich lists nothing, so no widget that picks from the server's lists shows, nor "in an album", which it drops in
    // silence; the others do.
    let stock = SearchState().widgets(in: .photos(), on: .stock, options: .unsupported, wholeScope: nil).map(\.id)
    #expect(stock == [.favorites, .mediaType, .archived, .rating, .text, .untagged])
  }
}
