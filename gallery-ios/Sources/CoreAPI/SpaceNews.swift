import CoreModel
import Foundation

/// What the server says of a space beyond what it syncs (`GET /shared-spaces`), kept per account so that it is there without the
/// server. Written by the app and read back by it alone. What an older server leaves out is nil, and grants nothing.
public struct SpaceNews: Codable, Hashable, Sendable {
  public var id: RemoteId
  public var name: String
  public var description: String?
  public var color: String?
  public var createdBy: RemoteId
  public var createdAt: Int64
  public var updatedAt: Int64
  public var lastActivityAt: Int64?
  public var photos: Int?
  public var albums: Int?
  public var members: [Member]
  public var newPhotos: Int?
  public var lastContributor: String?
  public var hasPeople: Bool?
  public var management: MemberManagement?

  public struct Member: Codable, Hashable, Sendable {
    public var user: RemoteId
    public var name: String
    public var email: String
    /// As the server names it.
    public var role: String?
    public var color: String
    public var joinedAt: Int64
    public var showsInTimeline: Bool
    /// By `MemberPreference`'s names; one the server did not say is not here.
    public var preferences: [String: Bool]?

    public init(
      user: RemoteId, name: String, email: String = "", role: String?, color: String = "primary", joinedAt: Int64 = 0, showsInTimeline: Bool = true,
      preferences: [MemberPreference: Bool] = [:]
    ) {
      self.user = user
      self.name = name
      self.email = email
      self.role = role
      self.color = color
      self.joinedAt = joinedAt
      self.showsInTimeline = showsInTimeline
      self.preferences = Dictionary(uniqueKeysWithValues: preferences.map { ($0.key.rawValue, $0.value) })
    }
  }

  public init(
    id: RemoteId, name: String, createdBy: RemoteId, description: String? = nil, color: String? = nil, createdAt: Int64 = 0, updatedAt: Int64 = 0,
    lastActivityAt: Int64? = nil, photos: Int? = nil, albums: Int? = nil, members: [Member] = [], newPhotos: Int? = nil,
    lastContributor: String? = nil, hasPeople: Bool? = nil, management: MemberManagement? = nil
  ) {
    self.id = id
    self.name = name
    self.createdBy = createdBy
    self.description = description
    self.color = color
    self.createdAt = createdAt
    self.updatedAt = updatedAt
    self.lastActivityAt = lastActivityAt
    self.photos = photos
    self.albums = albums
    self.members = members
    self.newPhotos = newPhotos
    self.lastContributor = lastContributor
    self.hasPeople = hasPeople
    self.management = management
  }

  /// What `viewer` chose for themselves, as far as the server said it.
  func preferences(of viewer: RemoteId) -> [MemberPreference: Bool] {
    let said = members.first { $0.user == viewer }?.preferences ?? [:]
    return Dictionary(uniqueKeysWithValues: MemberPreference.allCases.compactMap { choice in said[choice.rawValue].map { (choice, $0) } })
  }

  /// The document of `ServerCache` that holds them all.
  public static let cacheKey = "shared-spaces"

  public static func encode(_ all: [SpaceNews]) -> String { (try? JSONEncoder().encode(all)).map { String(decoding: $0, as: UTF8.self) } ?? "[]" }

  /// Nothing, for what cannot be read: it is ours, and only an older version of the app could have written it otherwise.
  public static func decode(_ text: String?) -> [SpaceNews] {
    guard let text else { return [] }
    return (try? JSONDecoder().decode([SpaceNews].self, from: Data(text.utf8))) ?? []
  }
}

extension Space {
  /// What was synced, with what the server has said of it since. The sync wins where both know a thing: it is at least as new,
  /// and there without the server. A member whose account was not synced takes the server's words.
  public func with(_ news: SpaceNews?, viewer: RemoteId) -> Space {
    guard let news else { return self }
    var out = self
    out.newPhotos = news.newPhotos
    out.lastContributor = news.lastContributor
    out.management = news.management
    out.preferences = news.preferences(of: viewer)
    let said = Dictionary(news.members.map { ($0.user, $0) }) { a, _ in a }
    out.members = members.map { member in
      guard member.user.name.isEmpty, let one = said[member.id] else { return member }
      var named = member
      named.user = AlbumUser(id: member.id, name: one.name, email: one.email, color: one.color)
      return named
    }
    return out
  }
}

extension SpaceNews {
  /// One the server has and that has not been synced yet. Pictures come with the sync.
  public func unsynced(viewer: RemoteId) -> Space {
    var space = Space(id: id, name: name, createdBy: createdBy, createdAt: createdAt, updatedAt: updatedAt)
    space.description = description ?? ""
    space.color = SpaceColor(wire: color)
    space.lastActivityAt = lastActivityAt
    space.photos = photos ?? 0
    space.albums = albums ?? 0
    space.members = members.map {
      SpaceMember(AlbumUser(id: $0.user, name: $0.name, email: $0.email, color: $0.color), SpaceRole(wire: $0.role), joinedAt: $0.joinedAt, showsInTimeline: $0.showsInTimeline)
    }
    space.members = orderedMembers(space.members, createdBy: createdBy)
    space.hasPeople = hasPeople ?? true
    let mine = members.first { $0.user == viewer }
    space.role = spaceRole(createdBy: createdBy, member: SpaceRole(wire: mine?.role), viewer: viewer)
    space.showsInTimeline = mine?.showsInTimeline ?? true
    space.preferences = preferences(of: viewer)
    space.newPhotos = newPhotos
    space.lastContributor = lastContributor
    space.management = management
    space.isSynced = false
    return space
  }
}

/// Owners first, the creator among them; then by name, a name not known yet last; then by id, so that the order is the same in
/// every app.
public func orderedMembers(_ members: [SpaceMember], createdBy: RemoteId) -> [SpaceMember] {
  members.sorted { a, b in
    let ra = spaceRole(createdBy: createdBy, member: a.role, viewer: a.id), rb = spaceRole(createdBy: createdBy, member: b.role, viewer: b.id)
    if (ra == .owner) != (rb == .owner) { return ra == .owner }
    if a.user.name.isEmpty != b.user.name.isEmpty { return b.user.name.isEmpty }
    let order = utf16Order(a.user.name.lowercased(), b.user.name.lowercased())
    return order != 0 ? order < 0 : utf16Order("\(a.id)", "\(b.id)") < 0
  }
}
