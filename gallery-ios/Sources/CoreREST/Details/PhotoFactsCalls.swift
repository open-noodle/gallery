import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// The server calls of the details, in the server's words. Asset answers are decoded by hand, for the same reason as
/// people's: older servers lack what the generated types require.
public struct PhotoFactsCalls: PhotoFactsServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func details(_ asset: RemoteId) async throws -> ServerPhotoDetails {
    let a: WireAsset = try await caller.fetch(ApiRequest(method: "GET", path: ["assets", asset.description]))
    return ServerPhotoDetails(
      description: a.description, rating: a.rating.flatMap { $0 >= 1 ? $0 : nil }, tags: a.tags, canEdit: a.canEdit,
      owner: a.ownerId.flatMap(RemoteId.init))
  }

  public func setDescription(_ asset: RemoteId, _ text: String) async throws {
    try await put(asset, ["description": .string(text)])
  }

  /// `null` clears it (`asset_api.repository.dart` `updateRating`).
  public func setRating(_ asset: RemoteId, _ stars: Int?) async throws {
    try await put(asset, ["rating": stars.map { .int($0) } ?? .null])
  }

  /// The bulk endpoint, for one photo as for many, as Flutter sends it.
  public func setTakenAt(_ assets: [RemoteId], _ at: TakenAt) async throws {
    let body = try caller.encode(JSONValue.object([
      "ids": .array(assets.map { .string($0.description) }), "dateTimeOriginal": .string(at.wire),
    ]))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets"], body: body))
  }

  public func tags() async throws -> [PhotoTag] {
    let all: [Tolerant<WireTag>] = try await caller.fetch(ApiRequest(method: "GET", path: ["tags"]))
    return all.compactMap { $0.value?.tag }
  }

  public func createTags(_ values: [String]) async throws -> [PhotoTag] {
    let body = try caller.encode(JSONValue.object(["tags": .array(values.map { .string($0) })]))
    let made: [Tolerant<WireTag>] = try await caller.fetch(ApiRequest(method: "PUT", path: ["tags"], body: body))
    return made.compactMap { $0.value?.tag }
  }

  public func tag(_ assets: [RemoteId], with tags: [RemoteId]) async throws -> Int {
    let body = try caller.encode(JSONValue.object([
      "assetIds": .array(assets.map { .string($0.description) }), "tagIds": .array(tags.map { .string($0.description) }),
    ]))
    let done: WireCount = try await caller.fetch(ApiRequest(method: "PUT", path: ["tags", "assets"], body: body))
    return done.count ?? 0
  }

  public func untag(_ assets: [RemoteId], _ tag: RemoteId) async throws -> Int {
    let body = try caller.encode(JSONValue.object(["ids": .array(assets.map { .string($0.description) })]))
    let done: [Tolerant<WireBulkId>] = try await caller.fetch(
      ApiRequest(method: "DELETE", path: ["tags", tag.description, "assets"], body: body))
    return done.filter { $0.value?.success == true }.count
  }

  public func albums(with asset: RemoteId) async throws -> [AlbumMention] {
    let all: [Tolerant<WireAlbum>] = try await caller.fetch(
      ApiRequest(method: "GET", path: ["albums"], query: [("assetId", [asset.description])]))
    return all.compactMap { $0.value?.mention }
  }

  private func put(_ asset: RemoteId, _ fields: [String: JSONValue]) async throws {
    let body = try caller.encode(JSONValue.object(fields))
    try await caller.send(ApiRequest(method: "PUT", path: ["assets", asset.description], body: body))
  }
}

struct WireTag: Decodable {
  var id: String
  var value: String?
  var name: String?
  var ownerId: String?
  var tag: PhotoTag? { RemoteId(id).map { PhotoTag(id: $0, value: value ?? name ?? "") } }
}

struct WireCount: Decodable { var count: Int? }

struct WireBulkId: Decodable {
  var id: String?
  var success: Bool?
}

struct WireAlbum: Decodable {
  var id: String
  var albumName: String?
  var assetCount: Int?
  var mention: AlbumMention? { RemoteId(id).map { AlbumMention(id: $0, name: albumName ?? "", count: assetCount) } }
}

struct WireAsset: Decodable {
  var ownerId: String?
  var canEdit: Bool?
  var description: String?
  var rating: Int?
  var tags: [PhotoTag] = []

  enum CodingKeys: CodingKey { case ownerId, canEdit, exifInfo, tags }
  enum Exif: CodingKey { case description, rating }

  init(from decoder: any Decoder) throws {
    let c = try decoder.container(keyedBy: CodingKeys.self)
    ownerId = try? c.decodeIfPresent(String.self, forKey: .ownerId)
    canEdit = try? c.decodeIfPresent(Bool.self, forKey: .canEdit)
    if let exif = try? c.nestedContainer(keyedBy: Exif.self, forKey: .exifInfo) {
      description = try? exif.decodeIfPresent(String.self, forKey: .description)
      rating = try? exif.decodeIfPresent(Int.self, forKey: .rating)
    }
    tags = ((try? c.decodeIfPresent([Tolerant<WireTag>].self, forKey: .tags)) ?? []).compactMap { $0.value?.tag }
  }
}
