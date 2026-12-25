import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// What changes the albums of a space and their folders on the server (`shared-space.controller.ts`).
struct SpaceAlbumServer: Sendable {
  let transport: any HTTPTransport

  /// Into a folder in the same request: a failure cannot leave it linked one level up. Without one the query is left out, since
  /// the server refuses a null.
  func link(_ album: RemoteId, to space: RemoteId, folder: RemoteId?) async throws {
    try await call("PUT", ["shared-spaces", "\(space)", "albums", "\(album)"], query: folder.map { [("folderId", ["\($0)"])] } ?? [])
  }

  func unlink(_ album: RemoteId, from space: RemoteId) async throws { try await call("DELETE", ["shared-spaces", "\(space)", "albums", "\(album)"]) }

  func showInSpace(_ album: RemoteId, in space: RemoteId, _ show: Bool) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "albums", "\(album)"], ["showInTimeline": show])
  }

  func showInMyTimeline(_ album: RemoteId, in space: RemoteId, _ show: Bool) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "albums", "\(album)", "me", "timeline"], ["showInTimeline": show])
  }

  /// The folder as the server made it; nil when the answer cannot be read, and the next sync brings it.
  func createFolder(in space: RemoteId, name: String, parent: RemoteId?) async throws -> (id: RemoteId, name: String, createdAt: Int64?)? {
    var body: [String: Any] = ["name": name]
    if let parent { body["parentId"] = "\(parent)" }
    guard let json = JSONObject(parsing: try await call("POST", ["shared-spaces", "\(space)", "album-folders"], body)) else { return nil }
    let p = Payload(json)
    return p.idOrNil("id").map { ($0, p.text("name", name), p.timeOrNil("createdAt")) }
  }

  func renameFolder(_ folder: RemoteId, in space: RemoteId, name: String) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "album-folders", "\(folder)"], ["name": name])
  }

  /// Null is the top.
  func moveFolder(_ folder: RemoteId, in space: RemoteId, parent: RemoteId?) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "album-folders", "\(folder)"], ["parentId": parent.map { "\($0)" as Any } ?? NSNull()])
  }

  func deleteFolder(_ folder: RemoteId, in space: RemoteId) async throws {
    try await call("DELETE", ["shared-spaces", "\(space)", "album-folders", "\(folder)"])
  }

  /// Null is the top.
  func moveAlbum(_ album: RemoteId, in space: RemoteId, folder: RemoteId?) async throws {
    try await call("PUT", ["shared-spaces", "\(space)", "albums", "\(album)", "folder"], ["folderId": folder.map { "\($0)" as Any } ?? NSNull()])
  }

  @discardableResult
  private func call(_ method: String, _ path: [String], _ body: [String: Any]? = nil, query: [(String, [String])] = []) async throws -> Data {
    let data = try body.map { try JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys, .withoutEscapingSlashes]) }
    return try await transport.execute(ApiRequest(method: method, path: path, query: query, body: data))
  }
}
