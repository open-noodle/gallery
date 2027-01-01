import Foundation

// Where a search looks and what it asks the server for. A scope is fixed by its screen and never a removable chip.
//
// - Shared spaces, partners and visibility belong to the scope. A server rejects a space or an album together with shared
//   spaces, and shared spaces or partners without a visibility, unless the request is for favorites on a server that says so.
// - An album is asked for by its id alone, in a space too.
// - Space people are bare ids of their own kind. A personal person is a bare id without shared spaces, which would widen it
//   to every face of that identity.

/// Which photos the Photos tab shows: everything, what is in no space, or what came through spaces.
public enum LibraryView: String, CaseIterable, Sendable { case both, personal, spaces }

/// What a screen may fix: the key of `fixedSections`. Each widget of the catalogue names its own (`SearchWidget.section`).
public enum SearchSection: String, CaseIterable, Sendable {
  case people, when, places, tags, favorites, mediaType, rating, camera, albums, text, archived, untagged
}

public enum SearchScope: Hashable, Sendable {
  /// My photos, my timeline partners' and the spaces shown in the timeline.
  case photos(LibraryView = .both)
  case album(RemoteId)
  /// The album only, never its space too. Archived photos linked into it stay in, as its page shows them.
  case spaceAlbum(RemoteId)
  case space(RemoteId)
  case person(RemoteId)
  case spacePerson(space: RemoteId, person: RemoteId)
  /// A city, within Photos.
  case place(String)
  /// A tag and those under it, with its id at each person who has the path, the viewer's own first.
  case tag(String, ids: [RemoteId])
  case favorites
  case archive(owner: RemoteId)
  case videos
  case recentlyAdded(owner: RemoteId)
  case recentlyTaken(owner: RemoteId)

  public var fixedSections: Set<SearchSection> {
    switch self {
    case .album, .spaceAlbum: [.albums]
    case .place: [.places]
    case .tag: [.tags, .untagged]
    case .favorites: [.favorites]
    case .archive: [.archived]
    case .videos: [.mediaType]
    case .photos, .space, .person, .spacePerson, .recentlyAdded, .recentlyTaken: []
    }
  }

  /// Favorites members share are offered in Photos and in a space, as on the web.
  public var offersSharedFavorites: Bool {
    switch self {
    case .photos, .space: true
    default: false
    }
  }

  func leavesOpen(_ section: SearchSection) -> Bool { !fixedSections.contains(section) }

  /// Selected people go out as space people.
  var usesSpacePeople: Bool {
    switch self {
    case .space, .spacePerson: true
    default: false
    }
  }

  /// A person page's person: always selected, not removable. Its value is the one the options carry for that person.
  public func fixedPerson(named name: String?) -> SearchPerson? {
    switch self {
    case let .person(id):
      SearchPerson(filterId: "\(id)", name: name ?? "", profile: PersonProfile(id: "\(id)", kind: .person))
    case let .spacePerson(space, id):
      SearchPerson(
        filterId: "\(id)", name: name ?? "", profile: PersonProfile(id: "\(id)", kind: .spacePerson, space: "\(space)"))
    default: nil
    }
  }

  /// Recently added is browsed by when photos were uploaded.
  public var isByUploadDate: Bool { if case .recentlyAdded = self { true } else { false } }

  /// The scope's own part of a request.
  func params(isQuery: Bool, on server: SearchServer) -> SearchParams {
    var p = SearchParams()
    func sharedTimeline() {
      p.visibility = .timeline
      p.withSharedSpaces = true
      // Smart search always searches timeline partners and takes no word for it.
      p.withPartners = isQuery ? nil : true
    }
    switch self {
    case let .photos(view):
      sharedTimeline()
      // A text or similar-photo search spans every photo.
      p.libraryView = isQuery || view == .both ? nil : view
    case let .album(id), let .spaceAlbum(id): p.albumId = "\(id)"
    case let .space(id): p.spaceId = "\(id)"
    case let .person(id): p.personIds = ["\(id)"]
    case let .spacePerson(space, person):
      p.spaceId = "\(space)"
      p.spacePersonIds = ["\(person)"]
    case let .place(city):
      sharedTimeline()
      p.city = city
    case let .tag(_, ids):
      // What the page shows, as on the web: my photos, archived ones too, and those of the spaces in my timeline. Browsing
      // finds any of the ids; a text search would want all of them on one photo, so it takes my own.
      p.tagIds = (isQuery ? Array(ids.prefix(1)) : ids).map(\.description)
      p.withSharedSpaces = true
      if !server.archiveAcrossSpaces { p.visibility = .timeline }
    case .favorites:
      // What the page shows: my favorites, in the archive too, and those of mine that partners and spaces share. An older
      // server rejects the latter without a visibility, so it gets my own only.
      p.isFavorite = true
      if server.favoritesAcrossSpaces {
        p.withSharedSpaces = true
        p.withPartners = isQuery ? nil : true
      }
    case let .archive(owner):
      p.visibility = .archive
      p.ownerId = "\(owner)"
    case .videos:
      sharedTimeline()
      p.type = .video
    case let .recentlyAdded(owner): p.ownerId = "\(owner)"
    case let .recentlyTaken(owner):
      p.visibility = .timeline
      p.ownerId = "\(owner)"
    }
    return p
  }
}

public enum SearchVisibility: String, Sendable { case timeline, archive }

/// Scope and filters of one request, in no endpoint's own words. A nil field is never sent.
public struct SearchParams: Hashable, Sendable {
  public var personIds: [String]?
  public var spacePersonIds: [String]?
  public var tagIds: [String]?
  /// Assets without tags, which only a body can say.
  public var untagged = false
  public var country: String?
  public var state: String?
  public var city: String?
  public var make: String?
  public var model: String?
  public var minRating: Int?
  public var type: SearchMediaType?
  public var isFavorite: Bool?
  /// With `isFavorite`: also those members share with the viewer, in the one space where `spaceId` says so.
  public var withSharedFavorites: Bool?
  public var isInAlbum: Bool?
  public var isNotInAlbum: Bool?
  public var visibility: SearchVisibility?
  public var ocr: String?
  public var description: String?
  public var originalFileName: String?
  /// As this server reads them.
  public var takenAfter: String?
  public var takenBefore: String?
  public var ownerId: String?
  public var albumId: String?
  public var spaceId: String?
  public var withSharedSpaces: Bool?
  public var withPartners: Bool?
  public var libraryView: LibraryView?
  public var query: String?
  public var queryAssetId: String?

  public init() {}

  /// Parameters stock Immich knows. It would drop the others in silence, and a filter that narrows nothing is worse than none.
  func upstreamOnly() -> SearchParams {
    var p = self
    p.personIds = personIds.map { $0.filter { !$0.utf8.contains(0x3A) } }
    p.spacePersonIds = nil
    p.isInAlbum = nil
    p.ownerId = nil
    p.spaceId = nil
    p.withSharedSpaces = nil
    p.withSharedFavorites = nil
    p.withPartners = nil
    p.libraryView = nil
    return p
  }
}

/// What a server can do for search.
public struct SearchServer: Hashable, Sendable {
  /// Not stock Immich, which has no options and no fork filters on the timeline.
  public let isGallery: Bool
  /// `POST /search/options`. An older Gallery server has suggestion lists instead.
  public let hasOptions: Bool
  /// Taken dates are wall-clock days with an end that is left out.
  public let localTakenRange: Bool
  /// Favorites may include partners and spaces.
  public let favoritesAcrossSpaces: Bool
  /// Shared spaces may be asked for without a visibility, which brings the viewer's own archived photos: after 6.0.0.
  public let archiveAcrossSpaces: Bool
  /// The names of the features the server says it has, as `/server/features` names them, so that a widget's gate
  /// (`SearchWidget.requires`) adds no field here.
  public let features: Set<String>

  public init(
    isGallery: Bool, hasOptions: Bool, localTakenRange: Bool, favoritesAcrossSpaces: Bool = false,
    archiveAcrossSpaces: Bool = false, features: Set<String> = []
  ) {
    self.isGallery = isGallery
    self.hasOptions = isGallery && hasOptions
    self.localTakenRange = localTakenRange
    self.favoritesAcrossSpaces = isGallery && favoritesAcrossSpaces
    self.archiveAcrossSpaces = isGallery && archiveAcrossSpaces
    self.features = features
  }

  public static let stock = SearchServer(isGallery: false, hasOptions: false, localTakenRange: false)

  /// `/search/smart`, which text and similar-photo searches read. A server that has it off answers 400 to both.
  public var hasSmartSearch: Bool { features.contains("smartSearch") }
}

extension SearchState {
  /// What this server can run of it: without smart search, a text or similar-photo query is dropped and its filters stay, so
  /// that a search restored, recalled or flowing in never asks for what the server refuses.
  /// And what `scope` offers of it: favorites members share are the viewer's own where the page has no such choice.
  public func fitted(to server: SearchServer, in scope: SearchScope) -> SearchState {
    var fitted = self
    if isQueryMode, !server.hasSmartSearch { fitted.clearQuery() }
    if !scope.offersSharedFavorites, filters.favorites == .shared { fitted.filters.favorites = .mine }
    return fitted
  }
}

/// Today, and the zone it is today in.
public struct SearchClock: Hashable, Sendable {
  public let today: CalendarDay
  public let zone: TimeZone
  public init(today: CalendarDay, zone: TimeZone) {
    self.today = today
    self.zone = zone
  }

  public init(now: Date, zone: TimeZone) { self.init(today: CalendarDay(now, in: zone), zone: zone) }
}

extension SearchParams {
  /// A filter the scope fixes is ignored: the scope always wins.
  public init(_ scope: SearchScope, _ state: SearchState, on server: SearchServer, clock: SearchClock) {
    let filters = state.filters, isQuery = state.isQueryMode
    self = scope.params(isQuery: isQuery, on: server)
    let mine = (scope.usesSpacePeople ? spacePersonIds : personIds) ?? []
    let people = mine + filters.people.map(\.filterId).filter { !mine.contains($0) }
    if !people.isEmpty { if scope.usesSpacePeople { spacePersonIds = people } else { personIds = people } }
    if scope.leavesOpen(.tags) {
      tagIds = filters.tags.isEmpty ? nil : filters.tags.map(\.id)
      untagged = filters.untagged
    }
    if scope.leavesOpen(.places) {
      country = filters.place?.country
      self.state = filters.place?.state
      city = filters.place?.city
    }
    make = filters.camera?.make
    model = filters.camera?.model
    minRating = filters.minRating
    if scope.leavesOpen(.mediaType), filters.mediaType != .all { type = filters.mediaType }
    if scope.leavesOpen(.favorites), filters.favoritesOnly {
      isFavorite = true
      if scope.offersSharedFavorites, filters.sharedFavorites { withSharedFavorites = true }
    }
    if scope.leavesOpen(.albums) {
      isInAlbum = filters.album == .inAlbum ? true : nil
      isNotInAlbum = filters.album == .notInAlbum ? true : nil
    }
    ocr = nonBlank(filters.text.ocr)
    // Smart search filters by neither, so the options drop them too: the counts must describe the results beside them.
    description = isQuery ? nil : nonBlank(filters.text.description)
    originalFileName = isQuery ? nil : nonBlank(filters.text.fileName)
    if let days = filters.date?.days(today: clock.today) {
      (takenAfter, takenBefore) = days.taken(localTakenRange: server.localTakenRange, zone: clock.zone)
    }
    switch state.query {
    case .none: break
    case let .text(text): query = text
    case let .similar(id): queryAssetId = "\(id)"
    }
    if filters.archivedOnly {
      // Shared spaces, the favorites shared in them, partners and the library view exist only on the timeline.
      visibility = .archive
      withSharedSpaces = nil
      withSharedFavorites = nil
      withPartners = nil
      libraryView = nil
    }
  }
}

extension SearchDays {
  /// A server with `localTakenRange` compares wall-clock time and leaves the end out: midnight of the first day and of the
  /// day after the last. Any other compares instants and includes the end: this device's start of the first day and last
  /// millisecond of the last.
  func taken(localTakenRange: Bool, zone: TimeZone) -> (after: String?, before: String?) {
    if localTakenRange { return (first.map { "\($0.iso)T00:00:00.000Z" }, last.map { "\($0.adding(1).iso)T00:00:00.000Z" }) }
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = zone
    func wire(_ day: CalendarDay, _ h: Int, _ m: Int, _ s: Int, _ ms: Int) -> String? {
      let parts = DateComponents(year: day.year, month: day.month, day: day.day, hour: h, minute: m, second: s)
      guard let date = calendar.date(from: parts) else { return nil }
      let seconds = Int(date.timeIntervalSince1970.rounded()), of = ((seconds % 86_400) + 86_400) % 86_400
      let utc = CalendarDay(number: (seconds - of) / 86_400)
      let clock = [of / 3600, of / 60 % 60, of % 60].map { CalendarDay.pad($0, 2) }.joined(separator: ":")
      return "\(utc.iso)T\(clock).\(CalendarDay.pad(ms, 3))Z"
    }
    return (first.flatMap { wire($0, 0, 0, 0, 0) }, last.flatMap { wire($0, 23, 59, 59, 999) })
  }
}

// MARK: Which requests a state takes

public enum SearchSource: Hashable, Sendable {
  /// Month buckets, then each month as the grid reaches it. The total is their sum.
  case timeline
  /// Pages of smart search.
  case smart
  /// Pages of metadata search: untagged, which the timeline cannot say, and everything on stock Immich.
  case metadata
}

public struct SearchPlan: Hashable, Sendable {
  public enum Options: Hashable, Sendable {
    /// Availability, then every list on its own.
    case dimensions
    /// An older server's lists without counts, then the months from the timeline and each country's cities.
    case suggestions
    case none
  }

  public let params: SearchParams
  public let sort: SearchSort
  public let isByUploadDate: Bool
  public let source: SearchSource
  public let options: Options
  /// Stock Immich has no options to take a total from, so it is asked for.
  public let asksForTotal: Bool

  public init(_ scope: SearchScope, _ state: SearchState, on server: SearchServer, clock: SearchClock) {
    let params = SearchParams(scope, state, on: server, clock: clock)
    self.params = server.isGallery ? params : params.upstreamOnly()
    sort = state.sort
    isByUploadDate = scope.isByUploadDate
    source = state.isQueryMode ? .smart : !server.isGallery || params.untagged ? .metadata : .timeline
    options = !server.isGallery ? .none : server.hasOptions ? .dimensions : .suggestions
    asksForTotal = source == .metadata && !server.isGallery
  }
}

/// Saved with the open search.
extension SearchScope: Codable {}
