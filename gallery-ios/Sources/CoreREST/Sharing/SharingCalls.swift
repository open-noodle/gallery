import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

// The server calls of 26 to 28, in the server's words. Answers are read by hand: older servers answer these too, and lack what
// the generated types require.

/// Shared links (26).
public struct SharedLinkCalls: SharedLinksServer {
  private let caller: ApiCaller
  /// A link made from a space names it only where the server knows such links; elsewhere it covers the viewer's own photos.
  private let knowsSpaceLinks: @Sendable () -> Bool

  public init(_ caller: ApiCaller, knowsSpaceLinks: @escaping @Sendable () -> Bool) {
    self.caller = caller
    self.knowsSpaceLinks = knowsSpaceLinks
  }

  public func links() async throws -> [SharedLink] {
    let data = try await caller.transport.execute(ApiRequest(method: "GET", path: ["shared-links"]))
    guard let rows = parsedJSON(data) as? [Any] else { throw AppError.unreachable }
    return rows.compactMap { ($0 as? [String: Any]).flatMap(Self.link) }
  }

  public func create(_ draft: LinkDraft) async throws -> SharedLink {
    let known = knowsSpaceLinks()
    var draft = draft
    if draft.space != nil && !known {
      // Others' photos would be refused, and the whole link with them.
      draft.assets = Array(draft.assets.dropLast(draft.contributed))
      draft.space = nil
    }
    if draft.album == nil && draft.assets.isEmpty { throw AppError.unsupported }
    let data = try await caller.transport.execute(
      ApiRequest(method: "POST", path: ["shared-links"], body: try caller.encode(Self.body(draft))))
    // Made, and not to be read: the list will have it when it is read again.
    guard let made = (parsedJSON(data) as? [String: Any]).flatMap(Self.link) else { throw AppError.unreachable }
    return made
  }

  public func edit(_ link: SharedLink, from: LinkOptions, to: LinkOptions) async throws -> SharedLink {
    let data = try await caller.transport.execute(
      ApiRequest(method: "PATCH", path: ["shared-links", link.id.description], body: try caller.encode(Self.changes(from, to))))
    var changed = link
    if let now = (parsedJSON(data) as? [String: Any]).flatMap(Self.link) {
      changed.key = now.key
      changed.options = now.options
    } else {
      changed.options = to
      changed.options.allowDownload = to.mayDownload
    }
    return changed
  }

  public func delete(_ link: RemoteId) async throws {
    do {
      _ = try await caller.transport.execute(ApiRequest(method: "DELETE", path: ["shared-links", link.description]))
    } catch AppError.gone {
    } catch AppError.validation("Shared link not found") {
      // Deleted elsewhere is deleted.
    }
  }

  static func body(_ draft: LinkDraft) -> JSONValue {
    var o: [String: JSONValue] = ["type": .string(draft.album != nil ? "ALBUM" : "INDIVIDUAL")]
    if let album = draft.album {
      o["albumId"] = .string(album.description)
    } else {
      o["assetIds"] = .array(draft.assets.map { .string($0.description) })
    }
    if let space = draft.space { o["spaceId"] = .string(space.description) }
    let options = draft.options
    for (name, text) in texts(options) where !text.isEmpty { o[name] = .string(text) }
    if let at = options.expiresAt { o["expiresAt"] = .string(serverText(millis: at)) }
    o["allowUpload"] = .bool(options.allowUpload)
    o["allowDownload"] = .bool(options.mayDownload)
    o["showMetadata"] = .bool(options.showMetadata)
    return .object(o)
  }

  /// The slug is always among them: left out, the server clears it. So is a download that metadata was taken from, which the
  /// server would otherwise go on allowing.
  static func changes(_ from: LinkOptions, _ to: LinkOptions) -> JSONValue {
    var o: [String: JSONValue] = [:]
    let before = Dictionary(uniqueKeysWithValues: texts(from))
    for (name, text) in texts(to) where text != before[name] || name == "slug" { o[name] = text.isEmpty ? .null : .string(text) }
    if to.expiresAt != from.expiresAt { o["expiresAt"] = to.expiresAt.map { .string(serverText(millis: $0)) } ?? .null }
    if to.allowUpload != from.allowUpload { o["allowUpload"] = .bool(to.allowUpload) }
    if to.mayDownload != from.allowDownload { o["allowDownload"] = .bool(to.mayDownload) }
    if to.showMetadata != from.showMetadata { o["showMetadata"] = .bool(to.showMetadata) }
    return .object(o)
  }

  private static func texts(_ o: LinkOptions) -> [(String, String)] {
    [("description", o.description), ("password", o.password), ("slug", o.slug)]
  }

  /// A permission that is not there is none.
  static func link(_ json: [String: Any]) -> SharedLink? {
    guard let id = (json["id"] as? String).flatMap(RemoteId.init), let key = json["key"] as? String else { return nil }
    let album = json["album"] as? [String: Any]
    let isOfAlbum = json["type"] as? String == "ALBUM"
    let assets = json["assets"] as? [Any]
    let first = (assets?.first as? [String: Any])?["id"] as? String
    let options = LinkOptions(
      description: json["description"] as? String ?? "", password: json["password"] as? String ?? "",
      slug: json["slug"] as? String ?? "", expiresAt: (json["expiresAt"] as? String).flatMap(serverMillis),
      allowUpload: json["allowUpload"] as? Bool ?? false, allowDownload: json["allowDownload"] as? Bool ?? false,
      showMetadata: json["showMetadata"] as? Bool ?? false)
    return SharedLink(
      id: id, key: key, isOfAlbum: isOfAlbum, albumName: (album?["albumName"] as? String).map { serverLine($0) },
      photos: isOfAlbum ? album?["assetCount"] as? Int : assets?.count,
      thumbnail: (isOfAlbum ? album?["albumThumbnailAssetId"] as? String : first).flatMap(RemoteId.init), options: options,
      createdAt: (json["createdAt"] as? String).flatMap(serverMillis) ?? 0)
  }
}

/// Partners (27).
public struct PartnerCalls: PartnersServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func users() async throws -> [SharingUser] {
    let data = try await caller.transport.execute(ApiRequest(method: "GET", path: ["users"]))
    guard let rows = parsedJSON(data) as? [Any] else { throw AppError.unreachable }
    return rows.compactMap { ($0 as? [String: Any]).flatMap(sharingUser) }
  }

  public func add(_ user: RemoteId) async throws {
    let body = try caller.encode(JSONValue.object(["sharedWithId": .string(user.description)]))
    _ = try await caller.transport.execute(ApiRequest(method: "POST", path: ["partners"], body: body))
  }

  public func remove(_ user: RemoteId) async throws {
    do {
      _ = try await caller.transport.execute(ApiRequest(method: "DELETE", path: ["partners", user.description]))
    } catch AppError.validation("Partner not found") {
      // A server that does not know of it any more says so with a 400 and these words.
    }
  }

  public func show(_ user: RemoteId, inTimeline: Bool) async throws {
    let body = try caller.encode(JSONValue.object(["inTimeline": .bool(inTimeline)]))
    _ = try await caller.transport.execute(ApiRequest(method: "PUT", path: ["partners", user.description], body: body))
  }
}

/// Likes and comments (28).
public struct ActivityCalls: ActivitiesServer {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  public func activities(of album: RemoteId, asset: RemoteId?) async throws -> [Activity] {
    var query = [("albumId", [album.description])]
    if let asset { query.append(("assetId", [asset.description])) }
    let data = try await caller.transport.execute(ApiRequest(method: "GET", path: ["activities"], query: query))
    guard let rows = parsedJSON(data) as? [Any] else { throw AppError.unreachable }
    return rows.compactMap { ($0 as? [String: Any]).flatMap { Self.activity($0, album) } }
  }

  public func comment(_ album: RemoteId, asset: RemoteId?, text: String) async throws -> Activity? {
    try await create(album, asset, .comment, text.trimmingCharacters(in: .whitespacesAndNewlines))
  }

  public func like(_ album: RemoteId, asset: RemoteId?) async throws -> Activity? { try await create(album, asset, .like, nil) }

  public func removeActivity(_ id: RemoteId) async throws {
    do {
      _ = try await caller.transport.execute(ApiRequest(method: "DELETE", path: ["activities", id.description]))
    } catch AppError.gone {}
  }

  private func create(_ album: RemoteId, _ asset: RemoteId?, _ kind: ActivityKind, _ text: String?) async throws -> Activity? {
    var o: [String: JSONValue] = ["albumId": .string(album.description), "type": .string(kind.rawValue)]
    if let asset { o["assetId"] = .string(asset.description) }
    if let text { o["comment"] = .string(text) }
    let data = try await caller.transport.execute(
      ApiRequest(method: "POST", path: ["activities"], body: try caller.encode(JSONValue.object(o))))
    return (parsedJSON(data) as? [String: Any]).flatMap { Self.activity($0, album) }
  }

  /// A kind this version does not know is left out.
  static func activity(_ json: [String: Any], _ album: RemoteId) -> Activity? {
    guard let id = (json["id"] as? String).flatMap(RemoteId.init),
          let kind = (json["type"] as? String).flatMap(ActivityKind.init(rawValue:))
    else { return nil }
    return Activity(
      id: id, album: album, asset: (json["assetId"] as? String).flatMap(RemoteId.init), kind: kind,
      text: serverLine(json["comment"] as? String, lines: true),
      createdAt: (json["createdAt"] as? String).flatMap(serverMillis) ?? 0,
      user: (json["user"] as? [String: Any]).flatMap(sharingUser))
  }
}

func sharingUser(_ json: [String: Any]) -> SharingUser? {
  guard let id = (json["id"] as? String).flatMap(RemoteId.init) else { return nil }
  let path = json["profileImagePath"] as? String ?? ""
  return SharingUser(
    id: id, name: serverLine(json["name"] as? String), email: serverLine(json["email"] as? String),
    avatarColor: json["avatarColor"] as? String ?? "primary", hasPicture: !path.isEmpty,
    pictureChangedAt: (json["profileChangedAt"] as? String).flatMap(serverMillis) ?? 0)
}

extension ServerFacts {
  /// A Gallery server from 5.5.0 makes links of a space (`spaceId`) that cover other members' photos.
  public var knowsSpaceLinks: Bool {
    guard let version else { return false }
    return capabilities.contains(.sharedSpaces) && version >= ServerVersion(5, 5, 0)
  }
}
