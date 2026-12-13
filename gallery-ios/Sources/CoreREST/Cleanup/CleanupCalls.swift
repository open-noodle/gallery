import CoreModel
import Foundation

/// Cleanup's server calls. Recorded traffic in `mobile/test/fixtures/cleanup_contract` says what each of them sends.
public struct CleanupCalls: CleanupServer {
  private let cleanup: CleanupAPI
  private let trashAPI: TrashAPI
  private let duplicatesAPI: DuplicatesAPI
  private let stacks: StacksAPI
  private let assets: AssetsAPI
  private let albums: AlbumsAPI
  private let zone: @Sendable () -> TimeZone

  public init(_ caller: ApiCaller, zone: @escaping @Sendable () -> TimeZone = { .autoupdatingCurrent }) {
    cleanup = CleanupAPI(caller)
    trashAPI = TrashAPI(caller)
    duplicatesAPI = DuplicatesAPI(caller)
    stacks = StacksAPI(caller)
    assets = AssetsAPI(caller)
    albums = AlbumsAPI(caller)
    self.zone = zone
  }

  // MARK: Days

  public func calendar() async throws -> CleanupCalendar {
    let calendar = try await cleanup.getCleanupCalendar(tz: zone().identifier)
    let days = calendar.days.map {
      CleanupDay(monthDay: $0.monthDay, assetCount: $0.assetCount, wasReviewed: $0.reviewedAt.valueOrNil != nil)
    }
    return CleanupCalendar(days: days, daysReviewed: calendar.daysReviewed, streak: calendar.streak)
  }

  public func years(_ monthDay: Int) async throws -> [CleanupYear] {
    try await cleanup.getCleanupRewindYears(monthDay: monthDay).years.map { CleanupYear(year: $0.year, count: $0.count) }
  }

  public func photos(_ monthDay: Int, year: Int) async throws -> [CleanupAsset] {
    try await cleanup.getCleanupRewindAssets(monthDay: monthDay, year: year).assets.map { CleanupAsset($0) }
  }

  // MARK: Queues

  public func page(_ queue: CleanupQueue, after cursor: String?, limit: Int, _ filters: CleanupFilters) async throws
    -> CleanupPage
  {
    let sent = Sent(filters)
    let page = try await cleanup.getCleanupQueue(
      queue: .init(rawValue: queue.rawValue), cursor: cursor, hideFaces: sent.hidesFaces, limit: limit, minSize: sent.minSize,
      reason: sent.reason, strictness: sent.strictness, type: sent.type
    )
    return CleanupPage(
      items: page.items.map { CleanupAsset($0) }, groups: page.groups.map { CleanupSeries($0) }, next: page.nextCursor.valueOrNil)
  }

  /// Without filters on the overview, with those of its pages on a queue's own screen.
  public func count(_ queue: CleanupQueue, _ filters: CleanupFilters? = nil) async throws -> CleanupCount {
    let sent = Sent(filters)
    let count = try await cleanup.getCleanupQueueCount(
      queue: .init(rawValue: queue.rawValue), hideFaces: sent.hidesFaces, minSize: sent.minSize, reason: sent.reason,
      strictness: sent.strictness, type: sent.type
    )
    return CleanupCount(count: count.count, bytes: count.bytes, analysedPercent: count.analysedPercent)
  }

  /// A card's picture: the first photo, unfiltered.
  public func cover(_ queue: CleanupQueue) async throws -> CleanupAsset? {
    try await cleanup.getCleanupQueue(queue: .init(rawValue: queue.rawValue), limit: 1).items.first.map { CleanupAsset($0) }
  }

  public func trash() async throws -> CleanupCount {
    let trash = try await cleanup.getCleanupTrash()
    return CleanupCount(count: trash.count, bytes: trash.bytes)
  }

  /// All filters a queue has, defaults included, and none for a queue without.
  private struct Sent {
    var hidesFaces: Bool?
    var reason: DTO.CleanupBlurReason?
    var strictness: DTO.CleanupStrictness?
    var type: DTO.CleanupAssetTypeFilter?
    var minSize: Int?

    init(_ filters: CleanupFilters?) {
      switch filters?.queue {
      case .blurry:
        hidesFaces = filters?.hidesFaces
        reason = filters.map { .init(rawValue: $0.reason.rawValue) }
        strictness = filters.map { .init(rawValue: $0.strictness.rawValue) }
      case .spaceHogs:
        type = filters.map { .init(rawValue: $0.type.rawValue) }
        minSize = filters?.minSize
      default: break
      }
    }
  }

  // MARK: Deciding

  public func commit(_ commit: CleanupCommit) async throws -> CleanupCommitted {
    let answer = try await cleanup.commitCleanup(body: DTO.CleanupCommitDto(
      queue: .init(rawValue: commit.queue.rawValue), completeMonthDay: commit.completeMonthDay, favoriteIds: commit.favorite,
      keepIds: commit.keep, trashIds: commit.trash
    ))
    return CleanupCommitted(
      trashed: answer.trashed, favorited: answer.favorited, kept: answer.kept,
      skipped: answer.skipped.map { CleanupSkipped(id: $0.id, reason: $0.reason.rawValue) }
    )
  }

  public func lookUp(_ ids: [String]) async throws -> (inSpaces: Set<String>, external: Set<String>) {
    var inSpaces: Set<String> = [], external: Set<String> = []
    for start in stride(from: 0, to: ids.count, by: CleanupLimits.maxIds) {
      let part = Array(ids[start..<min(start + CleanupLimits.maxIds, ids.count)])
      let found = try await cleanup.getCleanupAssetsInSpaces(body: DTO.CleanupInSpacesDto(assetIds: part))
      inSpaces.formUnion(found.assetIds)
      external.formUnion(found.externalAssetIds)
    }
    return (inSpaces, external)
  }

  public func duplicates() async throws -> [CleanupSeries] { try await duplicatesInFull().series }

  /// With every copy's whole asset, so their details need no further call.
  public func duplicatesInFull() async throws -> (series: [CleanupSeries], assets: [String: DTO.AssetResponseDto]) {
    let groups = try await duplicatesAPI.getAssetDuplicates()
    let assets = Dictionary(groups.flatMap(\.assets).map { ($0.id, $0) }) { first, _ in first }
    return (groups.map { CleanupSeries($0) }, assets)
  }

  public func resolve(_ groups: [CleanupResolve]) async throws -> Set<String> {
    let answers = try await duplicatesAPI.resolveDuplicates(body: DTO.DuplicateResolveDto(groups: groups.map {
      DTO.DuplicateResolveGroupDto(duplicateId: $0.group, keepAssetIds: $0.keep, trashAssetIds: $0.trash)
    }))
    return Set(answers.filter(\.success).map(\.id))
  }

  public func dismiss(_ group: String) async throws { try await duplicatesAPI.deleteDuplicate(id: group) }
  public func stack(_ ids: [String]) async throws { _ = try await stacks.createStack(body: DTO.StackCreateDto(assetIds: ids)) }
  public func restore(_ ids: [String]) async throws { _ = try await trashAPI.restoreAssets(body: DTO.BulkIdsDto(ids: ids)) }

  // MARK: Details

  /// Either half may be missing: the sheet then shows what its card knows, without an error.
  public func details(_ id: String) async -> (asset: DTO.AssetResponseDto?, albums: [DTO.AlbumResponseDto]?) {
    async let asset = try? assets.getAssetInfo(id: id)
    async let albums = albums(of: id)
    return await (asset, albums)
  }

  public func albums(of id: String) async -> [DTO.AlbumResponseDto]? { try? await albums.getAllAlbums(assetId: id) }
}

extension CleanupAsset {
  init(_ dto: DTO.CleanupAssetDto) {
    self.init(
      id: dto.id, isVideo: dto.type == .video, fileName: dto.originalFileName, localDateTime: dto.localDateTime,
      thumbhash: dto.thumbhash.valueOrNil, width: dto.width.valueOrNil, height: dto.height.valueOrNil,
      duration: dto.duration.valueOrNil,
      bytes: wholeBytes(dto.fileSize), isFavorite: dto.isFavorite, inAlbum: dto.inAlbum, city: dto.city.valueOrNil,
      kept: dto.kept,
      reason: dto.reason.flatMap { CleanupBlurReason(rawValue: $0.rawValue) }, sharpness: dto.sharpness.valueOrNil
    )
  }

  /// A duplicate's copy, so both queues show the same card. Size and resolution from the photo's own data where the asset
  /// has none.
  init(_ dto: DTO.AssetResponseDto) {
    let exif = dto.exifInfo
    self.init(
      id: dto.id, isVideo: dto.type == .video, fileName: dto.originalFileName, localDateTime: dto.localDateTime,
      thumbhash: dto.thumbhash.valueOrNil, width: dto.width.valueOrNil ?? exif?.exifImageWidth.valueOrNil,
      height: dto.height.valueOrNil ?? exif?.exifImageHeight.valueOrNil, duration: dto.duration.valueOrNil.map(Double.init),
      bytes: Int64(exif?.fileSizeInByte.valueOrNil ?? 0), isFavorite: dto.isFavorite, city: exif?.city.valueOrNil
    )
  }
}

extension CleanupSeries {
  init(_ dto: DTO.CleanupBurstGroupDto) {
    self.init(
      id: dto.groupId, assets: dto.assets.map { CleanupAsset($0) }, suggested: [dto.suggestedKeepId],
      source: dto.source == .burstId ? .burstId : .timeWindow
    )
  }

  init(_ dto: DTO.DuplicateResponseDto) {
    self.init(
      id: dto.duplicateId, assets: dto.assets.map { CleanupAsset($0) }, suggested: Set(dto.suggestedKeepAssetIds),
      source: .duplicates
    )
  }
}
