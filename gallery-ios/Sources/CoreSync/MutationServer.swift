import CoreHTTP
import CoreModel
import Foundation

/// What changes assets on the server. Read by hand, like a sync: the answers of older servers have fewer fields.
struct MutationServer: Sendable {
  let transport: any HTTPTransport
  /// The server keeps a favorite per viewer. An older one takes the owner's only, and for own photos.
  let viewerFavorites: Bool

  func setFavorites(_ ids: [RemoteId], _ favorite: Bool) async throws {
    try await call("PUT", viewerFavorites ? ["assets", "favorites"] : ["assets"], ["ids": text(ids), "isFavorite": favorite])
  }

  func setVisibility(_ ids: [RemoteId], _ visibility: String) async throws {
    try await call("PUT", ["assets"], ["ids": text(ids), "visibility": visibility])
  }

  func delete(_ ids: [RemoteId], forGood: Bool) async throws {
    try await call("DELETE", ["assets"], ["ids": text(ids), "force": forGood])
  }

  func restore(_ ids: [RemoteId]) async throws { try await call("POST", ["trash", "restore", "assets"], ["ids": text(ids)]) }

  struct Stacked: Sendable {
    let id: RemoteId
    let cover: RemoteId
    let members: [RemoteId]
  }

  /// Nil when it is done and the answer cannot be read: the next sync says what it is.
  func stack(_ ids: [RemoteId]) async throws -> Stacked? {
    let answer = try await call("POST", ["stacks"], ["assetIds": text(ids)])
    guard let json = JSONObject(parsing: answer), let id = json.text("id").flatMap({ RemoteId($0) }),
          let cover = json.text("primaryAssetId").flatMap({ RemoteId($0) })
    else { return nil }
    let members = (json.list("assets") ?? []).compactMap { JSONObject($0)?.text("id").flatMap { RemoteId($0) } }
    return Stacked(id: id, cover: cover, members: members)
  }

  func unstack(_ stacks: [RemoteId]) async throws { try await call("DELETE", ["stacks"], ["ids": text(stacks)]) }

  func setStackCover(_ id: RemoteId, stack: RemoteId) async throws {
    try await call("PUT", ["stacks", stack.description], ["primaryAssetId": id.description])
  }

  private func text(_ ids: [RemoteId]) -> [String] { ids.map(\.description) }

  @discardableResult
  private func call(_ method: String, _ path: [String], _ body: [String: Any]) async throws -> Data {
    let data = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys, .withoutEscapingSlashes])
    return try await transport.execute(ApiRequest(method: method, path: path, body: data))
  }

  /// One photo of a request that is not the user's to change refuses all of it, so the rest may go without it. Any other 400 is
  /// about what was asked, and refuses every photo alike.
  static func mayBeAboutOne(_ error: AppError) -> Bool {
    switch error {
    case .forbidden, .gone: true
    case let .validation(text): (text ?? "").hasPrefix("Not found or no ")
    default: false
    }
  }
}
