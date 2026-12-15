import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation

/// What changes albums on the server. Read by hand, like a sync: the answers of older servers have fewer fields.
struct AlbumServer: Sendable {
  let transport: any HTTPTransport

  /// What it did with each photo.
  struct Answer: Sendable {
    var done: [RemoteId] = []
    var already: [RemoteId] = []
    var failed: [RemoteId: AppError] = [:]
  }

  /// Nil when it is made and the answer cannot be read: the next sync says what it is.
  func create(_ name: String, _ description: String, _ assets: [RemoteId]) async throws -> NewAlbum? {
    var body: [String: Any] = ["albumName": name, "assetIds": text(assets)]
    if !description.isEmpty { body["description"] = description }
    guard let json = JSONObject(parsing: try await call("POST", ["albums"], body)) else { return nil }
    let album = Payload(json)
    guard let id = album.idOrNil("id"), let created = album.timeOrNil("createdAt") else { return nil }
    return NewAlbum(
      id: id, name: album.text("albumName", name), description: album.text("description", description), createdAt: created,
      updatedAt: album.timeOrNil("updatedAt") ?? created, thumbnail: album.idOrNil("albumThumbnailAssetId"),
      isActivityEnabled: album.bool("isActivityEnabled", true), order: album.text("order", "desc")
    )
  }

  /// An empty description clears it: older servers refuse a null, and none refuses this. Returns when the album was made, as the
  /// server has it then: one that knows no such change takes it and leaves it out.
  func edit(_ album: RemoteId, _ edit: AlbumEdit) async throws -> Int64? {
    var body: [String: Any] = [:]
    body["albumName"] = edit.name
    body["description"] = edit.description
    body["createdAt"] = edit.createdAt.map { Self.time.format(Date(timeIntervalSince1970: Double($0) / 1000)) }
    body["order"] = edit.order?.rawValue
    body["isActivityEnabled"] = edit.isActivityEnabled
    body["albumThumbnailAssetId"] = edit.cover?.description
    body["isPinned"] = edit.isPinned
    guard let json = JSONObject(parsing: try await call("PATCH", ["albums", "\(album)"], body)) else { return nil }
    return Payload(json).timeOrNil("createdAt")
  }

  private static let time = Date.ISO8601FormatStyle(includingFractionalSeconds: true)

  func delete(_ album: RemoteId) async throws { try await call("DELETE", ["albums", "\(album)"]) }

  func addUsers(_ album: RemoteId, _ users: [RemoteId]) async throws {
    try await call("PUT", ["albums", "\(album)", "users"], ["albumUsers": users.map { ["userId": "\($0)"] }])
  }

  func removeUser(_ album: RemoteId, _ user: RemoteId) async throws { try await call("DELETE", ["albums", "\(album)", "user", "\(user)"]) }

  func add(_ assets: [RemoteId], to album: RemoteId) async throws -> Answer {
    answer(assets, try await call("PUT", ["albums", "\(album)", "assets"], ["ids": text(assets)]))
  }

  func remove(_ assets: [RemoteId], from album: RemoteId) async throws -> Answer {
    answer(assets, try await call("DELETE", ["albums", "\(album)", "assets"], ["ids": text(assets)]))
  }

  /// None when the server does not say: it tells the owner alone, and older ones nobody.
  func spaceLinks(_ album: RemoteId) async throws -> [AlbumSpaceLink] {
    guard let json = JSONObject(parsing: try await call("GET", ["albums", "\(album)"])) else { throw AppError.unreachable }
    return Payload(json).objects("sharedSpaceLinks").compactMap { link in
      link.idOrNil("spaceId").map {
        AlbumSpaceLink(space: $0, name: ServerText.line(link.text("spaceName")), showsInTimeline: link.bool("showInTimeline", true))
      }
    }
  }

  func unlink(space: RemoteId, album: RemoteId) async throws { try await call("DELETE", ["shared-spaces", "\(space)", "albums", "\(album)"]) }

  /// An album of `owner`'s, as the list has it.
  struct Owned: Hashable, Sendable {
    let id: RemoteId
    let name: String
    let createdAt: Int64
  }

  /// The albums `owner` owns, as the server has them now: what a sync has not brought yet is there too. The list holds the
  /// owner's and those shared with them. Gallery 5.2 and 5.11 and Immich 3.4.2 name the owner only among `albumUsers`, with
  /// the role "owner"; older ones had `ownerId`.
  func owned(by owner: RemoteId) async throws -> [Owned] {
    guard let list = parsedJSON(try await call("GET", ["albums"])) as? [Any] else { throw AppError.unreachable }
    return list.compactMap { JSONObject($0).map { Payload($0) } }.compactMap { album in
      let isOwners = album.idOrNil("ownerId") == owner
        || album.objects("albumUsers").contains { member in
          member.textOrNil("role") == "owner" && member.objectOrNil("user").map { Payload($0).idOrNil("id") } == owner
        }
      guard let id = album.idOrNil("id"), isOwners else { return nil }
      return Owned(id: id, name: album.text("albumName"), createdAt: album.timeOrNil("createdAt") ?? 0)
    }
  }

  private func answer(_ assets: [RemoteId], _ data: Data) -> Answer {
    var out = Answer(), said = Set<RemoteId>()
    for item in (parsedJSON(data) as? [Any] ?? []).compactMap({ JSONObject($0).map { Payload($0) } }) {
      guard let asset = item.idOrNil("id"), said.insert(asset).inserted else { continue }
      switch item.textOrNil("error") {
      case _ where item.bool("success"): out.done.append(asset)
      case "duplicate": out.already.append(asset)
      case "no_permission": out.failed[asset] = .forbidden
      case "not_found": out.failed[asset] = .gone
      case let error: out.failed[asset] = .validation(ServerText.lines(error))
      }
    }
    // One it says nothing of is not known to be there.
    for asset in assets where !said.contains(asset) { out.failed[asset] = .unreachable }
    return out
  }

  private func text(_ ids: [RemoteId]) -> [String] { ids.map(\.description) }

  @discardableResult
  private func call(_ method: String, _ path: [String], _ body: [String: Any]? = nil) async throws -> Data {
    let data = try body.map { try JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys, .withoutEscapingSlashes]) }
    return try await transport.execute(ApiRequest(method: method, path: path, body: data))
  }

  /// The next one may go well.
  static func isAboutOne(_ error: AppError) -> Bool {
    switch error {
    case .forbidden, .gone, .validation: true
    default: false
    }
  }
}
