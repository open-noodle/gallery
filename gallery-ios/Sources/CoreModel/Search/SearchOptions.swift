// What the chips, sheets and suggestions read: the narrowed options of one scope and filter state. From
// `POST /search/options` with counts, or from an older Gallery server's suggestion lists, where every count is nil.

/// The lists a server is asked for one by one, after availability.
public enum SearchDimension: String, CaseIterable, Sendable {
  case total, time, people, tags, places, cameras, ratings, mediaTypes
}

/// Whether a list has anything at all for the scope, whatever its own filter says.
public struct SearchAvailability: Hashable, Sendable {
  public var hasAssets: Bool
  public var hasPeople: Bool
  public var hasTags: Bool
  public var hasPlaces: Bool
  public var hasCameras: Bool
  public var hasRatings: Bool
  public var hasImages: Bool
  public var hasVideos: Bool
  public var hasFavorites: Bool
  public var hasAssetsInAlbum: Bool
  public var hasAssetsNotInAlbum: Bool
  /// Whether a favourite another member shares with a space matches; false from a server that does not say.
  public var hasSharedFavorites: Bool
  /// False from a server that does not say.
  public var hasUnidentifiedPeople: Bool

  public init(
    hasAssets: Bool, hasPeople: Bool, hasTags: Bool, hasPlaces: Bool, hasCameras: Bool, hasRatings: Bool, hasImages: Bool,
    hasVideos: Bool, hasFavorites: Bool, hasAssetsInAlbum: Bool, hasAssetsNotInAlbum: Bool, hasSharedFavorites: Bool = false,
    hasUnidentifiedPeople: Bool = false
  ) {
    self.hasAssets = hasAssets
    self.hasPeople = hasPeople
    self.hasTags = hasTags
    self.hasPlaces = hasPlaces
    self.hasCameras = hasCameras
    self.hasRatings = hasRatings
    self.hasImages = hasImages
    self.hasVideos = hasVideos
    self.hasFavorites = hasFavorites
    self.hasAssetsInAlbum = hasAssetsInAlbum
    self.hasAssetsNotInAlbum = hasAssetsNotInAlbum
    self.hasSharedFavorites = hasSharedFavorites
    self.hasUnidentifiedPeople = hasUnidentifiedPeople
  }
}

public struct SearchPersonOption: Hashable, Sendable {
  public let person: SearchPerson
  public let count: Int?
  public let isSelected: Bool
  /// Nil from a server that does not say.
  public let isPet: Bool?
  public init(_ person: SearchPerson, count: Int? = nil, isSelected: Bool = false, isPet: Bool? = nil) {
    self.person = person
    self.count = count
    self.isSelected = isSelected
    self.isPet = isPet
  }
}

public struct SearchTagOption: Hashable, Sendable {
  public let tag: SearchTag
  public let count: Int?
  public let isSelected: Bool
  public init(_ tag: SearchTag, count: Int? = nil, isSelected: Bool = false) {
    self.tag = tag
    self.count = count
    self.isSelected = isSelected
  }
}

/// A name with its count: a city, a camera model, a media type.
public struct SearchNamedCount: Hashable, Sendable {
  public let name: String
  public let count: Int?
  public init(_ name: String, count: Int? = nil) {
    self.name = name
    self.count = count
  }
}

public struct SearchCountry: Hashable, Sendable {
  public let name: String
  public let count: Int?
  /// Nil while an older server's cities of this country are on their way.
  public var cities: [SearchNamedCount]?
  public init(_ name: String, count: Int? = nil, cities: [SearchNamedCount]? = nil) {
    self.name = name
    self.count = count
    self.cities = cities
  }
}

public struct SearchCameraMake: Hashable, Sendable {
  public let name: String
  public let count: Int?
  /// Nil from an older server, which lists makes only.
  public let models: [SearchNamedCount]?
  public init(_ name: String, count: Int? = nil, models: [SearchNamedCount]? = nil) {
    self.name = name
    self.count = count
    self.models = models
  }
}

public struct SearchRating: Hashable, Sendable {
  public let stars: Int
  public let count: Int?
  public init(_ stars: Int, count: Int? = nil) {
    self.stars = stars
    self.count = count
  }
}

/// A month of local taken time.
public struct SearchMonth: Hashable, Sendable {
  public let year: Int
  public let month: Int
  public let count: Int
  public init(year: Int, month: Int, count: Int) {
    self.year = year
    self.month = month
    self.count = count
  }

  /// From a timeline bucket's key, `2024-06-01` or longer. Nil for anything else.
  public init?(bucket: String, count: Int) {
    let parts = bucket.split(separator: "T").first?.split(separator: "-").map { Int($0) } ?? []
    guard parts.count == 3, let year = parts[0], let month = parts[1], (1...12).contains(month) else { return nil }
    self.init(year: year, month: month, count: count)
  }
}

/// One answer's worth: only what was asked for is there.
public struct SearchOptionsPart: Hashable, Sendable {
  public var stale = false
  public var availability: SearchAvailability?
  public var total: Int?
  public var months: [SearchMonth]?
  public var people: [SearchPersonOption]?
  public var hasUnnamedPeople: Bool?
  public var tags: [SearchTagOption]?
  public var countries: [SearchCountry]?
  public var cameras: [SearchCameraMake]?
  public var ratings: [SearchRating]?
  public var mediaTypes: [SearchNamedCount]?
  public init() {}
}

/// The options of one search state, filled in as answers arrive. A nil list is on its way unless it failed; an empty one is
/// empty.
public struct SearchOptions: Hashable, Sendable {
  /// False on stock Immich: no options at all.
  public private(set) var facetsSupported = true
  /// False on an older Gallery server.
  public private(set) var hasCounts = true
  public private(set) var lists = SearchOptionsPart()
  /// What failed this round: all of it when availability did, as nothing else was asked then.
  public private(set) var failed: Set<SearchDimension> = []
  public private(set) var hasError = false

  public init(hasCounts: Bool = true) { self.hasCounts = hasCounts }

  public static let unsupported: SearchOptions = {
    var options = SearchOptions(hasCounts: false)
    options.facetsSupported = false
    return options
  }()

  /// Some part came from the server's cache, older than the library. Shown as it is and asked for again.
  public var isStale: Bool { lists.stale }
  public var availability: SearchAvailability? { lists.availability }

  public mutating func merge(_ part: SearchOptionsPart) {
    lists.stale = lists.stale || part.stale
    lists.availability = part.availability ?? lists.availability
    lists.total = part.total ?? lists.total
    lists.months = part.months ?? lists.months
    // People and tags are narrowed by their own filter too: once one is chosen, the others it has no photo with stay, as
    // having nothing, so they are greyed rather than gone and the user can still switch (#910).
    lists.people = part.people.map { Self.keeping($0, lists.people, id: \.person.filterId) {
      SearchPersonOption($0.person, count: 0, isPet: $0.isPet)
    } } ?? lists.people
    lists.hasUnnamedPeople = part.hasUnnamedPeople ?? lists.hasUnnamedPeople
    lists.tags = part.tags.map { Self.keeping($0, lists.tags, id: \.tag.id) { SearchTagOption($0.tag, count: 0) } } ?? lists.tags
    lists.countries = part.countries ?? lists.countries
    lists.cameras = part.cameras ?? lists.cameras
    lists.ratings = part.ratings ?? lists.ratings
    lists.mediaTypes = part.mediaTypes ?? lists.mediaTypes
  }

  /// `new`, then what `old` had and `new` lacks, as having nothing.
  private static func keeping<T, ID: Hashable>(_ new: [T], _ old: [T]?, id: (T) -> ID, empty: (T) -> T) -> [T] {
    guard let old else { return new }
    let ids = Set(new.map(id))
    return new + old.filter { !ids.contains(id($0)) }.map(empty)
  }

  /// A new round: the lists stay until replaced, so options never vanish while one is picked; the stale mark and the error go.
  public mutating func restart(hasCounts: Bool) {
    facetsSupported = true
    self.hasCounts = hasCounts
    lists.stale = false
    hasError = false
    failed = []
  }

  /// An older server's cities, which come after its countries.
  public mutating func setCities(_ cities: [SearchNamedCount], of country: String) {
    guard let at = lists.countries?.firstIndex(where: { $0.name == country }) else { return }
    lists.countries?[at].cities = cities
  }

  /// A failed request: its lists stay as they were.
  public mutating func fail(_ dimensions: some Sequence<SearchDimension> = SearchDimension.allCases) {
    hasError = true
    failed.formUnion(dimensions)
  }

  private func isLoaded(_ dimension: SearchDimension) -> Bool {
    switch dimension {
    case .total: lists.total != nil
    case .time: lists.months != nil
    case .people: lists.people != nil
    case .tags: lists.tags != nil
    case .places: lists.countries != nil
    case .cameras: lists.cameras != nil
    case .ratings: lists.ratings != nil
    case .mediaTypes: lists.mediaTypes != nil
    }
  }

  /// Placeholder shapes belong there.
  public func isPending(_ dimension: SearchDimension) -> Bool {
    facetsSupported && !isLoaded(dimension) && !failed.contains(dimension)
  }

  /// An error with Retry belongs there.
  public func hasFailed(_ dimension: SearchDimension) -> Bool { !isLoaded(dimension) && failed.contains(dimension) }
}

/// How long until options that came stale are asked for again: 2 s, then twice the last, up to 30.
public func staleRetryWait(attempt: Int) -> Duration { .seconds(min(30, 2 << min(max(attempt, 0), 10))) }

/// Whether the whole scope has anything to filter by (#910 of the Flutter app). Remembered from the last unfiltered answer,
/// because once a filter is on the options only tell about what is left.
public struct SearchScopeAvailability: Hashable, Sendable {
  public private(set) var value: SearchAvailability?
  /// Then it is asked for again, without the filters.
  public private(set) var isStale = false
  public init() {}

  public mutating func remember(_ options: SearchOptions, for state: SearchState) {
    guard state.isEmpty, let availability = options.availability else { return }
    value = availability
    isStale = options.isStale
  }

  /// The answer to an unfiltered request made while a filter was on.
  public mutating func refresh(_ part: SearchOptionsPart) {
    value = part.availability ?? value
    isStale = part.stale
  }
}
