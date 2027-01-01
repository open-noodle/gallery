import CoreHTTP
import CoreModel
import Foundation

/// One page of smart or metadata search. Its rows are whole assets, unlike a timeline bucket's.
public struct SearchPage: Sendable {
  public let assets: [DTO.AssetResponseDto]
  public let next: Int?
}

/// Every server call search makes, in the server's words. Holds no state. Recorded traffic in
/// `mobile/test/fixtures/search_contract` says what each of them sends.
public struct SearchCalls: Sendable {
  public static let pageSize = 100
  private let search: SearchAPI
  private let timeline: TimelineAPI
  private let server: ServerAPI
  let assets: AssetsAPI

  public init(_ caller: ApiCaller) {
    assets = AssetsAPI(caller)
    search = SearchAPI(caller)
    timeline = TimelineAPI(caller)
    server = ServerAPI(caller)
  }

  /// Read each time search opens: it may be another server, or an upgraded one, since.
  public func capabilities() async throws -> SearchServer {
    let version = try await server.getServerVersion()
    var read: FeaturesRead?
    do {
      read = try await server.caller.fetch(ApiRequest(method: "GET", path: ["server", "features"]))
    } catch AppError.bug(is UndecodableAnswer) {
      // Not even an object: nothing is known of it.
    }
    // Stock Immich's features lack keys ours require: the version decides then, and of its features only smart search, which
    // every server says, is read.
    let features = read?.ours
    let declared = features?.syncRequestTypes
    let isGallery = declared.map { $0.contains(DTO.SyncRequestType.sharedSpacesV1.rawValue) }
      ?? ((version.major, version.minor, version.patch) > (5, 0, 0))
    return SearchServer(
      isGallery: isGallery, hasOptions: features?.searchOptions == true, localTakenRange: features?.localTakenRange == true,
      favoritesAcrossSpaces: features?.searchFavoritesAcrossSpaces == true,
      features: features.map(Self.declared) ?? (read?.any.smartSearch == true ? ["smartSearch"] : [])
    )
  }

  /// One answer read in two forms: ours, which stock Immich's does not fit, and the one every server's fits.
  private struct FeaturesRead: Decodable {
    let ours: DTO.ServerFeaturesDto?
    let any: ServerFeatures

    init(from decoder: any Decoder) throws {
      ours = try? DTO.ServerFeaturesDto(from: decoder)
      any = try ServerFeatures(from: decoder)
    }
  }

  /// The features that are on, by their names in the answer: a widget's server gate is one of them.
  static func declared(_ features: DTO.ServerFeaturesDto) -> Set<String> {
    Set(Mirror(reflecting: features).children.compactMap { child in
      // An optional that is set casts as its value.
      guard let name = child.label, child.value as? Bool == true else { return nil }
      return name
    })
  }

  // MARK: Options

  /// None asks for availability only.
  public func options(_ p: SearchParams, _ dimensions: Set<SearchDimension> = []) async throws -> SearchOptionsPart {
    let asked = dimensions.isEmpty
      ? [.availability]
      : SearchDimension.allCases.filter(dimensions.contains).map { DTO.SearchOptionsDimension(rawValue: $0.rawValue) }
    return SearchOptionsPart(try await search.getSearchOptions(body: Self.optionsBody(p, asked)))
  }

  static func optionsBody(_ p: SearchParams, _ dimensions: [DTO.SearchOptionsDimension]) -> DTO.SearchOptionsRequestDto {
    var body = DTO.SearchOptionsRequestDto()
    body.fill(p)
    body.description = p.description
    body.originalFileName = p.originalFileName
    body.withPartners = p.withPartners
    body.libraryView = DTO.LibraryView(p.libraryView)
    body.query = p.query
    body.queryAssetId = p.queryAssetId
    body.hasUnidentifiedPeople = p.hasUnidentifiedPeople
    body.dimensions = dimensions
    return body
  }

  /// An older Gallery server: no counts, no cities, no months, and no visibility, text or partners to narrow by.
  public func suggestions(_ p: SearchParams) async throws -> SearchOptionsPart {
    let lists = try await search.getFilterSuggestions(
      albumId: p.albumId, city: p.city, country: p.country, isFavorite: p.isFavorite, isInAlbum: p.isInAlbum,
      isNotInAlbum: p.isNotInAlbum, make: p.make, mediaType: DTO.AssetTypeEnum(p.type), model: p.model, ownerId: p.ownerId,
      personIds: p.personIds ?? p.spacePersonIds, rating: p.minRating, spaceId: p.spaceId, state: p.state, tagIds: p.tagIds,
      takenAfter: p.takenAfter, takenBefore: p.takenBefore, withSharedSpaces: p.withSharedSpaces
    )
    return SearchOptionsPart(lists, inSpace: p.spaceId != nil)
  }

  public func cities(_ p: SearchParams, of country: String) async throws -> [SearchNamedCount] {
    try await search.getSearchSuggestions(
      type: .city, albumId: p.albumId, country: country, isFavorite: p.isFavorite, isInAlbum: p.isInAlbum,
      isNotInAlbum: p.isNotInAlbum, make: p.make, mediaType: DTO.AssetTypeEnum(p.type), model: p.model, ownerId: p.ownerId,
      personIds: p.personIds ?? p.spacePersonIds, rating: p.minRating, spaceId: p.spaceId, tagIds: p.tagIds,
      takenAfter: p.takenAfter, takenBefore: p.takenBefore, withSharedSpaces: p.withSharedSpaces
    ).map { SearchNamedCount($0) }
  }

  // MARK: Results

  /// The month buckets, newest first unless sorted oldest first.
  public func buckets(_ p: SearchParams, sort: SearchSort, byUploadDate: Bool) async throws -> [DTO.TimeBucketsResponseDto] {
    try await timeline.getTimeBuckets(
      albumId: p.albumId, city: p.city, country: p.country, description: p.description,
      hasUnidentifiedPeople: p.hasUnidentifiedPeople, isFavorite: p.isFavorite, isInAlbum: p.isInAlbum, isNotInAlbum: p.isNotInAlbum, libraryView: DTO.LibraryView(p.libraryView), make: p.make,
      model: p.model,
      ocr: p.ocr, order: sort == .oldest ? .asc : nil, orderBy: byUploadDate ? .createdAt : nil,
      originalFileName: p.originalFileName,
      ownerId: p.ownerId, personIds: p.personIds, rating: p.minRating, spaceId: p.spaceId, spacePersonIds: p.spacePersonIds,
      state: p.state, tagIds: p.tagIds, takenAfter: p.takenAfter, takenBefore: p.takenBefore, type: DTO.AssetTypeEnum(p.type),
      visibility: DTO.AssetVisibility(p.visibility), withPartners: p.withPartners, withSharedFavorites: p.withSharedFavorites, withSharedSpaces: p.withSharedSpaces
    )
  }

  /// One month, with the parameters its buckets were asked with.
  public func bucket(
    _ p: SearchParams, _ timeBucket: String, sort: SearchSort, byUploadDate: Bool
  ) async throws -> DTO.TimeBucketAssetResponseDto {
    try await timeline.getTimeBucket(
      timeBucket: timeBucket, albumId: p.albumId, city: p.city, country: p.country, description: p.description,
      hasUnidentifiedPeople: p.hasUnidentifiedPeople, isFavorite: p.isFavorite, isInAlbum: p.isInAlbum, isNotInAlbum: p.isNotInAlbum, libraryView: DTO.LibraryView(p.libraryView),
      make: p.make, model: p.model, ocr: p.ocr, order: sort == .oldest ? .asc : nil, orderBy: byUploadDate ? .createdAt : nil,
      originalFileName: p.originalFileName, ownerId: p.ownerId, personIds: p.personIds, rating: p.minRating, spaceId: p.spaceId,
      spacePersonIds: p.spacePersonIds, state: p.state, tagIds: p.tagIds, takenAfter: p.takenAfter, takenBefore: p.takenBefore,
      type: DTO.AssetTypeEnum(p.type), visibility: DTO.AssetVisibility(p.visibility), withPartners: p.withPartners,
      withSharedFavorites: p.withSharedFavorites, withSharedSpaces: p.withSharedSpaces
    )
  }

  /// Relevance sends no order.
  public func smart(_ p: SearchParams, page: Int, sort: SearchSort) async throws -> SearchPage {
    SearchPage(try await search.searchSmart(body: Self.smartBody(p, page: page, sort: sort)))
  }

  static func smartBody(_ p: SearchParams, page: Int?, sort: SearchSort) -> DTO.SmartSearchDto {
    var body = DTO.SmartSearchDto()
    body.fill(p)
    body.query = p.query
    body.queryAssetId = p.queryAssetId
    body.hasUnidentifiedPeople = p.hasUnidentifiedPeople
    body.order = DTO.AssetOrder(sort)
    body.page = page
    body.size = Self.pageSize
    return body
  }

  public func metadata(_ p: SearchParams, page: Int, sort: SearchSort) async throws -> SearchPage {
    var body = DTO.MetadataSearchDto()
    body.fill(p)
    body.hasUnidentifiedPeople = p.hasUnidentifiedPeople
    body.description = p.description
    body.originalFileName = p.originalFileName
    body.libraryView = DTO.LibraryView(p.libraryView)
    body.order = DTO.AssetOrder(sort) ?? .desc
    body.page = page
    body.size = Self.pageSize
    return SearchPage(try await search.searchAssets(body: body))
  }

  /// The exact total of a metadata search, for a server without options. It cannot narrow by file name.
  public func total(_ p: SearchParams) async throws -> Int {
    var body = DTO.StatisticsSearchDto()
    body.fill(p)
    body.description = p.description
    body.libraryView = DTO.LibraryView(p.libraryView)
    return try await search.searchAssetStatistics(body: body).total
  }
}

extension SearchPage {
  init(_ answer: DTO.SearchResponseDto) {
    self.init(assets: answer.assets.items, next: answer.assets.nextPage.valueOrNil.flatMap { Int($0) })
  }
}

/// What every search body has in common, by the names the server gave.
private protocol SearchBody {
  var albumIds: [String]? { get set }
  var personIds: [String]? { get set }
  var spacePersonIds: [String]? { get set }
  var tagIds: Field<[String]> { get set }
  var country: Field<String> { get set }
  var state: Field<String> { get set }
  var city: Field<String> { get set }
  var make: Field<String> { get set }
  var model: Field<String> { get set }
  var rating: Field<Int> { get set }
  var type: DTO.AssetTypeEnum? { get set }
  var isFavorite: Bool? { get set }
  var isInAlbum: Bool? { get set }
  var isNotInAlbum: Bool? { get set }
  var visibility: DTO.AssetVisibility? { get set }
  var ocr: String? { get set }
  var takenAfter: String? { get set }
  var takenBefore: String? { get set }
  var ownerId: String? { get set }
  var spaceId: String? { get set }
  var withSharedFavorites: Bool? { get set }
  var withSharedSpaces: Bool? { get set }
}

extension DTO.SearchOptionsRequestDto: SearchBody {}
extension DTO.SmartSearchDto: SearchBody {}
extension DTO.MetadataSearchDto: SearchBody {}
extension DTO.StatisticsSearchDto: SearchBody {}

extension SearchBody {
  /// An empty list stays off the wire; `tagIds: null` is a filter of its own.
  fileprivate mutating func fill(_ p: SearchParams) {
    func list(_ ids: [String]?) -> [String]? { ids?.isEmpty == true ? nil : ids }
    func field<T>(_ value: T?) -> Field<T> { value.map { .value($0) } ?? .absent }
    albumIds = p.albumId.map { [$0] }
    personIds = list(p.personIds)
    spacePersonIds = list(p.spacePersonIds)
    tagIds = p.untagged ? .null : field(list(p.tagIds))
    country = field(p.country)
    state = field(p.state)
    city = field(p.city)
    make = field(p.make)
    model = field(p.model)
    rating = field(p.minRating)
    type = DTO.AssetTypeEnum(p.type)
    isFavorite = p.isFavorite
    isInAlbum = p.isInAlbum
    isNotInAlbum = p.isNotInAlbum
    visibility = DTO.AssetVisibility(p.visibility)
    ocr = p.ocr
    takenAfter = p.takenAfter
    takenBefore = p.takenBefore
    ownerId = p.ownerId
    spaceId = p.spaceId
    withSharedFavorites = p.withSharedFavorites
    withSharedSpaces = p.withSharedSpaces
  }
}

extension DTO.AssetTypeEnum {
  fileprivate init?(_ type: SearchMediaType?) {
    switch type {
    case .image: self = .image
    case .video: self = .video
    case .all, nil: return nil
    }
  }
}

extension DTO.AssetVisibility {
  fileprivate init?(_ visibility: SearchVisibility?) {
    switch visibility {
    case .timeline: self = .timeline
    case .archive: self = .archive
    case nil: return nil
    }
  }
}

extension DTO.LibraryView {
  fileprivate init?(_ view: LibraryView?) {
    switch view {
    case .personal: self = .personal
    case .spaces: self = .spaces
    case .both, nil: return nil
    }
  }
}

extension DTO.AssetOrder {
  fileprivate init?(_ sort: SearchSort) {
    switch sort {
    case .newest: self = .desc
    case .oldest: self = .asc
    case .relevance: return nil
    }
  }
}

extension PersonProfile {
  init(_ dto: DTO.ScopedPrimaryProfile) {
    self.init(id: dto.id, kind: dto.type == .spacePerson ? .spacePerson : .person, space: dto.spaceId)
  }
}

extension SearchOptionsPart {
  init(_ dto: DTO.SearchOptionsResponseDto) {
    self.init()
    stale = dto.stale == true
    availability = dto.availability.map {
      SearchAvailability(
        hasAssets: $0.hasAssets, hasPeople: $0.hasPeople, hasTags: $0.hasTags, hasPlaces: $0.hasPlaces, hasCameras: $0.hasCameras,
        hasRatings: $0.hasRatings, hasImages: $0.hasImages, hasVideos: $0.hasVideos, hasFavorites: $0.hasFavorites,
        hasAssetsInAlbum: $0.hasAssetsInAlbum, hasAssetsNotInAlbum: $0.hasAssetsNotInAlbum,
        hasSharedFavorites: $0.hasSharedFavorites ?? false,
        hasUnidentifiedPeople: $0.hasUnidentifiedPeople == true
      )
    }
    total = dto.total
    months = dto.timeBuckets?.compactMap { SearchMonth(bucket: $0.timeBucket, count: $0.count) }
    people = dto.people?.map {
      SearchPersonOption(
        SearchPerson(filterId: $0.filterId, name: $0.name, profile: $0.primaryProfile.map { PersonProfile($0) }),
        count: $0.count, isSelected: $0.isSelected, isPet: $0.isPet
      )
    }
    hasUnnamedPeople = dto.hasUnnamedPeople
    tags = dto.tags?.map { SearchTagOption(SearchTag(id: $0.id, value: $0.value), count: $0.count, isSelected: $0.isSelected) }
    countries = dto.countries?.map {
      SearchCountry($0.country, count: $0.count, cities: $0.cities.map { SearchNamedCount($0.city, count: $0.count) })
    }
    cameras = dto.cameraMakes?.map {
      SearchCameraMake($0.make, count: $0.count, models: $0.models.map { SearchNamedCount($0.model, count: $0.count) })
    }
    ratings = dto.ratings?.map { SearchRating($0.rating, count: $0.count) }
    mediaTypes = dto.mediaTypes?.map { SearchNamedCount($0.type.rawValue, count: $0.count) }
  }

  init(_ dto: DTO.FilterSuggestionsResponseDto, inSpace: Bool) {
    self.init()
    availability = SearchAvailability(
      hasAssets: true, hasPeople: !dto.people.isEmpty, hasTags: !dto.tags.isEmpty, hasPlaces: !dto.countries.isEmpty,
      hasCameras: !dto.cameraMakes.isEmpty, hasRatings: !dto.ratings.isEmpty,
      hasImages: dto.mediaTypes.contains(DTO.AssetTypeEnum.image.rawValue),
      hasVideos: dto.mediaTypes.contains(DTO.AssetTypeEnum.video.rawValue), hasFavorites: dto.hasFavorites,
      hasAssetsInAlbum: dto.hasAssetsInAlbum, hasAssetsNotInAlbum: dto.hasAssetsNotInAlbum,
      hasSharedFavorites: dto.hasSharedFavorites ?? false
    )
    people = dto.people.map { row in
      let profile = row.primaryProfile.map { PersonProfile($0) }
      // The row's own id is an identity, which no filter takes; in a space it is the space person's.
      let token = profile.map { inSpace ? $0.id : "\($0.kind == .spacePerson ? "space-person" : "person"):\($0.id)" }
      return SearchPersonOption(SearchPerson(filterId: token ?? row.id, name: row.name, profile: profile))
    }
    hasUnnamedPeople = dto.hasUnnamedPeople
    tags = dto.tags.map { SearchTagOption(SearchTag(id: $0.id, value: $0.value)) }
    countries = dto.countries.map { SearchCountry($0) }
    cameras = dto.cameraMakes.map { SearchCameraMake($0) }
    ratings = dto.ratings.map { SearchRating($0) }
    mediaTypes = dto.mediaTypes.map { SearchNamedCount($0) }
  }
}
