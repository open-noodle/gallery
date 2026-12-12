import Foundation

/// What whoever made a link chooses about it (26.3). An empty text is none; `expiresAt` nil is never.
public struct LinkOptions: Hashable, Sendable, Codable {
  public var description: String
  public var password: String
  /// The custom address, `/s/<slug>`.
  public var slug: String
  /// Epoch milliseconds.
  public var expiresAt: Int64?
  public var allowUpload: Bool
  public var allowDownload: Bool
  public var showMetadata: Bool

  public init(
    description: String = "", password: String = "", slug: String = "", expiresAt: Int64? = nil, allowUpload: Bool = false,
    allowDownload: Bool = true, showMetadata: Bool = true
  ) {
    self.description = description
    self.password = password
    self.slug = slug
    self.expiresAt = expiresAt
    self.allowUpload = allowUpload
    self.allowDownload = allowDownload
    self.showMetadata = showMetadata
  }

  /// An original shows everything about a photo, so there is no download without metadata (`shared_link_edit.page.dart`).
  public var mayDownload: Bool { allowDownload && showMetadata }

  /// A slug with blanks around it is another one.
  public var trimmed: LinkOptions {
    var o = self
    o.description = description.trimmingCharacters(in: .whitespacesAndNewlines)
    o.slug = slug.trimmingCharacters(in: .whitespacesAndNewlines)
    return o
  }
}

/// A link before it is made. With `space` it is made from there by one who may, and covers what the space shows; the last
/// `contributed` of `assets` are other members', which is said before it is made. How many an `album` holds only the server knows.
public struct LinkDraft: Hashable, Sendable, Codable {
  public var assets: [RemoteId]
  public var album: RemoteId?
  public var space: RemoteId?
  public var contributed: Int
  public var options: LinkOptions

  public init(
    assets: [RemoteId] = [], album: RemoteId? = nil, space: RemoteId? = nil, contributed: Int = 0, options: LinkOptions = LinkOptions()
  ) {
    self.assets = assets
    self.album = album
    self.space = space
    self.contributed = contributed
    self.options = options
  }

  /// Of what is on the server among `photos` (id and owner). In a space the viewer's own come first and others' are counted
  /// (`share_link.action.dart`); elsewhere the order stays and nothing is counted.
  public static func of(_ photos: [(id: RemoteId?, owner: RemoteId?)], viewer: RemoteId?, space: RemoteId? = nil) -> LinkDraft {
    let remote = photos.compactMap { p in p.id.map { (id: $0, owner: p.owner) } }
    guard let space else { return LinkDraft(assets: remote.map(\.id)) }
    let own = remote.filter { $0.owner == viewer }, others = remote.filter { $0.owner != viewer }
    return LinkDraft(assets: (own + others).map(\.id), space: space, contributed: others.count)
  }
}

/// A link of the viewer's, as the server has it. Nobody else sees this, its password included.
public struct SharedLink: Hashable, Sendable, Identifiable, Codable {
  public let id: RemoteId
  public var key: String
  public var isOfAlbum: Bool
  public var albumName: String?
  /// Nil where it has none, or it is not known.
  public var photos: Int?
  public var thumbnail: RemoteId?
  public var options: LinkOptions
  public var createdAt: Int64

  public init(
    id: RemoteId, key: String, isOfAlbum: Bool = false, albumName: String? = nil, photos: Int? = nil, thumbnail: RemoteId? = nil,
    options: LinkOptions = LinkOptions(), createdAt: Int64 = 0
  ) {
    self.id = id
    self.key = key
    self.isOfAlbum = isOfAlbum
    self.albumName = albumName
    self.photos = photos
    self.thumbnail = thumbnail
    self.options = options
    self.createdAt = createdAt
  }

  public func isExpired(now: Int64) -> Bool { options.expiresAt.map { $0 <= now } ?? false }

  public func address(server: String, externalDomain: String?) -> String {
    linkAddress(key: key, slug: options.slug, server: server, externalDomain: externalDomain)
  }
}

/// The server's external domain for links where the administrator has set one, else the server's own address
/// (`shared_link_item.dart`, `getServerUrl`).
public func linkAddress(key: String, slug: String?, server: String, externalDomain: String?) -> String {
  let domain = externalDomain?.trimmingCharacters(in: .whitespaces)
  var base = (domain?.isEmpty == false ? domain! : server)
  while base.hasSuffix("/") { base.removeLast() }
  let path = (slug ?? "").isEmpty ? "/share/\(key)" : "/s/\(slug!)"
  return serverLine(base + path)
}

/// The server's only other trouble with a link it would otherwise take, and the words it says it with.
public func isSlugTaken(_ error: AppError?) -> Bool {
  if case let .validation(text) = error { return text == "Failed to save shared link" }
  return false
}

/// What has to be said before a link of a draft is made, and whether it can be (`shared_link_edit_consent_test.dart`).
public enum LinkWarning: Hashable, Sendable {
  /// Other members' photos become public with it.
  case contributed(Int)
  /// The same, and only the server knows how many.
  case contributedToAlbum
  /// This server leaves other members' photos out.
  case othersLeftOut(Int)
  /// And then nothing remains.
  case nothingOwned

  public static func of(_ draft: LinkDraft, knowsSpaceLinks: Bool) -> LinkWarning? {
    guard draft.space != nil else { return nil }
    if draft.album != nil { return knowsSpaceLinks ? .contributedToAlbum : nil }
    if draft.contributed == 0 { return nil }
    if knowsSpaceLinks { return .contributed(draft.contributed) }
    return draft.contributed < draft.assets.count ? .othersLeftOut(draft.contributed) : .nothingOwned
  }
}

/// How long a link is still good for, in the largest unit of which there is one; more than half a day more is another day
/// (`shared_link_item.dart`).
public enum Expiry: Hashable, Sendable {
  case never, expired
  case days(Int), hours(Int), minutes(Int), seconds(Int)

  public static func of(_ expiresAt: Int64?, now: Int64) -> Expiry {
    guard let expiresAt else { return .never }
    let left = expiresAt - now
    if left <= 0 { return .expired }
    let days = left / 86_400_000, hours = left / 3_600_000, minutes = left / 60_000
    if days > 0 { return .days(Int(days + (hours % 24 > 12 ? 1 : 0))) }
    if hours > 0 { return .hours(Int(hours)) }
    if minutes > 0 { return .minutes(Int(minutes)) }
    return .seconds(max(1, Int(left / 1000)))
  }
}

/// The choices of when a link expires (`shared_link_edit.page.dart`).
public enum ExpiryPreset: CaseIterable, Hashable, Sendable {
  case never, halfHour, hour, sixHours, day, week, month, quarter, year

  public var millis: Int64? {
    switch self {
    case .never: nil
    case .halfHour: 30 * 60_000
    case .hour: 3_600_000
    case .sixHours: 6 * 3_600_000
    case .day: 86_400_000
    case .week: 7 * 86_400_000
    case .month: 30 * 86_400_000
    case .quarter: 90 * 86_400_000
    case .year: 365 * 86_400_000
    }
  }

  public func expiresAt(now: Int64) -> Int64? { millis.map { now + $0 } }
}

/// A chosen time, never in the past: what has passed of today is now.
public func expiryChosen(_ chosen: Int64, now: Int64) -> Int64 { max(chosen, now) }

/// How long ago something was said, for the activity page.
public enum Ago: Hashable, Sendable {
  case now
  case minutes(Int), hours(Int), days(Int)
  /// So long ago that the day says more.
  case date

  /// What is said to come later than now has just happened: clocks differ.
  public static func of(_ at: Int64, now: Int64) -> Ago {
    let since = now - at
    if since < 60_000 { return .now }
    if since < 3_600_000 { return .minutes(Int(since / 60_000)) }
    if since < 86_400_000 { return .hours(Int(since / 3_600_000)) }
    if since < 7 * 86_400_000 { return .days(Int(since / 86_400_000)) }
    return .date
  }
}
