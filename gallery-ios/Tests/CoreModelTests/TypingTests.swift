import Testing
@testable import CoreModel

/// The typing panel's list, built from the registered sources over what is loaded: no request
/// per keystroke. Each test is a Given/When/Then of a typing rule.
struct TypingTests {
  // MARK: Given: a library

  static let names: [String: String] = [
    "favorites": "Favorites", "filter_shared_favorites": "Shared favorites", "filter_sheet_media_videos": "Videos", "filter_sheet_media_photos": "Photos",
    "archived": "Archived", "untagged": "Untagged", "filter_has_album": "Has album", "filter_has_no_album": "Has no album",
    "search_select_all": "Select all", "search_add_all_to_album": "Add all to an album", "settings": "Settings",
    "trash": "Trash", "search_add_to_album": "Add to album", "search_create_album": "Create album",
    "search_add_to_space": "Add to space", "share": "Share", "favorite": "Favorite", "delete": "Delete",
  ]

  /// The reader's names for the countries, in no language.
  static let countries = ["Japan": "Nippon", "Portugal": "Lusitania"]

  static let words = TypingWords(
    name: { text in
      switch text {
      case let .verbatim(name): name
      case let .country(name): countries[name] ?? name
      case let .key(key): names[key] ?? key
      case let .stars(n): "\(n) stars"
      case let .date(date): "\(date)"
      }
    }, monthNames: SuggestionMatcher.englishMonths)

  static let anna = SearchListsTests.person("Anna", 5, token: "person:anna", profile: "anna")
  static let options = SearchListsTests.options {
    $0.availability = SearchListsTests.everything
    $0.people = [anna, SearchListsTests.person("Ben", 2, token: "person:ben"), SearchListsTests.person("Joanna", 9, token: "person:jo")]
    $0.tags = [
      SearchTagOption(SearchTag(id: "t-kyoto", value: "kyoto-trip"), count: 61), SearchTagOption(SearchTag(id: "t-beach", value: "beach"), count: 3),
    ]
    $0.countries = [
      SearchCountry("Japan", count: 220, cities: [SearchNamedCount("Kyoto", count: 212), SearchNamedCount("Tokyo", count: 0)]),
      SearchCountry("Portugal", count: 30, cities: [SearchNamedCount("Lisbon", count: 30)]),
    ]
    $0.months = [
      SearchMonth(year: 2024, month: 6, count: 40), SearchMonth(year: 2023, month: 6, count: 3), SearchMonth(year: 2021, month: 1, count: 2),
    ]
    $0.cameras = [SearchCameraMake("Fujifilm", count: 9, models: [SearchNamedCount("X100V", count: 9)])]
    $0.mediaTypes = [SearchNamedCount("IMAGE", count: 90), SearchNamedCount("VIDEO", count: 12)]
  }

  static let kyoto2023 = RemoteId(high: 1, low: 1), dolomites = RemoteId(high: 1, low: 2), summer = RemoteId(high: 1, low: 3)
  static let family = RemoteId(high: 2, low: 1)
  static let scopes = [
    SearchScopeEntry(.album(kyoto2023), name: "Kyoto 2023", count: 212),
    SearchScopeEntry(.album(RemoteId(high: 1, low: 4)), name: "Japan trip", count: 260),
    SearchScopeEntry(.album(dolomites), name: "Dolomites", count: 96),
    SearchScopeEntry(.album(summer), name: "Summer 2024", count: 388),
    SearchScopeEntry(.album(RemoteId(high: 1, low: 5)), name: "Summer in Lisbon", count: 98),
    SearchScopeEntry(.space(family), name: "Family", count: 2642),
    SearchScopeEntry(.space(RemoteId(high: 2, low: 2)), name: "Family recipes", count: 318),
  ]

  static let server = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, features: ["smartSearch"])

  /// Results actions and Go to, as App registers them, and four of the selection's.
  static let actions: [TypingAction] = [
    TypingAction("selectAll", title: { .counted("search_select_all", $0.total ?? 0) }, icon: "checkmark.circle", target: .results),
    TypingAction("addAllToAlbum", title: { .counted("search_add_all_to_album", $0.total ?? 0) }, icon: "rectangle.stack", target: .results),
    TypingAction("addToAlbum", title: { _ in .plain(.key("search_add_to_album")) }, icon: "rectangle.stack", target: .selection),
    TypingAction("createAlbum", title: { _ in .plain(.key("search_create_album")) }, icon: "plus", target: .selection),
    TypingAction("addToSpace", title: { _ in .plain(.key("search_add_to_space")) }, icon: "person.2", target: .selection),
    TypingAction("share", title: { _ in .plain(.key("share")) }, icon: "square.and.arrow.up", target: .selection),
    TypingAction("favorite", title: { _ in .plain(.key("favorite")) }, icon: "heart", target: .selection),
    TypingAction(
      "delete", title: { _ in .plain(.key("delete")) }, icon: "trash", target: .selection, isDestructive: true,
      isOffered: { !$0.isReadOnly }),
    TypingAction("go:settings", title: { _ in .plain(.key("settings")) }, icon: "gear", target: .none, effect: .open(.settings)),
    TypingAction("go:trash", title: { _ in .plain(.key("trash")) }, icon: "trash", target: .none, effect: .open(.photoList(.trash))),
  ]

  static func context(_ change: (inout TypingContext) -> Void = { _ in }) -> TypingContext {
    var c = TypingContext(scope: .photos(), words: words)
    c.server = server
    c.options = options
    c.scopes = scopes
    c.total = 1234
    c.actions = actions
    c.runnable = Set(actions.map(\.id) + ["moveScope", "back", "open"])
    change(&c)
    return c
  }

  let registry = TypingRegistry.standard

  func sections(_ text: String, _ c: TypingContext = context()) -> [TypingSection] { registry.sections(text, c) }

  /// What a row says, in the test's words.
  func title(_ item: TypingItem) -> String {
    switch item.title {
    case let .plain(text): Self.words.name(text)
    case let .joined(texts): texts.map(Self.words.name).joined(separator: " · ")
    case let .counted(key, n): "\(Self.words.name(.key(key))) \(n)"
    case let .looksLike(text): "looks like \(text)"
    case let .backTo(name): "Back to \(Self.words.name(name))"
    case let .named(key, name): "\(Self.words.name(.key(key))) “\(name)”"
    }
  }

  func titles(_ section: TypingSection?) -> [String] { section?.items.map(title) ?? [] }

  func section(_ id: String, _ list: [TypingSection]) -> TypingSection? { list.first { $0.id == id } }

  // MARK: Before typing

  /// Given recents and albums opened, when the field is empty and nothing is selected, then Recent (with Clear) comes, then
  /// the two albums or spaces opened last.
  @Test func beforeTypingRecentThenRecentlyOpened() {
    var recents = SearchRecents()
    var older = SearchState(), newer = SearchState()
    older.filters.place = SearchPlace(country: "Japan", city: "Kyoto")
    older.filters.toggle(Self.anna.person)
    newer.submit("receipt")
    recents.record(older)
    recents.record(newer)
    recents.opened(.album(Self.dolomites))
    recents.opened(.space(Self.family))
    recents.opened(.album(Self.summer))
    let list = sections("", Self.context { $0.recents = recents })
    #expect(list.map(\.id) == ["recent", "opened"])
    #expect(list[0].canClear)
    #expect(titles(list[0]) == ["“receipt”", "Anna · Kyoto"])
    #expect(list[0].items.allSatisfy { $0.count == nil }, "recents carry no count")
    #expect(titles(list[1]) == ["Summer 2024", "Family"], "the two opened last, newest first")
    #expect(list[1].items.first?.primary == .moveScope(.album(Self.summer)))
  }

  /// Given photos selected, when the field is empty, then "12 selected" comes first with the first four actions and More
  /// actions, which types ">".
  @Test func withASelectionItsActionsComeFirst() {
    let list = sections("", Self.context { $0.selected = 12 })
    #expect(list.first?.id == "selection" && list.first?.title == .counted("selected_count", 12))
    #expect(list.first.map(titles) == ["Add to album", "Create album", "Add to space", "Share", "search_more_actions"])
    #expect(list.first?.items.last?.primary == .type(">"))
  }

  /// Given no recents, or recents cleared, then there is no Recent section until a new one.
  @Test func clearingHidesRecent() {
    var recents = SearchRecents()
    var state = SearchState()
    state.submit("dogs")
    recents.record(state)
    recents.clear()
    #expect(section("recent", sections("", Self.context { $0.recents = recents })) == nil)
    recents.record(state)
    #expect(titles(section("recent", sections("", Self.context { $0.recents = recents }))) == ["“dogs”"])
  }

  /// Given a recent with a person, place or tag the loaded options do not have, then it is greyed; a list not loaded greys
  /// nothing.
  @Test func recentsMissingFromTheOptionsAreGreyed() {
    var recents = SearchRecents()
    var gone = SearchState(), here = SearchState(), place = SearchState()
    gone.filters.toggle(SearchPerson(filterId: "person:zed", name: "Zed"))
    here.filters.toggle(Self.anna.person)
    place.filters.place = SearchPlace(country: "Peru")
    recents.record(gone)
    recents.record(here)
    recents.record(place)
    let list = section("recent", sections("", Self.context { $0.recents = recents }))
    #expect(list?.items.map(\.isGreyed) == [true, false, true])
    let unloaded = section("recent", sections("", Self.context { $0.recents = recents; $0.options = SearchOptions() }))
    #expect(unloaded?.items.map(\.isGreyed) == [false, false, false])
  }

  // MARK: While typing

  /// Given "kyo", then the top hit, Filters, Albums & spaces and "Photos that look like" come in that order, each only when it
  /// has something; the top hit is the best album.
  @Test func whileTypingTheSectionsComeInOrder() {
    let list = sections("kyo")
    #expect(list.map(\.id) == ["topHit", "filters", "smart"])
    #expect(titles(list[0]) == ["Kyoto 2023"] && list[0].style == .card)
    #expect(list[0].items[0].primary == .moveScope(.album(Self.kyoto2023)))
    #expect(titles(list[1]) == ["Kyoto", "kyoto-trip"])
    #expect(titles(list[2]) == ["looks like kyo"])
    let summer = sections("summer")
    #expect(summer.map(\.id) == ["topHit", "scopes", "smart"])
    #expect(titles(summer[0]) == ["Summer 2024"] && titles(summer[1]) == ["Summer in Lisbon"])
  }

  /// Given fewer than three letters, then no top hit: the albums are rows. Actions come from two letters, at most three.
  @Test func shortTextHasNoTopHitAndActionsFromTwoLetters() {
    let su = sections("su")
    #expect(section("topHit", su) == nil && titles(section("scopes", su)) == ["Summer 2024", "Summer in Lisbon"])
    #expect(section("actions", sections("s")) == nil)
    #expect(titles(section("actions", sections("se"))) == ["Select all 1234", "Settings"])
    #expect(section("actions", sections("a"))?.items.count == nil)
    #expect((section("actions", sections("add"))?.items.count ?? 0) <= 3)
  }

  /// Given a match on the page it names, then the card says you are searching here and moves nowhere.
  @Test func theTopHitOnItsOwnPage() {
    let list = sections("dolo", Self.context { $0.scope = .album(Self.dolomites) })
    let card = list.first { $0.id == "topHit" }?.items.first
    #expect(card?.isHere == true && card?.primary == nil)
    #expect(section("topHit", sections("dolo"))?.items.first?.isHere == false)
  }

  /// Given matches in several widgets, then up to four filters, ranked by the fuzzy score then count; each with its count;
  /// a match that leaves nothing is greyed; one already chosen shows it.
  @Test func filtersAreRankedCountedAndCapped() {
    let k = section("filters", sections("kyoto"))
    #expect(titles(k) == ["Kyoto", "kyoto-trip"] && k?.items.map(\.count) == [212, 61])
    #expect(section("filters", sections("tokyo"))?.items.first?.isGreyed == true, "Tokyo has none")
    let many = Self.context {
      var part = SearchOptionsPart()
      part.tags = (1...9).map { (n: Int) in SearchTagOption(SearchTag(id: "b\(n)", value: "beach\(n)"), count: n) }
      // Its own options: merged into the others, their tags would stay as having nothing (#910).
      $0.options = SearchOptions()
      $0.options.merge(part)
    }
    #expect(titles(section("filters", sections("beach", many))) == ["beach9", "beach8", "beach7", "beach6"], "four, the most first")
    var chosen = SearchState()
    chosen.filters.place = SearchPlace(country: "Japan", city: "Kyoto")
    #expect(section("filters", sections("kyoto", Self.context { $0.state = chosen }))?.items.first?.isChosen == true)
    // Cities name their country under them.
    #expect(section("filters", sections("kyoto"))?.items.first?.subtitle == .plain(.country("Japan")))
  }

  /// A country is found by the reader's name for it and by the stored one, which its filter keeps.
  @Test func countriesByEitherName() {
    for typed in ["nippon", "japan"] {
      let row = section("filters", sections(typed))?.items.first { $0.title == .plain(.country("Japan")) }
      #expect(row?.primary == .addFilter(.places, WidgetOption(id: "Japan", label: .country("Japan"), count: 220)), "\(typed)")
      #expect(row?.name?.lowercased() == typed, "the name it was found by, which Return goes by")
    }
  }

  /// Given a "family" tag, when "fam" is typed, then the tag found by the start of its name comes first, and Favorites, found
  /// only by one typo ("fav" for "fam": three letters, the first right, so 6.7 forgives it), after it, though Favorites is
  /// listed first and neither has more photos (the tag has none left, Favorites no count).
  @Test func aTypoRanksBelowTheStartOfAName() {
    let family = Self.context {
      var part = SearchOptionsPart()
      part.tags = [SearchTagOption(SearchTag(id: "t-family", value: "family"), count: 0)]
      $0.options.merge(part)
    }
    #expect(titles(section("filters", sections("fam", family))) == ["family", "Favorites"])
    #expect(titles(section("filters", sections("fam"))) == ["Favorites"], "the typo alone still finds it")
  }

  /// Given years, decades, months, toggles and a media type by name, then each is a filter suggestion.
  @Test func filtersCoverDatesTogglesAndMedia() {
    #expect(titles(section("filters", sections("2024"))).contains("\(SearchDate.year(2024))"))
    #expect(titles(section("filters", sections("24"))).contains("\(SearchDate.year(2024))"), "a year's ending")
    #expect(titles(section("filters", sections("2020s"))) == ["\(SearchDate.decade(2020))"])
    #expect(titles(section("filters", sections("jun"))) == ["\(SearchDate.month(year: 2024, month: 6))", "\(SearchDate.month(year: 2023, month: 6))"])
    #expect(titles(section("filters", sections("favo"))) == ["Favorites"])
    #expect(titles(section("filters", sections("videos"))) == ["Videos"])
    #expect(section("filters", sections("fa")) == nil, "a toggle needs three letters")
    #expect(titles(section("filters", sections("x100"))) == ["X100V"])
    // Ratings are not typed: "3" finds no stars.
    #expect(section("filters", sections("star")) == nil)
  }

  /// Given a page that fixes a widget or a server without it, then that widget suggests nothing.
  /// Typed where a member shares theirs, both choices come by their whole names; elsewhere the switch alone.
  @Test func sharedFavoritesAreTypedWhereAMemberSharesTheirs() {
    func favorites(_ scope: SearchScope, shared: Bool, _ text: String) -> [TypingItem] {
      section("filters", sections(text, Self.context { c in
        c.scope = scope
        c.options = SearchListsTests.options { $0.availability = SearchListsTests.without { $0.hasSharedFavorites = shared } }
      }))?.items ?? []
    }
    #expect(favorites(.photos(), shared: true, "favo").map(title) == ["Favorites", "Shared favorites"])
    #expect(favorites(.photos(), shared: true, "shared").count == 1)
    #expect(favorites(.photos(), shared: false, "favo").count == 1 && favorites(.photos(), shared: false, "shared").isEmpty)
    #expect(favorites(.album(Self.dolomites), shared: true, "shared").isEmpty)
    var state = SearchState()
    if case let .addFilter(widget, option)? = favorites(.photos(), shared: true, "shared").first?.primary {
      widget.descriptor.select(option, in: &state.filters)
    }
    #expect(state.filters.favorites == .shared)
  }

  @Test func filtersFollowWhatThePageShows() {
    #expect(section("filters", sections("favo", Self.context { $0.scope = .favorites })) == nil)
    #expect(section("filters", sections("kyoto", Self.context { $0.server = nil })) == nil, "nothing before the server answers")
  }

  /// Given any text, then "Photos that look like" is listed last, always, even on an exact match.
  @Test func looksLikeIsAlwaysListed() {
    for text in ["kyoto", "Kyoto", "zzz", "2024"] {
      #expect(sections(text).last?.items.map(\.primary) == [.lookLike(text)], "\(text)")
    }
    #expect(sections("  ").isEmpty, "spaces are nothing typed")
  }

  /// Given a server with smart search off, when text is typed, then "Photos that look like" is greyed with the reason and runs
  /// nothing, so Return does nothing either, while a filter whose name is the text still applies. Before the server has said
  /// what it can do, the row is greyed too, without a reason (server gates fail closed).
  @Test func smartSearchOffIsGreyedAndReturnDoesNotRunIt() {
    let off = Self.context { $0.server = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true) }
    let row = sections("kyo", off).last?.items.first
    #expect(row?.id == "smart" && row?.isGreyed == true && row?.primary == nil && row?.isReturn == false)
    #expect(row?.subtitle == .plain(.key("cmdk_smart_unavailable")))
    #expect(registry.returnEffect("kyo", off) == nil, "Return runs nothing")
    #expect(registry.returnEffect("KYOTO", off).map { if case .addFilter(.places, _) = $0 { true } else { false } } == true)
    let unknown = sections("kyo", Self.context { $0.server = nil }).last?.items.first
    #expect(unknown?.isGreyed == true && unknown?.primary == nil && unknown?.subtitle == nil)
    #expect(registry.returnEffect("kyo", Self.context { $0.server = nil }) == nil)
  }

  // MARK: Return

  /// Given exactly one suggestion whose name is the typed text (case and diacritics ignored), Return applies it and that row
  /// shows the hint; otherwise Return runs "Photos that look like", and its row shows the hint.
  @Test func returnAppliesTheOneExactMatch() {
    let exact = sections("KYOTO")
    #expect(registry.returnEffect("KYOTO", Self.context()) == .addFilter(.places, WidgetOption(
      id: "Japan\u{1F}Kyoto", label: .verbatim("Kyoto"), count: 212, parent: "Japan")))
    #expect(section("filters", exact)?.items.first?.isReturn == true && exact.last?.items.first?.isReturn == false)
    let fuzzy = sections("kyo")
    #expect(registry.returnEffect("kyo", Self.context()) == .lookLike("kyo"))
    #expect(fuzzy.last?.items.first?.isReturn == true && section("filters", fuzzy)?.items.allSatisfy { !$0.isReturn } == true)
    #expect(registry.returnEffect("kyoto-trip", Self.context()).map { if case .addFilter(.tags, _) = $0 { true } else { false } } == true)
    #expect(registry.returnEffect("2024", Self.context()) == .addFilter(.when, WidgetOption(id: "2024", label: .date(.year(2024)), count: 40)))
  }

  /// Given two suggestions with the typed name, then Return runs smart search: it cannot tell which one is meant.
  @Test func twoExactMatchesAreNotOne() {
    let c = Self.context {
      var part = SearchOptionsPart()
      part.people = [SearchListsTests.person("Lisbon", 3, token: "person:lisbon")]
      $0.options.merge(part)
    }
    #expect(registry.returnEffect("lisbon", c) == .lookLike("lisbon"))
  }

  /// Given a prefix, Return never runs smart search: an exact person under @ is applied, anything else does nothing.
  @Test func returnOnAPrefixNeverSearches() {
    #expect(registry.returnEffect("@anna", Self.context()).map { if case .addFilter(.people, _) = $0 { true } else { false } } == true)
    for text in ["@an", "#", "/summer", ">sel", ">"] { #expect(registry.returnEffect(text, Self.context()) == nil, "\(text)") }
    #expect(registry.returnEffect("", Self.context()) == nil)
  }

  // MARK: Prefixes

  /// The prefixes are @ People · # Tags · / Albums · > Actions, from the registry.
  @Test func thePrefixRow() {
    #expect(registry.prefixes.map(\.char) == ["@", "#", "/", ">"])
    #expect(registry.prefixes.map(\.label) == ["people", "tags", "albums", "actions"])
  }

  /// Given @, only people; # only tags; / every album and space but the current; > every action, and Go to with nothing
  /// selected.
  @Test func eachPrefixListsItsOwn() {
    #expect(sections("@an").map(\.id) == ["people"] && titles(sections("@an")[0]) == ["Anna"])
    #expect(titles(sections("@")[0]) == ["Anna", "Ben", "Joanna"], "everyone, in the server's order")
    #expect(titles(sections("@joana")[0]) == ["Joanna"], "fuzzy")
    if case .face = sections("@an")[0].items[0].icon {} else { Issue.record("people show their faces") }
    #expect(sections("#").map(\.id) == ["tags"] && titles(sections("#be")[0]) == ["beach"])
    let slash = sections("/", Self.context { $0.scope = .album(Self.dolomites) })
    #expect(slash.map(\.id) == ["searchIn", "scopes"] && slash[1].items.count == Self.scopes.count - 1)
    #expect(!titles(slash[1]).contains("Dolomites"))
    #expect(titles(section("scopes", sections("/sumer"))) == ["Summer 2024", "Summer in Lisbon"])
    let actions = sections(">")
    #expect(actions.map(\.id) == ["actions", "goTo"])
    #expect(titles(actions[0]) == ["Select all 1234", "Add all to an album 1234"] && titles(actions[1]) == ["Settings", "Trash"])
    let selected = sections(">", Self.context { $0.selected = 3 })
    #expect(selected.map(\.id) == ["actions"] && titles(selected[0]).first == "Add to album" && titles(selected[0]).contains("Delete"))
    #expect(selected[0].items.first { title($0) == "Delete" }?.isDestructive == true)
  }

  // MARK: Where the search looks

  /// Given an album page whose way back is the Family space, when `/` is typed, then "Search in, keeping your filters" comes
  /// first with the Library and "Back to Family", then every album and space but this one; the text narrows only the albums
  /// and spaces.
  @Test func slashListsTheLibraryAndTheWayBackFirst() {
    let c = Self.context {
      $0.scope = .album(Self.dolomites)
      $0.back = .space(Self.family)
    }
    let list = sections("/", c)
    #expect(list.map(\.id) == ["searchIn", "scopes"])
    #expect(list[0].title == .plain(.key("search_keeping_filters")))
    #expect(titles(list[0]) == ["library", "Back to Family"])
    #expect(list[0].items.map(\.primary) == [.moveScope(.photos()), .back])
    #expect(list[0].items[0].subtitle == .plain(.key("search_all_your_photos")))
    #expect(!titles(list[1]).contains("Dolomites"))
    let narrowed = sections("/sumer", c)
    #expect(titles(narrowed[0]) == ["library", "Back to Family"] && titles(narrowed[1]) == ["Summer 2024", "Summer in Lisbon"])
  }

  /// Given the Library, reached from an album of another tab, then `/` offers no Library, which is here, but the way back.
  @Test func slashInTheLibraryOffersOnlyTheWayBack() {
    let list = sections("/", Self.context { $0.back = .album(Self.summer) })
    #expect(titles(section("searchIn", list)) == ["Back to Summer 2024"])
    #expect(titles(section("scopes", list)).count == Self.scopes.count)
    #expect(section("searchIn", sections("/"))?.items == nil, "nothing to go back to, and already in the Library")
  }

  /// Given an album reached from the Library, then the Library row is the way back: no "Back to Library" beside it. A page the
  /// albums list does not know is named by the name it was given, else by what it is.
  @Test func theWayBackIsNamed() {
    let fromLibrary = sections("/", Self.context { $0.scope = .album(Self.dolomites); $0.back = .photos() })
    #expect(titles(section("searchIn", fromLibrary)) == ["library"])
    let fromFavorites = sections("/", Self.context { $0.scope = .album(Self.dolomites); $0.back = .favorites })
    #expect(titles(section("searchIn", fromFavorites)) == ["library", "Back to Favorites"])
    let named = sections("/", Self.context { $0.scope = .space(Self.family); $0.back = .person(Self.summer); $0.backName = "Anna" })
    #expect(titles(section("searchIn", named)) == ["library", "Back to Anna"])
    if case .symbol("person.2") = section("searchIn", sections("/", Self.context { $0.scope = .album(Self.dolomites); $0.back = .space(Self.family) }))?.items[1].icon {} else {
      Issue.record("a space's way back shows the space symbol")
    }
  }

  /// Until App moves the search, the rows are greyed and do nothing.
  @Test func slashRowsWaitForTheirHooks() {
    let c = Self.context {
      $0.scope = .album(Self.dolomites)
      $0.back = .space(Self.family)
      $0.runnable = []
    }
    let list = sections("/", c)
    #expect(list.flatMap(\.items).allSatisfy { $0.isGreyed && $0.primary == nil })
    let wired = sections("/", Self.context { $0.scope = .album(Self.dolomites); $0.back = .space(Self.family); $0.runnable = ["moveScope"] })
    #expect(wired[0].items.map(\.isGreyed) == [false, true], "Back has its own hook")
  }

  /// An action the user may not take is not listed, and neither is one nothing in the app runs: greyed, it gave no reason
  /// and nothing would ever make it work.
  @Test func actionsFollowWhatIsOffered() {
    #expect(!titles(sections(">", Self.context { $0.selected = 3; $0.isReadOnly = true })[0]).contains("Delete"))
    let unwired = sections(">", Self.context { $0.runnable = [] })
    #expect(unwired.flatMap(\.items).isEmpty, "no action without a run")
    let some = sections(">", Self.context { $0.runnable = ["selectAll", "open"] })
    #expect(some.flatMap(\.items).map(\.id) == ["action-selectAll", "action-go:settings", "action-go:trash"])
    #expect(some.flatMap(\.items).allSatisfy { !$0.isGreyed && $0.primary != nil })
  }

  // MARK: Registries (6.7.2)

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

  // MARK: Effects on the search

  /// Tapping a filter adds it (never takes it away), the place replaces another, a person page's own person is not added
  /// twice; Photos that look like is the query, at relevance; a recent replaces filters and query.
  @Test func effectsChangeTheSearch() {
    var state = SearchState()
    let anna = WidgetOption(id: "person:anna", label: .verbatim("Anna"), face: PersonProfile(id: "anna", kind: .person))
    let first = state.apply(.addFilter(.people, anna)), again = state.apply(.addFilter(.people, anna))
    #expect(first && again && state.filters.people.map(\.filterId) == ["person:anna"])
    _ = state.apply(.addFilter(.places, WidgetOption(id: "Japan\u{1F}Kyoto", label: .verbatim("Kyoto"), parent: "Japan")))
    _ = state.apply(.addFilter(.places, WidgetOption(id: "Portugal", label: .verbatim("Portugal"))))
    #expect(state.filters.place == SearchPlace(country: "Portugal"))
    _ = state.apply(.addFilter(.when, WidgetOption(id: "2020s", label: .date(.decade(2020)))))
    #expect(state.filters.date == .decade(2020))
    var fixed = SearchState()
    _ = fixed.apply(.addFilter(.people, anna), fixed: SearchPerson(filterId: "person:anna", name: "Anna"))
    #expect(fixed.filters.people.isEmpty)
    let looked = state.apply(.lookLike("dogs"))
    #expect(looked && state.query == .text("dogs") && state.sort == .relevance)
    var recent = SearchState()
    recent.filters.favoritesOnly = true
    let recalled = state.apply(.recall(SearchRecent(recent)))
    #expect(recalled && state.filters == recent.filters && state.query == .none && state.sort == .newest)
    let moved = state.apply(.moveScope(.album(Self.dolomites))), acted = state.apply(.action("share"))
    #expect(!moved && !acted, "not the search's to do")
  }

  /// Return on / and > text never runs smart search, as with @ and #.
  @Test func submitRefusesEveryPrefix() {
    var state = SearchState()
    for text in ["@anna", "#beach", "/summer", ">add"] {
      let taken = state.submit(text)
      #expect(!taken && state.query == .none, "\(text)")
    }
  }
}
