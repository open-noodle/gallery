import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// A photo of a folder as the server lists it (36): enough for its row, and its id to open it.
public struct FolderPhoto: Hashable, Sendable {
  public let id: RemoteId
  /// The original's file name, as the server has it.
  public let name: String
  /// When the file was made, milliseconds since 1970; 0 where the server did not say.
  public let createdAt: Int64
  public let fileSize: Int64?
  public let isVideo: Bool

  public init(id: RemoteId, name: String, createdAt: Int64, fileSize: Int64? = nil, isVideo: Bool = false) {
    self.id = id
    self.name = name
    self.createdAt = createdAt
    self.fileSize = fileSize
    self.isVideo = isVideo
  }
}

/// The folder view's two calls (36), as Flutter's `FolderApiRepository` makes them. Read by hand: a row that cannot be read is
/// left out instead of failing the list, and only photos of the timeline are kept, so a locked one never shows even if a
/// server sent it.
public struct FolderCalls: Sendable {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  /// Every folder that directly holds a photo, without its last slash, as the server writes it.
  public func paths() async throws -> [String] {
    let data = try await caller.transport.execute(ApiRequest(method: "GET", path: ["view", "folder", "unique-paths"]))
    // Flutter reads an empty answer as no folders.
    if data.isEmpty { return [] }
    guard let list = parsedJSON(data) as? [Any] else { throw AppError.bug(UndecodableAnswer()) }
    return list.compactMap { $0 as? String }
  }

  /// The photos directly in `path`, which is a folder's path without its first slash, or "/" for the top (Flutter's way, which
  /// stock and Gallery servers both read).
  public func photos(in path: String) async throws -> [FolderPhoto] {
    let data = try await caller.transport.execute(ApiRequest(method: "GET", path: ["view", "folder"], query: [("path", [path])]))
    if data.isEmpty { return [] }
    guard let list = parsedJSON(data) as? [Any] else { throw AppError.bug(UndecodableAnswer()) }
    return list.compactMap { Self.photo($0 as? [String: Any]) }
  }

  static func photo(_ row: [String: Any]?) -> FolderPhoto? {
    guard let row, let id = (row["id"] as? String).flatMap(RemoteId.init) else { return nil }
    // Absent means an old server, which listed only the timeline's anyway.
    if let visibility = row["visibility"] as? String, visibility != "timeline" { return nil }
    if row["isTrashed"] as? Bool == true { return nil }
    let exif = row["exifInfo"] as? [String: Any]
    return FolderPhoto(
      id: id, name: row["originalFileName"] as? String ?? "",
      createdAt: (row["fileCreatedAt"] as? String).flatMap(serverMillis) ?? 0,
      fileSize: (exif?["fileSizeInByte"] as? NSNumber).map { $0.int64Value }, isVideo: row["type"] as? String == "VIDEO"
    )
  }
}
