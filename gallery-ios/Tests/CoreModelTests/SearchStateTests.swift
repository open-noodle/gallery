import Foundation
import Testing
@testable import CoreModel

/// search_state_rules_test.dart and the rules of search_scope.dart the recorded requests do not decide.
struct SearchStateTests {
  static let today = CalendarDay(year: 2026, month: 10, day: 23)
  static let berlin = TimeZone(identifier: "Europe/Berlin")!
  static let clock = SearchClock(today: today, zone: berlin)
  static let newest = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, favoritesAcrossSpaces: true, archiveAcrossSpaces: true)
  static let older = SearchServer(isGallery: true, hasOptions: false, localTakenRange: false)
  static let photo = RemoteId(high: 1, low: 2)
  static func id(_ n: UInt64) -> RemoteId { RemoteId(high: 3, low: n) }

  static func params(
    _ scope: SearchScope = .photos(), on server: SearchServer = newest, _ change: (inout SearchState) -> Void = { _ in }
  ) -> SearchParams {
    var state = SearchState()
    change(&state)
    return SearchParams(scope, state, on: server, clock: clock)
  }

  // MARK: Query and sort

  /// Given a search with a text or a similar photo restored or recalled on a server with smart search off, then the query is
  /// dropped and the filters stay, so nothing asks for what the server refuses (400 "Smart search is not enabled"); with
  /// smart search on, it stays as it was.
  @Test func aQueryTheServerCannotRunIsDropped() {
    var text = SearchState()
    text.filters.favoritesOnly = true
    text.submit("dogs")
    #expect(text.fitted(to: Self.newest, in: .photos()).query == .none && text.fitted(to: Self.newest, in: .photos()).filters.favoritesOnly)
    #expect(text.fitted(to: Self.newest, in: .photos()).sort == .newest, "no relevance without a query")
    var similar = SearchState()
    similar.setReference(Self.photo)
    #expect(similar.fitted(to: Self.newest, in: .photos()).query == .none)
    let smart = SearchServer(isGallery: true, hasOptions: true, localTakenRange: true, features: ["smartSearch"])
    #expect(text.fitted(to: smart, in: .photos()) == text && similar.fitted(to: smart, in: .photos()) == similar)
    var plain = SearchState()
    plain.filters.favoritesOnly = true
    #expect(plain.fitted(to: Self.newest, in: .photos()) == plain)
  }

  @Test func aNewTextStartsAtRelevanceAndKeepsTheSortUntilItChanges() {
    var s = SearchState()
    s.setSort(.oldest)
    #expect(s.submit(" beach ") && s.query == .text("beach") && s.sort == .relevance)
    s.setSort(.newest)
    #expect(s.submit("beach") && s.sort == .newest)
    #expect(s.submit("sunset") && s.sort == .relevance)
  }

  @Test(arguments: ["", "   ", "@anna", "#beach", " @", "#"]) func whatIsNoPlainTextRunsNothing(typed: String) {
    var s = SearchState()
    s.submit("beach")
    s.setSort(.newest)
    let before = s
    #expect(!s.submit(typed) && s == before)
  }

  @Test func relevanceNeedsAQuery() {
    var s = SearchState()
    s.setSort(.relevance)
    #expect(s.sort == .newest && s.sorts == [.newest, .oldest])
    s.submit("beach")
    #expect(s.sorts == [.newest, .oldest, .relevance])
    s.setSort(.oldest)
    s.clearQuery()
    #expect(s.sort == .oldest && s.query == .none)
    s.submit("beach")
    s.clearQuery()
    #expect(s.sort == .newest)
  }

  @Test func aReferencePhotoBringsPhotosOnlyAndTakesItAlong() {
    var s = SearchState()
    s.filters.mediaType = .video
    s.submit("beach")
    s.setSort(.newest)
    s.setReference(Self.photo)
    #expect(s.query == .similar(Self.photo) && s.filters.mediaType == .image && s.sort == .relevance)
    s.clearQuery()
    #expect(s.isEmpty && s.sort == .newest)
    // A text query in its place keeps it, and so does a video filter chosen since.
    s.setReference(Self.photo)
    s.submit("beach")
    #expect(s.query == .text("beach") && s.filters.mediaType == .image)
    s.clearQuery()
    #expect(s.filters.mediaType == .image)
    s.setReference(Self.photo)
    s.filters.mediaType = .video
    s.clearQuery()
    #expect(s.filters.mediaType == .video)
  }

  // MARK: Filters

  @Test func tagsAndUntaggedExcludeEachOther() {
    var s = SearchState()
    let beach = SearchTag(id: "t1", value: "beach")
    s.filters.setUntagged(true)
    s.filters.toggle(beach)
    #expect(!s.filters.untagged && s.filters.tags == [beach])
    s.filters.setUntagged(true)
    #expect(s.filters.untagged && s.filters.tags.isEmpty)
    s.filters.toggle(beach)
    s.filters.setUntagged(false)
    #expect(s.filters.tags == [beach])
    s.filters.toggle(SearchTag(id: "t1", value: "renamed"))
    #expect(s.isEmpty)
  }

  @Test func aPersonIsItsTokenWhateverTheName() {
    var s = SearchState()
    s.filters.toggle(SearchPerson(filterId: "person:a", name: "Anna"))
    s.filters.toggle(SearchPerson(filterId: "space-person:a", name: "Anna"))
    #expect(s.filters.people.count == 2)
    s.filters.toggle(SearchPerson(filterId: "person:a", name: "Anna B"))
    #expect(s.filters.people.map(\.filterId) == ["space-person:a"])
    s.filters.clearPeople()
    #expect(s.isEmpty)
  }

  @Test func clearAllKeepsNothing() {
    var s = SearchState()
    s.submit("beach")
    s.filters.favoritesOnly = true
    s = SearchState()
    #expect(s.isEmpty && s.sort == .newest)
  }

  @Test func eachFilterAloneMakesTheStateNotEmpty() {
    let changes: [(inout SearchFilters) -> Void] = [
      { $0.toggle(SearchPerson(filterId: "p", name: "")) }, { $0.toggle(SearchTag(id: "t", value: "")) },
      { $0.setUntagged(true) },
      { $0.place = SearchPlace(city: "c") }, { $0.camera = SearchCamera(make: "m") }, { $0.minRating = 1 },
      { $0.mediaType = .video },
      { $0.favoritesOnly = true }, { $0.album = .inAlbum }, { $0.archivedOnly = true }, { $0.text.ocr = "o" },
      { $0.date = .year(1) },
    ]
    for change in changes {
      var s = SearchState()
      change(&s.filters)
      #expect(!s.isEmpty)
      s.filters = SearchFilters()
      #expect(s.isEmpty)
    }
  }

  @Test func aPickedSuggestionIsAddedNeverTakenAway() {
    var s = SearchState()
    let anna = SearchSuggestion.person(SearchPersonOption(SearchPerson(filterId: "person:a", name: "Anna")))
    s.pick(anna)
    s.pick(anna)
    #expect(s.filters.people.count == 1)
    let tag = SearchSuggestion.tag(SearchTagOption(SearchTag(id: "t", value: "beach")))
    s.pick(tag)
    s.pick(tag)
    #expect(s.filters.tags.count == 1)
    var page = SearchState()
    page.pick(anna, fixed: SearchPerson(filterId: "person:a", name: "Anna"))
    #expect(page.isEmpty)
    s.pick(.place(SearchPlace(country: "Japan"), count: 3))
    s.pick(.date(.decade(2020), count: 4))
    s.pick(.smartSearch("beach"))
    #expect(s.filters.place?.country == "Japan" && s.filters.date == .decade(2020) && s.query == .text("beach"))
  }

  // MARK: Dates

  @Test func periodsAreWholeDays() {
    func days(_ d: SearchDate) -> [String?] { let r = d.days(today: Self.today); return [r.first?.iso, r.last?.iso] }
    #expect(days(.year(2024)) == ["2024-01-01", "2024-12-31"])
    #expect(days(.month(year: 2024, month: 2)) == ["2024-02-01", "2024-02-29"])
    #expect(days(.month(year: 2024, month: 12)) == ["2024-12-01", "2024-12-31"])
    #expect(days(.decade(2020)) == ["2020-01-01", "2029-12-31"])
    #expect(days(.quick(.today)) == ["2026-10-23", "2026-10-23"])
    #expect(days(.quick(.thisWeek)) == ["2026-10-19", "2026-10-23"])
    #expect(days(.quick(.thisMonth)) == ["2026-10-01", "2026-10-23"])
    #expect(days(.quick(.thisYear)) == ["2026-01-01", "2026-10-23"])
    let monday = CalendarDay(year: 2026, month: 3, day: 2), sunday = CalendarDay(year: 2026, month: 3, day: 1)
    #expect(SearchDate.quick(.thisWeek).days(today: monday).first == monday)
    #expect(SearchDate.quick(.thisWeek).days(today: sunday).first?.iso == "2026-02-23")
  }

  @Test func aRangeEndOnTheWrongSideMovesAlong() {
    let a = CalendarDay(year: 2024, month: 2, day: 1), b = CalendarDay(year: 2024, month: 3, day: 1),
      c = CalendarDay(year: 2024, month: 4, day: 1)
    #expect(SearchDate.custom(nil, from: b) == .custom(from: b, to: nil))
    #expect(SearchDate.custom(.year(2020), to: b) == .custom(from: nil, to: b))
    #expect(SearchDate.custom(.custom(from: a, to: c), from: b) == .custom(from: b, to: c))
    #expect(SearchDate.custom(.custom(from: a, to: b), from: c) == .custom(from: c, to: c))
    #expect(SearchDate.custom(.custom(from: c, to: nil), to: b) == .custom(from: b, to: b))
    #expect(SearchDate.custom(.custom(from: a, to: c), to: b) == .custom(from: a, to: b))
  }

  @Test func aServerReadsDatesItsOwnWay() {
    let june: (inout SearchState) -> Void = { $0.filters.date = .month(year: 2024, month: 6) }
    let wall = Self.params(.photos(), june)
    #expect(wall.takenAfter == "2024-06-01T00:00:00.000Z" && wall.takenBefore == "2024-07-01T00:00:00.000Z")
    let instants = Self.params(on: Self.older, june)
    #expect(instants.takenAfter == "2024-05-31T22:00:00.000Z" && instants.takenBefore == "2024-06-30T21:59:59.999Z")
    let winter = Self.params(on: Self.older) { $0.filters.date = .year(2024) }
    #expect(winter.takenAfter == "2023-12-31T23:00:00.000Z" && winter.takenBefore == "2024-12-31T22:59:59.999Z")
    let west = SearchDays(first: CalendarDay(year: 1969, month: 1, day: 1), last: nil)
      .taken(localTakenRange: false, zone: TimeZone(identifier: "America/New_York")!)
    #expect(west.after == "1969-01-01T05:00:00.000Z" && west.before == nil)
  }

  @Test(arguments: [true, false]) func anOpenEndSendsNothing(localTakenRange: Bool) {
    let server = SearchServer(isGallery: true, hasOptions: true, localTakenRange: localTakenRange),
      day = CalendarDay(year: 2024, month: 6, day: 5)
    let since = Self.params(on: server) { $0.filters.date = .custom(from: day, to: nil) }
    #expect(
      since.takenAfter == (localTakenRange ? "2024-06-05T00:00:00.000Z" : "2024-06-04T22:00:00.000Z") && since.takenBefore == nil)
    let until = Self.params(on: server) { $0.filters.date = .custom(from: nil, to: day) }
    #expect(
      until.takenBefore == (localTakenRange ? "2024-06-06T00:00:00.000Z" : "2024-06-05T21:59:59.999Z") && until.takenAfter == nil)
  }

  // MARK: Favorites (specs/2026-12-05-shared-favorites-design.md)

  @Test func favoritesAreEverythingOnesOwnOrAlsoThoseMembersShare() {
    var f = SearchFilters()
    #expect(f.favorites == .all && !f.favoritesOnly && f.isEmpty)
    f.favorites = .shared
    #expect(f.favoritesOnly && f.sharedFavorites && f.favorites == .shared)
    f.favorites = .mine
    #expect(f.favoritesOnly && !f.sharedFavorites && f.favorites == .mine)
    f.favorites = .shared
    f.favoritesOnly = false
    #expect(f.isEmpty, "nothing is left of it")
  }

  /// They are on the timeline, archived photos are not: of the two, the one chosen last holds.
  @Test func sharedFavoritesAndArchivedOnlyDoNotGoTogether() {
    var f = SearchFilters()
    f.archivedOnly = true
    f.favorites = .shared
    #expect(!f.archivedOnly && f.favorites == .shared)
    f.archivedOnly = true
    #expect(f.archivedOnly && f.favorites == .mine)
    f.favorites = .mine
    #expect(f.archivedOnly, "one's own can be archived")
  }

  /// Sent in Photos and in a space, with the space; nowhere else, whatever the filters say, and never to a stock server.
  @Test func onlyPhotosAndASpaceAskForSharedFavorites() {
    let shared: (inout SearchState) -> Void = { $0.filters.favorites = .shared }
    let photos = Self.params(.photos(), shared), space = Self.params(.space(Self.id(2)), shared)
    #expect(photos.isFavorite == true && photos.withSharedFavorites == true && photos.withSharedSpaces == true)
    #expect(space.isFavorite == true && space.withSharedFavorites == true && space.spaceId == "\(Self.id(2))")
    let others: [SearchScope] = [
      .album(Self.id(1)), .spaceAlbum(Self.id(1)), .favorites, .videos, .archive(owner: Self.id(4)), .place("Kyoto"), .person(Self.id(5)),
      .spacePerson(space: Self.id(2), person: Self.id(6)), .recentlyAdded(owner: Self.id(4)), .recentlyTaken(owner: Self.id(4)),
    ]
    for scope in others {
      let p = Self.params(scope, shared)
      #expect(!scope.offersSharedFavorites && p.withSharedFavorites == nil && p.isFavorite == true, "\(scope)")
    }
    for scope in [SearchScope.photos(), .space(Self.id(2))] {
      #expect(Self.params(scope) { $0.filters.favorites = .mine }.withSharedFavorites == nil, "\(scope)")
      #expect(Self.params(scope, on: SearchServer(isGallery: false, hasOptions: false, localTakenRange: false), shared).upstreamOnly().withSharedFavorites == nil, "stock, \(scope)")
    }
    let query = Self.params { $0.filters.favorites = .shared; $0.submit("beach") }
    #expect(query.withSharedFavorites == true && query.query == "beach")
  }

  /// A search recalled or restored where the page has no such choice is the viewer's own.
  @Test func aRecalledSearchIsFittedToThePage() {
    var s = SearchState()
    s.filters.favorites = .shared
    s.filters.minRating = 3
    for scope in [SearchScope.photos(), .space(Self.id(2))] { #expect(s.fitted(to: Self.newest, in: scope) == s, "\(scope)") }
    let album = s.fitted(to: Self.newest, in: .album(Self.id(1)))
    #expect(album.filters.favorites == .mine && album.filters.minRating == 3)
  }

  @Test func sharedFavoritesAreStoredOnlyWhileOnAndAnOlderAppReadsThemAsItsOwn() throws {
    func text(_ f: SearchFilters) throws -> String { String(decoding: try JSONEncoder().encode(f), as: UTF8.self) }
    func read(_ json: String) throws -> SearchFilters { try JSONDecoder().decode(SearchFilters.self, from: Data(json.utf8)) }
    var f = SearchFilters()
    f.favorites = .shared
    #expect(try read(text(f)) == f)
    #expect(try text(f).contains(#""favoritesOnly":true"#), "what an older app reads")
    f.favorites = .mine
    #expect(try !text(f).contains("sharedFavorites"))
    #expect(try read(#"{"sharedFavorites":true}"#).isEmpty, "never without favorites")
    #expect(try read(#"{"favoritesOnly":true,"sharedFavorites":true,"archivedOnly":true}"#).favorites == .mine)
    #expect(try read(#"{"favoritesOnly":true,"sharedFavorites":"yes"}"#).favorites == .mine)
  }

  // MARK: Scopes

  @Test func whatAScopeFixesNoFilterChanges() {
    let all: (inout SearchState) -> Void = {
      $0.filters.place = SearchPlace(country: "Japan", state: "Kansai", city: "Osaka")
      $0.filters.favoritesOnly = true
      $0.filters.mediaType = .image
      $0.filters.album = .notInAlbum
      $0.filters.archivedOnly = true
    }
    let place = Self.params(.place("Kyoto"), all)
    #expect(place.city == "Kyoto" && place.country == nil && place.state == nil)
    #expect(Self.params(.videos, all).type == .video)
    for album in [SearchScope.album(Self.id(1)), .spaceAlbum(Self.id(1))] {
      let p = Self.params(album, all)
      #expect(p.isNotInAlbum == nil && p.isInAlbum == nil && p.albumId == "\(Self.id(1))")
    }
    let archive = Self.params(.archive(owner: Self.id(4)), all)
    #expect(archive.visibility == .archive && archive.ownerId == "\(Self.id(4))")
    let off = Self.params(.favorites) { $0.filters.mediaType = .video }
    #expect(off.isFavorite == true && off.type == .video)
    let photos = Self.params(.photos(), all)
    #expect(
      photos.city == "Osaka" && photos.state == "Kansai" && photos.country == "Japan" && photos.isNotInAlbum == true
        && photos.type == .image)
  }

  @Test func archivedOnlyLeavesTheTimelineBehind() {
    let p = Self.params(.photos(.spaces)) { $0.filters.archivedOnly = true }
    var want = SearchParams()
    want.visibility = .archive
    #expect(p == want)
    let favorites = Self.params(.favorites) { $0.filters.archivedOnly = true }
    want.isFavorite = true
    #expect(favorites == want)
  }

  @Test func theLibraryViewNarrowsBrowsingOnly() {
    #expect(Self.params(.photos(.personal)).libraryView == .personal && Self.params(.photos(.spaces)).libraryView == .spaces)
    #expect(Self.params(.photos(.both)).libraryView == nil)
    #expect(Self.params(.photos(.personal)) { $0.submit("beach") }.libraryView == nil)
  }

  @Test func aQueryNamesNoPartners() {
    for scope in [SearchScope.photos(), .place("Kyoto"), .videos, .favorites] {
      #expect(Self.params(scope).withPartners == true)
      let p = Self.params(scope) { $0.submit("beach") }
      #expect(p.withPartners == nil && p.withSharedSpaces == true && p.query == "beach" && p.queryAssetId == nil)
    }
    let similar = Self.params { $0.setReference(Self.photo) }
    #expect(similar.query == nil && similar.queryAssetId == "\(Self.photo)")
  }

  @Test func aQueryDropsWhatSmartSearchCannotFilter() {
    let text: (inout SearchState) -> Void = {
      $0.filters.text = SearchText(ocr: " menu ", fileName: " IMG", description: "dinner ")
    }
    let browse = Self.params(.photos(), text)
    #expect(browse.ocr == "menu" && browse.originalFileName == "IMG" && browse.description == "dinner")
    let query = Self.params { text(&$0); $0.submit("beach") }
    #expect(query.ocr == "menu" && query.originalFileName == nil && query.description == nil)
    let blank = Self.params { $0.filters.text = SearchText(ocr: "  ", fileName: "", description: "\n") }
    #expect(blank == Self.params())
  }

  @Test func theScopesPersonLeadsAndIsNamedOnce() {
    let pia = SearchPerson(filterId: "\(Self.id(5))", name: "Pia"), quinn = SearchPerson(filterId: "\(Self.id(6))", name: "Quinn")
    let page = Self.params(.spacePerson(space: Self.id(7), person: Self.id(5))) {
      $0.filters.toggle(quinn); $0.filters.toggle(pia)
    }
    #expect(page.spacePersonIds == [pia.filterId, quinn.filterId] && page.personIds == nil && page.spaceId == "\(Self.id(7))")
    let person = Self.params(.person(Self.id(5))) { $0.filters.toggle(quinn) }
    #expect(person.personIds == [pia.filterId, quinn.filterId] && person.withSharedSpaces == nil)
    #expect(Self.params(.space(Self.id(7))) { $0.filters.toggle(pia) }.spacePersonIds == [pia.filterId])
    #expect(SearchScope.spacePerson(space: Self.id(7), person: Self.id(5)).fixedPerson(named: "Pia")
        == SearchPerson(
          filterId: pia.filterId, name: "Pia",
          profile: PersonProfile(id: pia.filterId, kind: .spacePerson, space: "\(Self.id(7))")))
    #expect(SearchScope.person(Self.id(5)).fixedPerson(named: nil)?.profile == PersonProfile(id: pia.filterId, kind: .person))
    #expect(SearchScope.photos().fixedPerson(named: "x") == nil)
  }

  // MARK: Plans

  @Test func whereResultsComeFrom() {
    func plan(_ server: SearchServer, _ change: (inout SearchState) -> Void = { _ in }) -> SearchPlan {
      var state = SearchState()
      change(&state)
      return SearchPlan(.photos(), state, on: server, clock: Self.clock)
    }
    #expect(plan(Self.newest).source == .timeline && plan(Self.newest) { $0.submit("x") }.source == .smart)
    #expect(
      plan(Self.newest) { $0.filters.setUntagged(true) }.source == .metadata
        && !plan(Self.newest) { $0.filters.setUntagged(true) }.asksForTotal)
    #expect(plan(Self.newest) { $0.filters.setUntagged(true); $0.submit("x") }.source == .smart)
    #expect(plan(Self.newest).options == .dimensions && plan(Self.older).options == .suggestions && plan(.stock).options == .none)
    #expect(plan(.stock).source == .metadata && plan(.stock).asksForTotal)
    let query = plan(.stock) { $0.submit("x") }
    #expect(query.source == .smart && !query.asksForTotal)
    #expect(SearchPlan(.recentlyAdded(owner: Self.photo), SearchState(), on: Self.newest, clock: Self.clock).isByUploadDate)
    #expect(!SearchPlan(.recentlyTaken(owner: Self.photo), SearchState(), on: Self.newest, clock: Self.clock).isByUploadDate)
    // Only a Gallery server's word counts for what only Gallery has.
    let liar = SearchServer(isGallery: false, hasOptions: true, localTakenRange: true, favoritesAcrossSpaces: true)
    #expect(!liar.hasOptions && !liar.favoritesAcrossSpaces && liar.localTakenRange)
  }

  @Test func stockImmichGetsOnlyItsOwnParameters() {
    var p = SearchParams()
    p.personIds = ["a", "person:b", "space-person:c"]
    p.spacePersonIds = ["sp"]
    p.tagIds = ["t"]
    p.untagged = true
    p.country = "co"
    p.state = "st"
    p.city = "ci"
    p.make = "ma"
    p.model = "mo"
    p.minRating = 4
    p.type = .video
    p.isFavorite = true
    p.isInAlbum = true
    p.isNotInAlbum = false
    p.visibility = .archive
    p.ocr = "oc"
    p.description = "de"
    p.originalFileName = "fi"
    p.takenAfter = "af"
    p.takenBefore = "be"
    p.ownerId = "ow"
    p.albumId = "al"
    p.spaceId = "sp"
    p.withSharedSpaces = true
    p.withPartners = true
    p.libraryView = .spaces
    p.query = "qu"
    p.queryAssetId = "qa"
    var want = p
    want.personIds = ["a"]
    want.spacePersonIds = nil
    want.isInAlbum = nil
    want.ownerId = nil
    want.spaceId = nil
    want.withSharedSpaces = nil
    want.withPartners = nil
    want.libraryView = nil
    #expect(p.upstreamOnly() == want)
    let state = SearchState()
    #expect(
      SearchPlan(.photos(.spaces), state, on: .stock, clock: Self.clock).params
        == Self.params(.photos(.spaces), on: .stock).upstreamOnly())
  }

  /// A tag's page asks as the web's does: any of its ids, the spaces' photos, and the viewer's own archived ones.
  @Test func aTagIsAskedForByEveryIdItHasAndNoFilterReplacesIt() {
    let page = SearchScope.tag("Trips", ids: [Self.id(8), Self.id(9)])
    let more: (inout SearchState) -> Void = { $0.filters.toggle(SearchTag(id: "other", value: "Other")) }
    let p = Self.params(page, more)
    #expect(p.tagIds == ["\(Self.id(8))", "\(Self.id(9))"] && p.withSharedSpaces == true && p.visibility == nil && p.withPartners == nil)
    #expect(!Self.params(page) { $0.filters.setUntagged(true) }.untagged)
    #expect(Self.params(page) { $0.submit("beach") }.tagIds == ["\(Self.id(8))"], "a text search wants every tag it is given")
    #expect(Self.params(page, on: Self.older).visibility == .timeline, "refused without one there")
    let stock = SearchPlan(page, SearchState(), on: .stock, clock: Self.clock).params
    #expect(stock.tagIds == p.tagIds && stock.withSharedSpaces == nil)
  }

  /// The combinations recorded as rejected are ones no scope, filter or server of ours makes.
  @Test func noScopeSaysWhatServersReject() {
    let scopes: [SearchScope] = [
      .photos(), .photos(.personal), .photos(.spaces), .album(Self.id(1)), .spaceAlbum(Self.id(2)), .space(Self.id(3)),
      .person(Self.id(4)),
      .spacePerson(space: Self.id(5), person: Self.id(6)), .place("Kyoto"), .tag("Trips", ids: [Self.id(8), Self.id(9)]), .favorites, .archive(owner: Self.id(7)),
      .videos, .recentlyAdded(owner: Self.id(8)), .recentlyTaken(owner: Self.id(9)),
    ]
    let changes: [(inout SearchState) -> Void] = [
      { _ in }, { $0.submit("beach") }, { $0.setReference(Self.photo) }, { $0.filters.archivedOnly = true },
      { $0.filters.favoritesOnly = true },
      { $0.filters.archivedOnly = true; $0.submit("beach") }, { $0.filters.toggle(SearchPerson(filterId: "x", name: "X")) },
    ]
    for scope in scopes { for change in changes { for server in [Self.newest, Self.older, .stock] {
      var state = SearchState()
      change(&state)
          let p = SearchPlan(scope, state, on: server, clock: Self.clock).params,
            shared = p.withSharedSpaces == true || p.withPartners == true
      #expect(!(shared && (p.spaceId != nil || p.albumId != nil)), "\(scope)")
          #expect(
            !shared || p.visibility == .timeline || (p.visibility == nil && p.isFavorite == true && server.favoritesAcrossSpaces)
              || (p.visibility == nil && p.withPartners == nil && server.archiveAcrossSpaces),
            "\(scope)")
      #expect(p.spacePersonIds == nil || p.spaceId != nil, "\(scope)")
    } } }
  }
}
