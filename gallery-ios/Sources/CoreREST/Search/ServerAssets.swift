import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Synchronization

/// `GET /assets/{id}`, read by hand as the details' calls are: older servers lack what the generated type requires.
public struct ServerAssetCalls: Sendable {
  private let transport: any HTTPTransport

  public init(_ caller: ApiCaller) { transport = caller.transport }

  /// The asset as the viewer shows it, on the row `key` it stands on in a grid, and its details. Nil for an answer without it.
  public func asset(_ id: RemoteId, on key: RowKey, viewer: RemoteId?) async throws -> (row: ViewerRow, details: PhotoDetails)? {
    let data = try await transport.execute(ApiRequest(method: "GET", path: ["assets", id.description]))
    guard let json = parsedJSON(data) as? [String: Any] else { return nil }
    return Self.asset(json, on: key, viewer: viewer)
  }

  /// Whether a home-screen widget may still show the photo: true while the server has it in the timeline or the archive, not
  /// trashed; false once it is locked, hidden, trashed, gone or not the viewer's to read. Nil when the server could not be asked:
  /// unreachable is not gone.
  public func mayShowOnWidget(_ id: RemoteId) async -> Bool? {
    let data: Data
    do {
      data = try await transport.execute(ApiRequest(method: "GET", path: ["assets", id.description]))
    } catch AppError.validation, AppError.gone, AppError.forbidden {
      // "Not found or no asset.read access" is a 400.
      return false
    } catch {
      return nil
    }
    guard let json = parsedJSON(data) as? [String: Any], MemoryCalls.id(json["id"]) == id else { return nil }
    if json["isTrashed"] as? Bool == true { return false }
    switch json["visibility"] as? String {
    case nil, "timeline", "archive": return true
    default: return false
    }
  }

  static func asset(_ json: [String: Any], on key: RowKey, viewer: RemoteId?) -> (row: ViewerRow, details: PhotoDetails)? {
    guard let id = MemoryCalls.id(json["id"]), let ref = AssetRef(row: key, remote: id) else { return nil }
    func positive(_ key: String) -> Int? { (json[key] as? NSNumber).map(\.intValue).flatMap { $0 > 0 ? $0 : nil } }
    func text(_ object: [String: Any]?, _ key: String) -> String? {
      (object?[key] as? String).map { ServerText.line($0) }.flatMap { $0.isEmpty ? nil : $0 }
    }
    var row = ViewerRow(ref: ref, createdAt: MemoryCalls.time(json["fileCreatedAt"]) ?? 0)
    row.isVideo = json["type"] as? String == "VIDEO"
    row.durationMs = MemoryCalls.duration(json["duration"])
    row.motion = MemoryCalls.id(json["livePhotoVideoId"])
    row.isAnimated = !row.isVideo && row.motion == nil && (row.durationMs ?? 0) > 0
    row.width = positive("width")
    row.height = positive("height")
    row.name = ServerText.line(json["originalFileName"] as? String ?? "")
    row.owner = MemoryCalls.id(json["ownerId"])
    row.isFavorite = json["isFavorite"] as? Bool ?? false
    row.isEdited = json["isEdited"] as? Bool ?? false
    row.isTrashed = json["isTrashed"] as? Bool ?? false
    row.visibility = (json["visibility"] as? String).flatMap { ViewerRow.Visibility(rawValue: $0) }
      ?? (json["isArchived"] as? Bool == true ? .archive : .timeline)
    row.stack = MemoryCalls.id((json["stack"] as? [String: Any])?["id"])
    row.thumbHash = (json["thumbhash"] as? String).flatMap(ServerResult.hash).map { Data($0) }
    row.localDateTime = MemoryCalls.time(json["localDateTime"])

    let exif = json["exifInfo"] as? [String: Any]
    func number(_ key: String) -> Double? { (exif?[key] as? NSNumber)?.doubleValue }
    var details = PhotoDetails()
    details.takenAt = MemoryCalls.time(exif?["dateTimeOriginal"])
    details.timeZone = text(exif, "timeZone")
    details.description = text(exif, "description") ?? ""
    details.city = text(exif, "city")
    details.state = text(exif, "state")
    details.country = text(exif, "country")
    details.latitude = number("latitude")
    details.longitude = number("longitude")
    details.make = text(exif, "make")
    details.model = text(exif, "model")
    details.lens = text(exif, "lensModel")
    details.exposureTime = text(exif, "exposureTime")
    details.fNumber = number("fNumber")
    details.focalLength = number("focalLength")
    details.iso = number("iso").map { Int($0) }
    details.fileSize = number("fileSizeInByte").map { Int64($0) }
    details.rating = number("rating").map { Int($0) }.flatMap { $0 >= 1 ? $0 : nil }
    if let owner = row.owner, owner != viewer { details.ownerName = text(json["owner"] as? [String: Any], "name") }
    return (row, details)
  }
}

/// The viewer's library with the rows of search results the device has none of: such a row
/// shows at once from the answer that named it, and the whole asset is fetched by its id when the viewer follows it. Every
/// other row is the database's.
public final class ServerRowsLibrary: ViewerLibrary {
  private let local: any ViewerLibrary
  private let rows: ServerRows
  private let fetch: @Sendable (RemoteId, RowKey) async throws -> (row: ViewerRow, details: PhotoDetails)?
  /// Fetched, until the account's rows are cleared with `forget`.
  private let fetched = Mutex<[RowKey: (row: ViewerRow, details: PhotoDetails)]>([:])

  public convenience init(_ local: any ViewerLibrary, rows: ServerRows, assets: ServerAssetCalls, viewer: RemoteId?) {
    self.init(local, rows: rows) { id, key in try await assets.asset(id, on: key, viewer: viewer) }
  }

  init(
    _ local: any ViewerLibrary, rows: ServerRows,
    fetch: @escaping @Sendable (RemoteId, RowKey) async throws -> (row: ViewerRow, details: PhotoDetails)?
  ) {
    self.local = local
    self.rows = rows
    self.fetch = fetch
  }

  /// Never asks the server: for what is read while the grid rests, many at a time.
  public func row(_ key: RowKey) async throws -> ViewerRow? {
    guard key.isServerOnly else { return try await local.row(key) }
    return fetched.withLock { $0[key]?.row } ?? rows.result(key)?.viewerRow
  }

  /// What the answer said, then the whole asset.
  public func rows(_ key: RowKey) -> AsyncThrowingStream<ViewerRow?, any Error> {
    guard key.isServerOnly else { return local.rows(key) }
    return AsyncThrowingStream { put in
      let task = Task {
        if let done = fetched.withLock({ $0[key] }) {
          put.yield(done.row)
          return put.finish()
        }
        let first = rows.result(key)
        put.yield(first?.viewerRow)
        guard let id = first?.id else { return put.finish() }
        do {
          if let whole = try await fetch(id, key) {
            fetched.withLock { $0[key] = whole }
            put.yield(whole.row)
          }
          put.finish()
        } catch {
          // What the answer said stays.
          put.finish(throwing: error)
        }
      }
      put.onTermination = { _ in task.cancel() }
    }
  }

  public func facts(_ key: RowKey) async throws -> PhotoDetails? {
    guard key.isServerOnly else { return try await local.facts(key) }
    if let done = fetched.withLock({ $0[key] }) { return done.details }
    guard let id = rows.result(key)?.id, let whole = try await fetch(id, key) else { return nil }
    fetched.withLock { $0[key] = whole }
    return whole.details
  }

  public func stack(_ id: RemoteId) async throws -> [ViewerRow] { try await local.stack(id) }

  public func space(with asset: RemoteId, for user: RemoteId) async throws -> RemoteId? { try await local.space(with: asset, for: user) }

  public func forget() { fetched.withLock { $0 = [:] } }
}
