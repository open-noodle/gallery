import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// The server's half of Gallery's notifications: check-in, the account's settings, its unread rows and marking them read. Rows and
/// spaces are read by hand: a row of another form, or a field an older server leaves out, takes nothing else with it.
public struct NotificationCalls: Sendable {
  private let transport: any HTTPTransport
  private let api: NotificationsAPI

  public init(transport: any HTTPTransport) {
    self.transport = transport
    api = NotificationsAPI(ApiCaller(transport))
  }

  /// Says this session's device is here, and what the system lets it show. Returns when it registered, as far as the answer says.
  public func checkIn(_ permission: NoticePermission) async throws -> Int64? {
    let sent: DTO.NotificationDevicePermission = switch permission {
    case .allowed: .allowed
    case .provisional: .provisional
    case .notAsked, .denied: .denied
    }
    let answer = try await api.checkInNotificationDevice(body: DTO.NotificationDeviceCheckInDto(permission: sent, platform: .ios))
    return serverMillis(answer.registeredAt)
  }

  public func preferences() async throws -> [NoticePreference] { Self.preferences(try await api.getNotificationPreferences()) }

  public func set(_ values: [String: String]) async throws -> [NoticePreference] {
    Self.preferences(try await api.updateNotificationPreferences(body: DTO.NotificationPreferencesUpdateDto(values: values)))
  }

  private static func preferences(_ answer: DTO.NotificationPreferencesResponseDto) -> [NoticePreference] {
    answer.kinds.map { NoticePreference(kind: $0.kind, value: $0.value, allowed: $0.allowedValues, standard: $0.default) }
  }

  /// The account's unread Gallery rows of the kinds this version knows.
  public func unread() async throws -> [NoticeRow] {
    let data = try await transport.execute(ApiRequest(method: "GET", path: ["notifications"], query: [("type", ["Custom"]), ("unread", ["true"])]))
    guard let list = parsedJSON(data) as? [Any] else { throw AppError.bug(NoNoticeList()) }
    return list.compactMap { ($0 as? [String: Any]).flatMap(Self.row) }
  }

  struct NoNoticeList: Error {}

  static func row(_ json: [String: Any]) -> NoticeRow? {
    guard let id = json["id"] as? String, (json["readAt"] as? String) == nil,
          let created = (json["createdAt"] as? String).flatMap(serverMillis),
          let data = json["data"] as? [String: Any], let gallery = data["gallery"] as? [String: Any],
          number(gallery["v"]) == 1, let kind = (gallery["kind"] as? String).flatMap(NoticeKind.init(rawValue:)) else { return nil }
    let title = ServerText.line(json["title"] as? String ?? "")
    let expires = (gallery["expiresAt"] as? String).flatMap(serverMillis)
    func text(_ name: String) -> String? { (gallery[name] as? String).map(ServerText.line).flatMap { $0.isEmpty ? nil : $0 } }
    func remote(_ name: String) -> RemoteId? { (gallery[name] as? String).flatMap { RemoteId($0) } }
    func count(_ name: String) -> Int? { number(gallery[name]).map { Int(clamping: max($0, 0)) } }
    func row(_ target: NoticeTarget, _ wording: NoticeWording?, actors: [String] = []) -> NoticeRow {
      NoticeRow(
        id: id, kind: kind, createdAt: created, expiresAt: expires, target: target, wording: wording ?? .server(title), actorIds: actors
      )
    }
    switch kind {
    case .spaceNewAssets:
      guard let space = remote("spaceId") else { return nil }
      let actors = ((gallery["actorIds"] as? [Any]) ?? []).compactMap { $0 as? String }
      let names = ((gallery["actorNames"] as? [Any]) ?? []).compactMap { ($0 as? String).map(ServerText.line) }.filter { !$0.isEmpty }
      let wording: NoticeWording? = if let name = text("spaceName"), let added = count("count"), !names.isEmpty {
        .newPhotos(actors: Array(names.prefix(3)), actorCount: max(count("actorCount") ?? 0, actors.count, 1), count: added, space: name)
      } else {
        nil
      }
      return row(.space(space), wording, actors: actors)
    case .spaceInvite:
      guard let space = remote("spaceId") else { return nil }
      let wording: NoticeWording? = if let name = text("spaceName"), let inviter = text("inviterName") {
        .invite(inviter: inviter, space: name)
      } else {
        nil
      }
      return row(.space(space), wording)
    case .memory:
      guard let memory = remote("memoryId") else { return nil }
      return row(.memory(memory), .memory(type: text("memoryType") ?? "", yearsAgo: count("yearsAgo"), count: count("assetCount") ?? 0))
    case .cleanup:
      return row(.cleanup, count("newCount").map { .cleanup(count: $0) })
    }
  }

  private static func number(_ value: Any?) -> Int64? {
    guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
    return Int64(exactly: number) ?? (number.doubleValue.isFinite ? Int64(clamping: Int(number.doubleValue)) : nil)
  }

  /// Upstream's `PUT /notifications`.
  public func markRead(_ rows: [String], at: Int64) async throws {
    try await api.updateNotifications(body: DTO.NotificationUpdateAllDto(ids: rows, readAt: .value(serverText(millis: at))))
  }

  // MARK: Spaces

  /// The viewer's own member row of each space says what they chose.
  public func spaces(viewer: RemoteId) async throws -> [SpaceNotice] {
    let data = try await transport.execute(ApiRequest(method: "GET", path: ["shared-spaces"]))
    guard let list = parsedJSON(data) as? [Any] else { throw AppError.bug(NoNoticeList()) }
    return list.compactMap { ($0 as? [String: Any]).flatMap { Self.space($0, viewer: viewer) } }
  }

  /// Throws `.gone` or `.forbidden` for a space that is not the viewer's (any more).
  public func space(_ id: RemoteId, viewer: RemoteId) async throws -> SpaceNotice? {
    let data = try await transport.execute(ApiRequest(method: "GET", path: ["shared-spaces", "\(id)"]))
    return (parsedJSON(data) as? [String: Any]).flatMap { Self.space($0, viewer: viewer) }
  }

  static func space(_ json: [String: Any], viewer: RemoteId) -> SpaceNotice? {
    guard let id = (json["id"] as? String).flatMap({ RemoteId($0) }) else { return nil }
    let me = ((json["members"] as? [Any]) ?? []).compactMap { $0 as? [String: Any] }.first { ($0["userId"] as? String).flatMap { RemoteId($0) } == viewer }
    let isOn = (me?["notifyNewAssets"] as? NSNumber).map(\.boolValue) ?? true
    let muted = (me?["notifyMutedUntil"] as? String).flatMap(serverMillis)
    return SpaceNotice(id: id, name: ServerText.line(json["name"] as? String ?? ""), isOn: isOn, mutedUntil: muted)
  }

  /// Null unmutes.
  public func setSpace(_ id: RemoteId, isOn: Bool?, mutedUntil: Int64??) async throws {
    var body = DTO.SharedSpaceMemberPreferencesDto(notifyNewAssets: isOn)
    if let mutedUntil { body.notifyMutedUntil = mutedUntil.map { .value(serverText(millis: $0)) } ?? .null }
    _ = try await transport.execute(ApiRequest(
      method: "PATCH", path: ["shared-spaces", "\(id)", "members", "me", "preferences"], body: try ApiCaller(transport).encode(body)
    ))
  }

  /// Throws `.gone` or `.forbidden` for one that is not the viewer's (any more).
  public func memoryExists(_ id: RemoteId) async throws {
    _ = try await transport.execute(ApiRequest(method: "GET", path: ["memories", "\(id)"]))
  }
}
