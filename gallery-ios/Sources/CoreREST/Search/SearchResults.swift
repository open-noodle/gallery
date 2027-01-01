import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

// The results of a plan as rows of the grid: month buckets with their columns, or pages of whole assets.

extension SearchCalls: SearchResultCalls {
  public func months(_ plan: SearchPlan) async throws -> [SearchMonth] {
    try await buckets(plan.params, sort: plan.sort, byUploadDate: plan.isByUploadDate).compactMap {
      SearchMonth(bucket: $0.timeBucket, count: $0.count)
    }
  }

  public func month(_ plan: SearchPlan, _ month: SearchMonth) async throws -> [ServerResult] {
    let key = CalendarDay(year: month.year, month: month.month, day: 1).iso
    return ServerResult.rows(try await bucket(plan.params, key, sort: plan.sort, byUploadDate: plan.isByUploadDate))
  }

  /// Smart search for a query or a reference photo, metadata search for the rest.
  public func page(_ plan: SearchPlan, _ number: Int) async throws -> (results: [ServerResult], next: Int?) {
    let page = plan.source == .smart
      ? try await smart(plan.params, page: number, sort: plan.sort)
      : try await metadata(plan.params, page: number, sort: plan.sort)
    return (page.assets.compactMap { ServerResult($0) }, page.next)
  }

  public func total(_ plan: SearchPlan) async throws -> Int { try await total(plan.params) }
}

/// The viewer's spaces each result is in, which no search answer says (B15): asked as the web's badges ask, at most 1,000 photos
/// a call. An older server without the call fails, and the caller shows no badge.
extension SearchCalls: AssetSpaceCalls {
  public static let mostSpaceAssets = 1_000

  public func spaces(of ids: [RemoteId]) async throws -> [RemoteId: [RemoteId]] {
    var found: [RemoteId: [RemoteId]] = [:]
    for start in stride(from: 0, to: ids.count, by: Self.mostSpaceAssets) {
      let part = ids[start..<min(start + Self.mostSpaceAssets, ids.count)].map { "\($0)" }
      for item in try await assets.getAssetSpaces(body: DTO.AssetSpacesDto(assetIds: part)).assets {
        guard let asset = RemoteId(item.assetId) else { continue }
        let spaces = item.spaceIds.compactMap { RemoteId($0) }
        if !spaces.isEmpty { found[asset] = spaces }
      }
    }
    return found
  }
}

extension ServerResult {
  /// A bucket's columns, row by row. A row without a usable id is left out; a column shorter than the ids reads as unknown.
  static func rows(_ b: DTO.TimeBucketAssetResponseDto) -> [ServerResult] {
    func at<T>(_ column: [T]?, _ i: Int) -> T? { column.flatMap { i < $0.count ? $0[i] : nil } }
    return b.id.indices.compactMap { i -> ServerResult? in
      guard let id = RemoteId(b.id[i]), let taken = at(b.fileCreatedAt, i).flatMap({ MemoryCalls.time($0) }) else { return nil }
      var r = ServerResult(id: id, takenAt: taken)
      r.owner = at(b.ownerId, i).flatMap { RemoteId($0) }
      r.kind = at(b.isImage, i) == false ? .video : .image
      // The wall clock is the instant moved by the offset where it was taken (`localDateTime - fileCreatedAt`).
      if let hours = at(b.localOffsetHours, i), hours.isFinite { r.localTakenAt = taken + Int64((hours * 3_600_000).rounded()) }
      r.uploadedAt = at(b.createdAt, i).flatMap { MemoryCalls.time($0) }
      r.ratio = at(b.ratio, i)
      r.milliseconds = (at(b.duration, i) ?? nil).flatMap { $0 > 0 ? Int64($0) : nil }
      r.isFavorite = at(b.isFavorite, i) ?? false
      r.isAiStarred = at(b.isAiStarred, i) ?? false
      r.visibility = ViewerRow.Visibility(rawValue: at(b.visibility, i)?.rawValue ?? "") ?? .timeline
      r.motion = (at(b.livePhotoVideoId, i) ?? nil).flatMap { RemoteId($0) }
      if let stack = at(b.stack, i) ?? nil, stack.count == 2 {
        r.stack = RemoteId(stack[0])
        r.stackCount = Int(stack[1]) ?? 0
      }
      r.thumbHash = (at(b.thumbhash, i) ?? nil).flatMap(Self.hash)
      r.city = (at(b.city, i) ?? nil).map { ServerText.line($0) }.flatMap { $0.isEmpty ? nil : $0 }
      return r
    }
  }

  /// A whole asset of a search page. Nil without a usable id or date.
  init?(_ a: DTO.AssetResponseDto) {
    guard let id = RemoteId(a.id), let taken = MemoryCalls.time(a.fileCreatedAt) else { return nil }
    self.init(id: id, takenAt: taken)
    owner = RemoteId(a.ownerId)
    kind = a.type == .video ? .video : a.type == .image ? .image : .other
    name = ServerText.line(a.originalFileName)
    localTakenAt = MemoryCalls.time(a.localDateTime)
    uploadedAt = MemoryCalls.time(a.createdAt)
    width = a.width.valueOrNil.flatMap { $0 > 0 ? $0 : nil }
    height = a.height.valueOrNil.flatMap { $0 > 0 ? $0 : nil }
    milliseconds = a.duration.valueOrNil.flatMap { $0 > 0 ? Int64($0) : nil }
    isFavorite = a.isFavorite
    isAiStarred = a.isAiStarred ?? false
    isEdited = a.isEdited
    visibility = ViewerRow.Visibility(rawValue: a.visibility.rawValue) ?? .timeline
    motion = a.livePhotoVideoId.valueOrNil.flatMap { RemoteId($0) }
    if let stack = a.stack.valueOrNil {
      self.stack = RemoteId(stack.id)
      stackCount = stack.assetCount
    }
    thumbHash = a.thumbhash.valueOrNil.flatMap(Self.hash)
    city = a.exifInfo?.city.valueOrNil.map { ServerText.line($0) }.flatMap { $0.isEmpty ? nil : $0 }
  }

  /// Base64 of a thumbhash, which is never long.
  static func hash(_ text: String) -> [UInt8]? {
    guard text.utf8.count <= 100, let data = Data(base64Encoded: text), !data.isEmpty else { return nil }
    return [UInt8](data)
  }
}
