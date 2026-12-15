import CoreModel
import CoreREST
import Foundation

/// The overview's figures from the server, through `CleanupCalls` and the trash endpoint.
public struct CleanupServerFigures: CleanupFigures {
  private let calls: CleanupCalls
  private let trashAPI: TrashAPI

  public init(_ caller: ApiCaller, zone: @escaping @Sendable () -> TimeZone = { .autoupdatingCurrent }) {
    calls = CleanupCalls(caller, zone: zone)
    trashAPI = TrashAPI(caller)
  }

  public func count(_ queue: CleanupQueue, _ filters: CleanupFilters?) async throws -> CleanupCount {
    try await calls.count(queue, filters)
  }

  public func cover(_ queue: CleanupQueue) async throws -> CleanupAsset? { try await calls.cover(queue) }
  public func trash() async throws -> CleanupCount { try await calls.trash() }
  public func emptyTrash() async throws { _ = try await trashAPI.emptyTrash() }

  /// The two calls the web's photo window makes (`asset-context-details.svelte`).
  public func details(_ id: String) async -> CleanupPhotoDetails {
    let found = await calls.details(id)
    var details = CleanupPhotoDetails(albums: found.albums?.map(\.albumName))
    guard let asset = found.asset else { return details }
    let exif = asset.exifInfo
    let make = exif?.make.valueOrNil, model = exif?.model.valueOrNil
    details.camera = Self.camera(make: make, model: model)
    details.lens = exif?.lensModel.valueOrNil
    details.exposure = Self.exposure(
      fNumber: exif?.fNumber.valueOrNil, time: exif?.exposureTime.valueOrNil, focal: exif?.focalLength.valueOrNil,
      iso: exif?.iso.valueOrNil)
    details.people = (asset.people ?? []).compactMap(\.name.valueOrNil).filter { !$0.isEmpty }
    details.place = [exif?.city.valueOrNil, exif?.state.valueOrNil, exif?.country.valueOrNil].compactMap { $0 }
      .filter { !$0.isEmpty }.joined(separator: ", ").nilIfEmpty
    return details
  }

  /// The model alone when it already names the maker, as cameras often do.
  static func camera(make: String?, model: String?) -> String? {
    let make = make?.trimmingCharacters(in: .whitespaces) ?? "", model = model?.trimmingCharacters(in: .whitespaces) ?? ""
    if model.isEmpty { return make.nilIfEmpty }
    if make.isEmpty || model.lowercased().hasPrefix(make.lowercased()) { return model }
    return "\(make) \(model)"
  }

  static func exposure(fNumber: Double?, time: String?, focal: Double?, iso: Int?) -> String? {
    let posix = Locale(identifier: "en_US_POSIX")
    var parts: [String] = []
    if let fNumber { parts.append("ƒ/" + String(format: "%.1f", locale: posix, fNumber)) }
    if let time, !time.isEmpty { parts.append(time) }
    if let focal { parts.append(String(format: "%.0f mm", locale: posix, focal)) }
    if let iso { parts.append("ISO \(iso)") }
    return parts.isEmpty ? nil : parts.joined(separator: " · ")
  }
}

extension String {
  var nilIfEmpty: String? { isEmpty ? nil : self }
}
