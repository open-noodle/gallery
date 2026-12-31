import CoreAPI
import CoreDB
import CoreHTTP
import CoreModel
import Foundation

/// What asks the server about spaces and changes them there. Read by hand, like a sync: older servers leave fields out, and what
/// one leaves out is nil.
struct SpaceServer: Sendable {
  let transport: any HTTPTransport

  // MARK: Reading

  func spaces() async throws -> [SpaceNews] {
    guard let list = parsedJSON(try await call("GET", ["shared-spaces"])) as? [Any] else { throw AppError.unreachable }
    return list.compactMap { JSONObject($0).flatMap { Self.news(Payload($0)) } }
  }

  func space(_ id: RemoteId) async throws -> SpaceNews {
    guard let json = JSONObject(parsing: try await call("GET", ["shared-spaces", "\(id)"])), let news = Self.news(Payload(json)) else {
      throw AppError.unreachable
    }
    return news
  }

  static func news(_ p: Payload) -> SpaceNews? {
    guard let id = p.idOrNil("id"), let createdBy = p.idOrNil("createdById") else { return nil }
    let created = p.timeOrNil("createdAt") ?? 0
    let management = p.objectOrNil("memberManagement").map { m in
      let block = Payload(m)
      return MemberManagement(
        editorsCanAddMembers: block.boolOrNil("editorsCanAddMembers"), editorsCanChangeRoles: block.boolOrNil("editorsCanChangeRoles"),
        serverEditorsCanAddMembers: block.bool("serverEditorsCanAddMembers"), serverEditorsCanChangeRoles: block.bool("serverEditorsCanChangeRoles"),
        canAddMembers: block.bool("canAddMembers"), canChangeRoles: block.bool("canChangeRoles")
      )
    }
    return SpaceNews(
      id: id, name: ServerText.line(p.text("name")), createdBy: createdBy, description: p.textOrNil("description"), color: p.textOrNil("color"),
      createdAt: created, updatedAt: p.timeOrNil("updatedAt") ?? created, lastActivityAt: p.timeOrNil("lastActivityAt"),
      photos: p.intOrNil("assetCount").map { Int(clamping: $0) }, albums: p.intOrNil("albumCount").map { Int(clamping: $0) },
      members: p.objects("members").compactMap(member), newPhotos: p.intOrNil("newAssetCount").map { Int(clamping: $0) },
      lastContributor: p.objectOrNil("lastContributor").flatMap { Payload($0).textOrNil("name") }.map(ServerText.line),
      hasPeople: p.boolOrNil("faceRecognitionEnabled"), management: management
    )
  }

  private static func member(_ p: Payload) -> SpaceNews.Member? {
    guard let user = p.idOrNil("userId") else { return nil }
    let preferences = MemberPreference.allCases.compactMap { choice in p.boolOrNil(choice.rawValue).map { (choice, $0) } }
    return SpaceNews.Member(
      user: user, name: ServerText.line(p.text("name")), email: p.text("email"), role: p.textOrNil("role"), color: p.text("avatarColor", "primary"),
      joinedAt: p.timeOrNil("joinedAt") ?? 0, showsInTimeline: p.bool("showInTimeline", true),
      preferences: Dictionary(uniqueKeysWithValues: preferences)
    )
  }

  // MARK: Changing

  /// Nil when it is made and the answer cannot be read: the next sync says what it is.
  /// A server before the color was taken here makes it the primary one; the edit sheet can change it then.
  func create(_ name: String, _ description: String, _ color: SpaceColor? = nil) async throws -> NewSpace? {
    var body: [String: Any] = ["name": name]
    if !description.isEmpty { body["description"] = description }
    if let color { body["color"] = "\(color)" }
    guard let json = JSONObject(parsing: try await call("POST", ["shared-spaces"], body)) else { return nil }
    let p = Payload(json)
    guard let id = p.idOrNil("id"), let created = p.timeOrNil("createdAt") else { return nil }
    return NewSpace(
      id: id, name: p.text("name", name), description: p.textOrNil("description"), color: p.textOrNil("color") ?? color.map { "\($0)" },
      hasPeople: p.bool("faceRecognitionEnabled", true), hasPets: p.bool("petsEnabled", true), createdAt: created,
      updatedAt: p.timeOrNil("updatedAt") ?? created
    )
  }

  /// Only what is given is sent: the server takes every field as a change.
  func edit(_ space: RemoteId, _ edit: SpaceEdit) async throws {
    var body: [String: Any] = [:]
    body["name"] = edit.name
    body["description"] = edit.description
    body["color"] = edit.color.map { "\($0)" }
    // The crop is left out: the server puts it back to the middle for a new cover, as it does for the web's.
    body["thumbnailAssetId"] = edit.cover?.description
    try await call("PATCH", ["shared-spaces", "\(space)"], body)
  }

  /// Nil goes as null: back to the server's default. A server that does not know the setting takes it and does nothing.
  func permit(_ space: RemoteId, _ permission: MemberPermission, _ allowed: Bool?) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)"], [permission.rawValue: allowed.map { $0 as Any } ?? NSNull()])
  }

  func delete(_ space: RemoteId) async throws { try await call("DELETE", ["shared-spaces", "\(space)"]) }

  func viewed(_ space: RemoteId) async throws { try await call("PATCH", ["shared-spaces", "\(space)", "view"]) }

  func showInTimeline(_ space: RemoteId, _ show: Bool) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "members", "me", "timeline"], ["showInTimeline": show])
  }

  /// The sender's own row, whatever their role.
  func prefer(_ space: RemoteId, _ preference: MemberPreference, _ on: Bool) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "members", "me", "preferences"], [preference.rawValue: on])
  }

  /// As a viewer, as the Flutter app adds them. Returns the role and when they joined, as far as the answer says.
  func addMember(_ space: RemoteId, _ user: RemoteId) async throws -> (role: String, joinedAt: Int64?) {
    let data = try await call("POST", ["shared-spaces", "\(space)", "members"], ["userId": "\(user)", "role": "viewer"])
    let p = JSONObject(parsing: data).map { Payload($0) }
    return (p?.textOrNil("role") ?? "viewer", p?.timeOrNil("joinedAt"))
  }

  func removeMember(_ space: RemoteId, _ user: RemoteId) async throws { try await call("DELETE", ["shared-spaces", "\(space)", "members", "\(user)"]) }

  func setRole(_ space: RemoteId, _ user: RemoteId, _ role: SpaceRole) async throws {
    try await call("PATCH", ["shared-spaces", "\(space)", "members", "\(user)"], ["role": role.rawValue])
  }

  /// All or nothing: one photo that is not the sender's to share fails the request.
  func add(_ assets: [RemoteId], to space: RemoteId) async throws {
    try await call("POST", ["shared-spaces", "\(space)", "assets"], ["assetIds": assets.map(\.description)])
  }

  /// Those it removed. Nil from a server that does not say which.
  func remove(_ assets: [RemoteId], from space: RemoteId) async throws -> [RemoteId]? {
    let data = try await call("DELETE", ["shared-spaces", "\(space)", "assets"], ["assetIds": assets.map(\.description)])
    return (parsedJSON(data) as? [Any])?.compactMap { ($0 as? String).flatMap { RemoteId($0) } }
  }

  /// The names of the albums of the space that hold `assets`, once each.
  func albumsHolding(_ assets: [RemoteId], in space: RemoteId) async throws -> [String] {
    let data = try await call("POST", ["shared-spaces", "\(space)", "assets", "linked-albums"], ["assetIds": assets.map(\.description)])
    guard let list = parsedJSON(data) as? [Any] else { throw AppError.unreachable }
    var seen = Set<String>()
    return list.compactMap { JSONObject($0).map { ServerText.line(Payload($0).text("albumName")) } }.filter { !$0.isEmpty && seen.insert($0).inserted }
  }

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

extension Payload {
  /// Nil where it is absent, null or not a truth value: the two settings tell null (the server's default) from false.
  fileprivate func boolOrNil(_ name: String) -> Bool? {
    let yes = bool(name, true), no = bool(name, false)
    return yes == no ? yes : nil
  }
}
