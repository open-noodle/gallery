import Testing
@testable import CoreModel

/// search_suggestion_matcher_test.dart, the chip row, the filter sheet and the chip sheets.
struct SearchListsTests {
  static func person(_ name: String, _ count: Int? = nil, token: String? = nil, pet: Bool? = nil, profile: String? = nil)
    -> SearchPersonOption
  {
    SearchPersonOption(
      SearchPerson(
        filterId: token ?? "person:\(name)", name: name, profile: profile.map { PersonProfile(id: $0, kind: .person) }),
      count: count, isPet: pet
    )
  }

  static func options(_ change: (inout SearchOptionsPart) -> Void) -> SearchOptions {
    var part = SearchOptionsPart(), options = SearchOptions()
    change(&part)
    options.merge(part)
    return options
  }

  static let everything = SearchAvailability(
    hasAssets: true, hasPeople: true, hasTags: true, hasPlaces: true, hasCameras: true, hasRatings: true, hasImages: true,
    hasVideos: true,
    hasFavorites: true, hasAssetsInAlbum: true, hasAssetsNotInAlbum: true
  )
  static func without(_ change: (inout SearchAvailability) -> Void) -> SearchAvailability {
    var a = everything
    change(&a)
    return a
  }

  // MARK: Suggestions

  let matcher = SuggestionMatcher()

  static let kyoto = options {
    $0.people = [person("Anna", 5), person("Ben", 2), person("Joanna", 9), person("Zoë Ångström", 1)]
    $0.tags = [
      SearchTagOption(SearchTag(id: "1", value: "beach"), count: 1),
      SearchTagOption(SearchTag(id: "2", value: "food/beans"), count: 8),
    ]
    $0.countries = [
      SearchCountry("Japan", count: 9, cities: [SearchNamedCount("Kyoto", count: 5)]),
      SearchCountry("Portugal", count: 3, cities: [SearchNamedCount("Lisbon", count: 3)]),
      SearchCountry("Germany", count: 1, cities: [SearchNamedCount("Berlin", count: 1)]),
    ]
    $0.months = [SearchMonth(year: 2024, month: 6, count: 5)]
  }

  @Test func atMatchesPeopleOnlyAndHashTagsOnly() {
    let people = matcher.match(" @an", Self.kyoto)
    #expect(people.people.map(\.person.name) == ["Anna", "Zoë Ångström", "Joanna"])
    #expect(people.tags.isEmpty && people.places.isEmpty && people.dates.isEmpty && people.smartSearch == nil)
    #expect(matcher.match("@", Self.kyoto).people.map(\.person.name) == ["Joanna", "Anna", "Ben", "Zoë Ångström"])
    let tags = matcher.match("#be", Self.kyoto)
    #expect(tags.tags.map(\.tag.value) == ["beach", "food/beans"] && tags.people.isEmpty && tags.smartSearch == nil)
    #expect(matcher.match("#", Self.kyoto).tags.map(\.tag.value) == ["food/beans", "beach"])
  }

  @Test func startsBeforeWordsBeforeInsideThenTheMostPhotos() {
    let all = Self.options {
      $0.people = [
        Self.person("Hannah", 90), Self.person("Mary-Ann", 80), Self.person("Anton", 1), Self.person("Ann", 2),
        Self.person("Lee Anders", 70),
        Self.person("x_anna", 60), Self.person("Andrea"),
      ]
    }
    #expect(
      matcher.match("@an", all).people.map(\.person.name) == [
        "Ann", "Anton", "Andrea", "Mary-Ann", "Lee Anders", "x_anna", "Hannah",
      ])
    let equal = Self.options { $0.people = [Self.person("Ab", 3, token: "1"), Self.person("Aa", 3, token: "2")] }
    #expect(matcher.match("@a", equal).people.map(\.person.filterId) == ["1", "2"])
  }

  @Test func marksAndCaseDoNotMatterInAnyApp() {
    let all = Self.options { $0.people = ["Łukasz", "Øystein", "Straße", "İpek", "Ægir", "E\u{301}mile"].map { Self.person($0) } }
    for (typed, name) in [
      ("luk", "Łukasz"), ("oys", "Øystein"), ("strase", "Straße"), ("ipek", "İpek"), ("aegir", "Ægir"), ("ÉMI", "E\u{301}mile"),
    ] {
      #expect(matcher.match("@\(typed)", all).people.map(\.person.name) == [name], "\(typed)")
    }
    #expect(foldedUnits("ÀéÎõÜñçŁøßÆﬁ\u{A0}ſ") == Array("aeiounclosaefi l".utf16))
  }

  @Test func placesAreCitiesWithTheirCountryAndCountries() {
    #expect(matcher.match("lis", Self.kyoto).places == [.place(SearchPlace(country: "Portugal", city: "Lisbon"), count: 3)])
    #expect(matcher.match("portu", Self.kyoto).places == [.place(SearchPlace(country: "Portugal"), count: 3)])
  }

  @Test func plainTextIsThreeOfEachAndASmartSearch() {
    let many = Self.options { part in
      part.people = (1...9).map { (n: Int) in Self.person("be\(n)", n) }
      part.tags = (1...9).map { SearchTagOption(SearchTag(id: "\($0)", value: "be\($0)"), count: $0) }
      part.countries = (1...9).map { SearchCountry("be\($0)", count: $0) }
    }
    let found = matcher.match("be ", many)
    #expect(found.people.map(\.person.name) == ["be9", "be8", "be7"])
    #expect(found.tags.count == 3)
    #expect(found.places.count == 3)
    #expect(found.smartSearch == "be")
    #expect(matcher.match("@be", many).people.count == 8 && matcher.match("#be", many).tags.count == 8)
    #expect(matcher.match("   ", many).isEmpty && !matcher.match("   ", many).isLoading)
  }

  static let months = options { part in
    part.months = [
      (2019, 6, 9), (2025, 6, 0), (2024, 6, 2), (2024, 7, 3), (2024, 1, 6), (2021, 6, 4), (2023, 6, 1), (2005, 3, 8),
      (1998, 3, 7),
    ]
      .map { SearchMonth(year: $0.0, month: $0.1, count: $0.2) }
  }

  @Test func digitsAreYears() {
    #expect(
      matcher.match("20", Self.months).dates == [
        .date(.year(2025), count: 0), .date(.year(2024), count: 11), .date(.year(2023), count: 1),
      ])
    #expect(
      matcher.match("1998", Self.months).dates == [.date(.year(1998), count: 7)]
        && matcher.match("2022", Self.months).dates.isEmpty)
    #expect(matcher.match("20245", Self.months).dates.isEmpty && matcher.match("٢٠", Self.months).dates.isEmpty)
  }

  @Test func decadesHaveFourDigitsOrTwo() {
    for typed in ["2020s", "20s", "2020S"] {
      #expect(matcher.match(typed, Self.months).dates == [.date(.decade(2020), count: 16)], "\(typed)")
    }
    #expect(
      matcher.match("10s", Self.months).dates == [.date(.decade(2010), count: 9)]
        && matcher.match("1990s", Self.months).dates == [.date(.decade(1990), count: 7)])
    for typed in ["1980s", "2021s", "120s", "s", "0s", "+20s", "+0s", "-0s"] {
      #expect(matcher.match(typed, Self.months).dates.isEmpty, "\(typed)")
    }
  }

  @Test func monthsAreNamesOfTwoLettersInEitherLanguage() {
    let june: [SearchSuggestion] = [
      .date(.month(year: 2024, month: 6), count: 2), .date(.month(year: 2023, month: 6), count: 1),
      .date(.month(year: 2021, month: 6), count: 4),
    ]
    #expect(matcher.match("jun", Self.months).dates == june && matcher.match("JUNE", Self.months).dates == june)
    #expect(matcher.match("j", Self.months).dates.isEmpty && matcher.match("jun2", Self.months).dates.isEmpty)
    let german = SuggestionMatcher(monthNames: [
      "Januar", "Februar", "März", "April", "Mai", "Juni", "Juli", "August", "September", "Oktober", "November", "Dezember",
    ])
    for typed in ["mär", "mar", "march"] {
      #expect(german.match(typed, Self.months).dates.last == .date(.month(year: 1998, month: 3), count: 7), "\(typed)")
    }
  }

  @Test func onlyTheListsAPrefixNeedsAreWaitedFor() {
    let empty = SearchOptions()
    #expect(matcher.match("@", empty).isLoading && matcher.match("#", empty).isLoading && matcher.match("an", empty).isLoading)
    let people = Self.options { $0.people = [] }
    #expect(
      !matcher.match("@x", people).isLoading && matcher.match("#x", people).isLoading && matcher.match("x", people).isLoading)
    var failed = SearchOptions()
    failed.fail([.people])
    #expect(
      matcher.match("@", failed).hasFailed && !matcher.match("@", failed).isLoading && !matcher.match("#", failed).hasFailed)
    #expect(matcher.match("x", failed).hasFailed && matcher.match("x", failed).isLoading)
    let noMonths = Self.options { $0.people = []; $0.tags = []; $0.countries = [] }
    #expect(matcher.match("x", noMonths).isLoading && !matcher.match("@", noMonths).isLoading)
    #expect(!matcher.match("@", .unsupported).isLoading && !matcher.match("@", .unsupported).hasFailed)
  }

  // MARK: Options

  @Test func optionsFillInAndNeverVanish() {
    var options = SearchOptions()
    var first = SearchOptionsPart(), second = SearchOptionsPart()
    first.availability = Self.everything
    first.total = 4
    first.stale = true
    second.people = [Self.person("Anna")]
    options.merge(first)
    options.merge(second)
    #expect(
      options.lists.total == 4 && options.lists.people?.count == 1 && options.isStale && options.availability == Self.everything)
    options.fail([.tags])
    #expect(
      options.hasError && options.hasFailed(.tags) && !options.isPending(.tags) && options.isPending(.places)
        && !options.isPending(.people))
    options.restart(hasCounts: false)
    #expect(
      !options.isStale && !options.hasError && options.failed.isEmpty && options.lists.total == 4 && !options.hasCounts
        && options.isPending(.tags))
    // What is loaded shows although its next request failed.
    options.fail()
    #expect(!options.hasFailed(.people) && !options.hasFailed(.total) && options.hasFailed(.time))
    #expect(!SearchOptions.unsupported.isPending(.people) && !SearchOptions.unsupported.facetsSupported)
  }

  @Test func eachListIsItsOwnDimension() {
    let parts: [(SearchDimension, (inout SearchOptionsPart) -> Void)] = [
      (.total, { $0.total = 0 }), (.time, { $0.months = [] }), (.people, { $0.people = [] }), (.tags, { $0.tags = [] }),
      (.places, { $0.countries = [] }), (.cameras, { $0.cameras = [] }), (.ratings, { $0.ratings = [] }),
      (.mediaTypes, { $0.mediaTypes = [] }),
    ]
    #expect(parts.map(\.0) == SearchDimension.allCases)
    for (dimension, change) in parts {
      let options = Self.options(change)
      #expect(SearchDimension.allCases.filter { !options.isPending($0) } == [dimension])
    }
  }

  @Test func anOlderServersCitiesCome() {
    var options = Self.options { $0.countries = [SearchCountry("Japan"), SearchCountry("Spain")] }
    options.setCities([SearchNamedCount("Madrid")], of: "Spain")
    options.setCities([SearchNamedCount("x")], of: "Nowhere")
    #expect(options.lists.countries == [SearchCountry("Japan"), SearchCountry("Spain", cities: [SearchNamedCount("Madrid")])])
  }

  @Test func staleAnswersAreAskedAgainLessAndLess() {
    #expect((0...6).map { staleRetryWait(attempt: $0) } == [2, 4, 8, 16, 30, 30, 30].map { .seconds($0) })
    #expect(staleRetryWait(attempt: 1000) == .seconds(30) && staleRetryWait(attempt: -1) == .seconds(2))
  }

  @Test func theWholeScopeIsRememberedFromAnUnfilteredAnswer() {
    var scope = SearchScopeAvailability(), filtered = SearchState()
    filtered.filters.minRating = 1
    let some = Self.options { $0.availability = Self.without { $0.hasTags = false } }
    scope.remember(some, for: filtered)
    #expect(scope.value == nil)
    scope.remember(Self.options { $0.availability = Self.everything; $0.stale = true }, for: SearchState())
    #expect(scope.value == Self.everything && scope.isStale)
    scope.remember(some, for: filtered)
    #expect(scope.value == Self.everything)
    scope.refresh(some.lists)
    #expect(scope.value?.hasTags == false && !scope.isStale)
    scope.refresh(SearchOptionsPart())
    #expect(scope.value?.hasTags == false)
  }

  @Test func monthsComeFromBucketKeys() {
    #expect(SearchMonth(bucket: "2024-06-01", count: 3) == SearchMonth(year: 2024, month: 6, count: 3))
    #expect(SearchMonth(bucket: "2023-12-01T00:00:00.000Z", count: 4) == SearchMonth(year: 2023, month: 12, count: 4))
    for bad in ["", "2024", "2024-13-01", "a-b-c", "T"] { #expect(SearchMonth(bucket: bad, count: 1) == nil, "\(bad)") }
  }

  // MARK: Chips

  func chips(
    _ scope: SearchScope = .photos(), whole: SearchAvailability? = everything, now: SearchAvailability? = everything,
    fixed: SearchPerson? = nil,
    _ change: (inout SearchState) -> Void = { _ in }
  ) -> [String] {
    var state = SearchState()
    change(&state)
    let options = Self.options { $0.availability = now }
    return state.chips(in: scope, options: options, wholeScope: whole, fixed: fixed)
      .map { "\($0.chip)" + ($0.isActive ? "+" : "") + ($0.isEnabled ? "" : "-") }
  }

  @Test func aChipHidesForTheScopeAndGreysForTheFilters() {
    #expect(chips() == ["people", "when", "places", "tags"])
    #expect(chips(whole: nil, now: nil) == ["people", "when", "places", "tags"])
    let nothing = Self.without { $0.hasAssets = false; $0.hasPeople = false; $0.hasPlaces = false; $0.hasTags = false }
    #expect(chips(whole: nothing, now: nothing) == [] && chips(now: nothing) == ["people-", "when-", "places-", "tags-"])
    #expect(chips(whole: Self.without { $0.hasTags = false }) == ["people", "when", "places"])
    #expect(chips(.place("Kyoto")) == ["people", "when", "tags"])
    let active = chips(whole: nothing, now: nothing) {
      $0.filters.toggle(SearchPerson(filterId: "a", name: "A"))
      $0.filters.date = .year(2024)
      $0.filters.place = SearchPlace(city: "Kyoto")
      $0.filters.toggle(SearchTag(id: "t", value: "t"))
    }
    #expect(active == ["people+", "when+", "places+", "tags+"])
    #expect(chips(whole: nothing, now: nothing, fixed: SearchPerson(filterId: "p", name: "P")) == ["people+"])
    // A date range leaves When to be replaced, though it is not its chip that is on.
    #expect(
      chips(now: nothing) { $0.filters.date = .custom(from: nil, to: SearchStateTests.today) } == [
        "people-", "when", "places-", "tags-",
      ])
    #expect(SearchState().chips(in: .photos(), options: .unsupported, wholeScope: nil) == [])
  }

  @Test func extrasAreWhatIsOnAndNotTheScreens() {
    var s = SearchState()
    #expect(s.extras(in: .photos()) == [])
    s.filters.favoritesOnly = true
    s.filters.mediaType = .video
    s.filters.minRating = 2
    s.filters.camera = SearchCamera(make: "Sony")
    s.filters.album = .inAlbum
    s.filters.text.fileName = "IMG"
    s.filters.date = .custom(from: nil, to: SearchStateTests.today)
    s.filters.archivedOnly = true
    s.filters.setUntagged(true)
    #expect(s.extras(in: .photos()) == SearchExtraFilter.allCases && s.activeFilterCount(in: .photos()) == 9)
    #expect(!s.extras(in: .favorites).contains(.favorites) && !s.extras(in: .videos).contains(.mediaType))
    #expect(
      !s.extras(in: .album(SearchStateTests.photo)).contains(.album)
        && !s.extras(in: .archive(owner: SearchStateTests.photo)).contains(.archived))
    for extra in SearchExtraFilter.allCases {
      s.clear(extra)
      #expect(!s.extras(in: .photos()).contains(extra))
    }
    #expect(s.isEmpty)
    s.filters.text.ocr = "  "
    s.filters.date = .year(2024)
    #expect(s.extras(in: .photos()) == [])
  }

  @Test func clearAllShowsFromTwo() {
    var s = SearchState()
    s.filters.date = .year(2024)
    #expect(s.activeFilterCount(in: .photos()) == 1 && !s.offersClearAll(in: .photos()))
    s.submit("beach")
    #expect(s.offersClearAll(in: .photos()))
    s.clearQuery()
    s.filters.place = SearchPlace(city: "x")
    #expect(s.offersClearAll(in: .photos()) && !s.offersClearAll(in: .place("Kyoto")))
    s.filters.toggle(SearchPerson(filterId: "a", name: "A"))
    s.filters.toggle(SearchPerson(filterId: "b", name: "B"))
    s.filters.toggle(SearchTag(id: "t", value: "t"))
    #expect(s.activeFilterCount(in: .photos()) == 4)
  }

  @Test func labels() {
    var f = SearchFilters()
    f.toggle(SearchTag(id: "1", value: "beach"))
    f.toggle(SearchTag(id: "2", value: "food"))
    f.text = SearchText(ocr: " menu ", fileName: " ", description: "dinner")
    f.camera = SearchCamera(make: "Sony", model: "A7")
    #expect(f.tagsLabel == "#beach #food" && f.textLabel == "“menu” “dinner”" && f.cameraLabel == "A7")
    f.camera = SearchCamera(make: "Sony")
    #expect(f.cameraLabel == "Sony" && SearchFilters().cameraLabel == "")
    #expect(
      SearchPlace(country: "c", state: "s", city: "x").label == "x" && SearchPlace(country: "c", state: "s").label == "s"
        && SearchPlace(country: "c").label == "c")
    #expect(
      SearchPerson(filterId: "", name: "  Anna  Maria B").firstName == "Anna"
        && SearchPerson(filterId: "", name: " ").firstName == "")
    var s = SearchState()
    let anna = SearchPerson(filterId: "a", name: "Anna"), ben = SearchPerson(filterId: "b", name: "Ben")
    s.filters.toggle(ben)
    s.filters.toggle(anna)
    #expect(s.chipPeople(fixed: anna) == [anna, ben] && s.chipPeople(fixed: nil) == [ben, anna])
  }

  @Test func theTotalSaysWhatItIsOf() {
    var s = SearchState()
    #expect(
      SearchTotal(s, isPending: false, results: nil, options: 5) == .all(5)
        && SearchTotal(s, isPending: false, results: 4, options: 5) == .all(4))
    s.submit("x")
    #expect(
      SearchTotal(s, isPending: false, results: 4, options: nil) == .matches(4)
        && SearchTotal(s, isPending: true, results: 4, options: 5) == .searching)
    #expect(SearchTotal(s, isPending: false, results: nil, options: nil) == .unknown)
    #expect(
      !s.canEditFileNameAndDescription && s.tagsMatchAll && SearchState().canEditFileNameAndDescription
        && !SearchState().tagsMatchAll)
  }

  // MARK: The filter sheet

  func sections(
    _ scope: SearchScope = .photos(), whole: SearchAvailability? = everything, now: SearchAvailability? = everything,
    prefs: SearchSheetPrefs = SearchSheetPrefs(), _ change: (inout SearchState) -> Void = { _ in }
  ) -> [String] {
    var state = SearchState()
    change(&state)
    return SearchSheet(state, in: scope, wholeScope: whole, current: now, prefs: prefs).rows
      .map { "\($0.section)" + ($0.isActive ? "+" : "") + ($0.isGreyed ? "-" : "") + ($0.isCollapsed ? "v" : "") }
  }

  @Test func sectionsHideForTheScopeAndGreyForTheFilters() {
    #expect(sections() == SearchSheetSection.allCases.map(\.rawValue))
    let none = SearchAvailability(
      hasAssets: false, hasPeople: false, hasTags: false, hasPlaces: false, hasCameras: false, hasRatings: false,
      hasImages: false,
      hasVideos: false, hasFavorites: false, hasAssetsInAlbum: false, hasAssetsNotInAlbum: false
    )
    #expect(sections(whole: none, now: none) == ["text", "dateRange", "archived"])
    #expect(
      sections(now: none) == [
        "favorites-", "mediaType-", "rating-", "camera-", "albums-", "text", "dateRange", "archived", "untagged",
      ])
    // Photos alone: in the whole scope there is nothing to tell apart, under filters videos stay a choice.
    let photos = Self.without { $0.hasVideos = false }
    #expect(!sections(whole: photos).contains("mediaType") && sections(now: photos).contains("mediaType"))
    #expect(
      !sections(whole: Self.without { $0.hasAssetsNotInAlbum = false }).contains("albums")
        && sections(now: Self.without { $0.hasAssetsInAlbum = false }).contains("albums-"))
    #expect(!sections(whole: Self.without { $0.hasTags = false }).contains("untagged"))
    #expect(!sections(.favorites).contains("favorites") && !sections(.videos).contains("mediaType"))
    #expect(
      !sections(.album(SearchStateTests.photo)).contains("albums")
        && !sections(.archive(owner: SearchStateTests.photo)).contains("archived"))
    let on = sections(whole: none, now: none) {
      $0.filters.favoritesOnly = true; $0.filters.minRating = 3; $0.filters.setUntagged(true)
    }
    #expect(on == ["favorites+", "rating+", "text", "dateRange", "archived", "untagged+"])
    let active = sections(whole: none, now: none) {
      $0.filters.mediaType = .image
      $0.filters.camera = SearchCamera(make: "m")
      $0.filters.album = .inAlbum
      $0.filters.text.ocr = "t"
      $0.filters.date = .custom(from: SearchStateTests.today, to: nil)
      $0.filters.archivedOnly = true
    }
    #expect(active == ["mediaType+", "camera+", "albums+", "text+", "dateRange+", "archived+"])
    #expect(sections(whole: nil, now: nil).count == 9)
  }

  @Test func everySectionHasItsOwnAvailability() {
    let changes: [(SearchSection, (inout SearchAvailability) -> Void)] = [
      (.people, { $0.hasPeople = false }), (.when, { $0.hasAssets = false }), (.places, { $0.hasPlaces = false }),
      (.tags, { $0.hasTags = false }),
      (.favorites, { $0.hasFavorites = false }), (.mediaType, { $0.hasImages = false }), (.rating, { $0.hasRatings = false }),
      (.camera, { $0.hasCameras = false }), (.albums, { $0.hasAssetsInAlbum = false }),
    ]
    for (section, change) in changes {
      let hidden = SearchSection.allCases.filter {
        SearchFilters().state(of: $0, in: .photos(), wholeScope: Self.without(change), current: nil) == .hidden
      }
      #expect(hidden == (section == .tags ? [.tags, .untagged] : [section]))
    }
    #expect(
      SearchFilters().state(
        of: .people, in: .photos(), wholeScope: Self.everything, current: Self.without { $0.hasPeople = false }) == .greyed)
  }

  @Test func sectionsFoldAndHideByHand() {
    var prefs = SearchSheetPrefs()
    prefs.toggleCollapsed(.camera)
    prefs.toggleCollapsed(.favorites)
    prefs.toggleHidden(.rating)
    prefs.toggleHidden(.text)
    let shown = sections(prefs: prefs) { $0.filters.text.ocr = "menu" }
    #expect(shown == ["favorites", "mediaType", "camerav", "albums", "text+", "dateRange", "archived", "untagged"])
    #expect(
      SearchSheet(SearchState(), in: .photos(), wholeScope: nil, current: nil, prefs: prefs).manageable
        == SearchSheetSection.allCases)
    prefs.toggleHidden(.rating)
    #expect(prefs.hiddenText == "text" && prefs.collapsedText == "camera,favorites")
    let read = SearchSheetPrefs(
      collapsed: "camera,favorites", hidden: ",gone,text", peopleSort: "name", placesSort: "nonsense", peopleType: "pets")
    #expect(
      read.collapsed == prefs.collapsed && read.hiddenText == "gone,text" && read.peopleSort == .name && read.placesSort == .count
        && read.peopleType == .pets)
    #expect(SearchSheetPrefs() == SearchSheetPrefs(collapsed: "", hidden: "", peopleSort: "", placesSort: "", peopleType: ""))
  }

  // MARK: Chip sheets

  func people(
    _ list: [SearchPersonOption]?, fixed: SearchPerson? = nil, recent: [String] = [],
    prefs: SearchSheetPrefs = SearchSheetPrefs(), typed: String = "",
    _ change: (inout SearchFilters) -> Void = { _ in }
  ) -> PeopleSheet {
    var filters = SearchFilters()
    change(&filters)
    return PeopleSheet(list, filters: filters, fixed: fixed, recentIds: recent, prefs: prefs, typed: typed)
  }

  @Test func peopleListTheOthersInTheChosenOrder() {
    let list = [Self.person("zoe", 9), Self.person("", 8), Self.person("Émile", 7), Self.person("Anna", 6)]
    #expect(people(list).matches.map(\.person.name) == ["zoe", "", "Émile", "Anna"])
    #expect(people(list, prefs: SearchSheetPrefs(peopleSort: "name")).matches.map(\.person.name) == ["Anna", "Émile", "zoe", ""])
    let found = people(list, typed: " EMI ") { $0.toggle(SearchPerson(filterId: "person:zoe", name: "zoe")) }
    #expect(found.matches.map(\.person.name) == ["Émile"] && found.selected.map(\.name) == ["zoe"])
    let fixed = SearchPerson(filterId: "person:Anna", name: "Anna")
    let page = people(list, fixed: fixed) { $0.toggle(fixed); $0.toggle(SearchPerson(filterId: "person:zoe", name: "zoe")) }
    #expect(page.fixed == fixed && page.selected.map(\.name) == ["zoe"] && page.matches.map(\.person.name) == ["", "Émile"])
    #expect(people(nil).matches == [] && !people(nil).showsType)
  }

  @Test func equalNamesStayInTheServersOrder() {
    let list = [
      Self.person("Ana", token: "1"), Self.person("ANÁ", token: "2"), Self.person("Aa", token: "3"), Self.person("", token: "4"),
      Self.person("", token: "5"),
    ]
    #expect(people(list, prefs: SearchSheetPrefs(peopleSort: "name")).matches.map(\.person.filterId) == ["3", "1", "2", "4", "5"])
  }

  @Test func recentAreThoseTheFiltersLeave() {
    let list = [Self.person("Anna", profile: "1"), Self.person("Ben", token: "space-person:2"), Self.person("Cleo", token: "3")]
    #expect(people(list, recent: ["3", "9", "2", "1"]).recent.map(\.person.name) == ["Cleo", "Ben", "Anna"])
    #expect(people(list, recent: ["1"], typed: "a").recent == [])
    #expect(people(list, recent: ["1", "3"]) { $0.toggle(list[0].person) }.recent.map(\.person.name) == ["Cleo"])
    #expect(people(list, recent: ["9", "9", "9", "9", "9", "9", "9", "1"]).recent == [])
    let ids = PeopleSheet.recentIds([("a", 1), ("b", nil), ("c", 5), ("d", 1)] + (0..<9).map { ("x\($0)", 2) })
    #expect(ids == ["c", "x0", "x1", "x2", "x3", "x4", "x5"])
    #expect(PeopleSheet.recentIds([("a", 1), ("b", nil), ("d", 1)] as [(String, Int?)]) == ["a", "d"])
  }

  @Test func peopleAndPetsApartOnlyWhereTheServerTells() {
    let mixed = [Self.person("Anna", pet: false), Self.person("Rex", pet: true), Self.person("New")]
    func named(_ type: String, _ list: [SearchPersonOption]) -> [String] {
      people(list, prefs: SearchSheetPrefs(peopleType: type)).matches.map(\.person.name)
    }
    #expect(named("all", mixed).count == 3 && named("people", mixed) == ["Anna", "New"] && named("pets", mixed) == ["Rex"])
    #expect(people(mixed).showsType)
    let onlyPeople = [Self.person("Anna", pet: false)]
    #expect(!people(onlyPeople).showsType && people(onlyPeople, prefs: SearchSheetPrefs(peopleType: "pets")).showsType)
    #expect(named("pets", [Self.person("Anna")]) == ["Anna"])
    #expect(!people([Self.person("Anna")], prefs: SearchSheetPrefs(peopleType: "pets")).showsType)
  }

  static let countries = [
    SearchCountry("Spain", count: 9, cities: [SearchNamedCount("Madrid", count: 5), SearchNamedCount("Ávila", count: 4)]),
    SearchCountry("France", count: 8, cities: nil),
    SearchCountry("Japan", count: 7, cities: [SearchNamedCount("Kyoto", count: 7)]),
  ]

  func places(_ typed: String = "", place: SearchPlace? = nil, open: Set<String> = [], sort: SearchSheetPrefs.ListSort = .count)
    -> [String]
  {
    PlacesSheet(Self.countries, place: place, open: open, sort: sort, typed: typed).rows.map { row in
      row.country.name + (row.isSelected ? "*" : "") + (row.canOpen ? "" : "!")
        + (row.isOpen ? "(" + row.cities.map(\.name).joined(separator: " ") + ")" : "")
    }
  }

  @Test func placesFoldAndOpenAtWhatIsTyped() {
    #expect(places() == ["Spain", "France!", "Japan"])
    #expect(places(open: ["Spain"]) == ["Spain(Madrid Ávila)", "France!", "Japan"])
    #expect(places(open: ["Spain"], sort: .name) == ["France!", "Japan", "Spain(Ávila Madrid)"])
    #expect(places("avi") == ["Spain(Ávila)"] && places("spa", open: ["Spain"]) == ["Spain(Madrid Ávila)"] && places("x") == [])
    #expect(places("a", sort: .count) == ["Spain(Madrid Ávila)", "France!", "Japan"])
    #expect(
      places(place: SearchPlace(country: "Japan")) == ["Spain", "France!", "Japan*"]
        && places(place: SearchPlace(country: "Japan", city: "Kyoto")) == ["Spain", "France!", "Japan"])
    #expect(
      PlacesSheet.initiallyOpen(SearchPlace(country: "Japan", city: "Kyoto")) == ["Japan"]
        && PlacesSheet.initiallyOpen(SearchPlace(country: "Japan")) == [])
    let kyoto = SearchPlace(country: "Japan", city: "Kyoto")
    #expect(PlacesSheet.toggled(kyoto, kyoto) == nil && PlacesSheet.toggled(kyoto, SearchPlace(country: "Japan")) == kyoto)
    #expect(PlacesSheet.toggled(SearchPlace(country: "Japan"), kyoto) == SearchPlace(country: "Japan"))
  }

  @Test func yearsAddUpTheirMonths() {
    let years = WhenSheet([
      SearchMonth(year: 2023, month: 2, count: 3), SearchMonth(year: 2024, month: 6, count: 2),
      SearchMonth(year: 2023, month: 5, count: 0),
    ]).years
    #expect(years == [.init(year: 2024, count: 2, months: [6]), .init(year: 2023, count: 3, months: [2])])
    #expect(
      WhenSheet.initiallyOpen(.month(year: 2023, month: 2)) == 2023 && WhenSheet.initiallyOpen(.year(2024)) == 2024
        && WhenSheet.initiallyOpen(.decade(2020)) == nil)
    #expect(WhenSheet.toggled(.year(2024), .year(2024)) == nil && WhenSheet.toggled(.year(2024), .quick(.today)) == .year(2024))
  }

  @Test func tagsCamerasAndStars() {
    let tags = [SearchTagOption(SearchTag(id: "1", value: "Beach")), SearchTagOption(SearchTag(id: "2", value: "food"))]
    var f = SearchFilters()
    #expect(tagChoices(tags, filters: f, typed: "BEA ").map(\.tag.id) == ["1"])
    f.toggle(tags[0].tag)
    #expect(tagChoices(tags, filters: f, typed: "").map(\.tag.id) == ["2"] && tagChoices(nil, filters: f, typed: "") == [])

    let makes = (1...7).map { SearchCameraMake("m\($0)") }
    #expect(CameraSection(makes, chosen: nil, showsAll: false).makes.map(\.name) == ["m1", "m2", "m3", "m4", "m5"])
    #expect(
      CameraSection(makes, chosen: SearchCamera(make: "m7"), showsAll: false).makes.map(\.name) == [
        "m1", "m2", "m3", "m4", "m5", "m7",
      ])
    #expect(
      CameraSection(makes, chosen: nil, showsAll: true).makes.count == 7
        && CameraSection(makes, chosen: nil, showsAll: false).more == 2)
    let gone = CameraSection([], chosen: SearchCamera(make: "Sony", model: "A7"), showsAll: false)
    #expect(gone.makes == [SearchCameraMake("Sony", models: [SearchNamedCount("A7")])] && gone.more == 0)
    #expect(
      CameraSection(nil, chosen: SearchCamera(make: "Sony"), showsAll: false).makes == [SearchCameraMake("Sony", models: [])])
    let a7 = SearchCamera(make: "Sony", model: "A7")
    #expect(
      CameraSection.toggled(a7, a7) == nil && CameraSection.toggled(SearchCamera(make: "Sony"), a7) == SearchCamera(make: "Sony"))
    #expect(toggledRating(3, 3) == nil && toggledRating(3, 4) == 3 && toggledRating(1, nil) == 1)
  }
}
