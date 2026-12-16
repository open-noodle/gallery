/// Destinations, saved as ids so a stack survives the app being ended. Later slices add theirs.
public enum Route: Hashable, Codable, Sendable {
  case connect
  case settings
  case preferenceSettings
  case gridSettings
  case pictureCacheSettings
  case languageSettings
  case advancedSettings
  case headerSettings(origin: String)
  /// Automatic URL switching: the addresses of the session's server.
  case networkingSettings
  case logs
  // Settings of 29.
  case viewerSettings
  case notificationSettings
  case syncStatus
  case whatsNew
  /// `album` carries the likes and comments of an album link: its page goes under the photo. `within` opens the photo among
  /// that collection's photos, so that one outside the main timeline opens too (a widget's photo of an album or a Space).
  case asset(RemoteId, album: RemoteId? = nil, within: PhotoCollection? = nil)
  case album(RemoteId)
  case albumActivity(RemoteId)
  case space(RemoteId)
  /// A space's albums, at the top or in one of its folders.
  case spaceAlbums(RemoteId, folder: RemoteId? = nil)
  case spaceAlbum(RemoteId, album: RemoteId)
  case person(RemoteId)
  /// Nil is today's lane.
  case memory(RemoteId? = nil)
  /// All of them.
  case memories
  // Pages of the Library and what they lead to. A path saved with one of them by a later version is dropped by an earlier one.
  case albums
  case spaces
  /// The Library's first page, opened from the account sheet when the bar does not have it.
  case library
  /// Everybody; with a space, its people.
  case people(space: RemoteId? = nil)
  case spacePerson(RemoteId, space: RemoteId)
  case places
  case place(String)
  case map
  /// The map open street close where a photo or a place is (`MapPage`'s `at`).
  case mapAt(latitude: Double, longitude: Double)
  case sharedLinks
  case sharedLink(RemoteId)
  case partners
  case partner(RemoteId)
  case backup
  /// The backup sheet, with a run started (the Backup widget's and control's Back up now).
  case backUpNow
  /// The Library's search with its field ready, from a link: search is a button of the bar, not a page.
  case search
  /// Its pages have a stack of their own.
  case cleanup
  /// Cleanup on one of its queues (the Cleanup widget's rows).
  case cleanupQueue(CleanupQueue)
  /// It always opens closed, with the question for the PIN.
  case lockedFolder
  /// A folder of the server's files by its path, "/" being the top.
  case folder(String)
  /// One of the Library's own lists.
  case photoList(LibraryList)
  /// The albums of the photo library, and one of them by its local identifier.
  case deviceAlbums
  case deviceAlbum(String)
}

/// A collection a photo can be opened within, named as the widgets name their sources (`album:<id>`, `space:<id>`,
/// `person:<id>`, `space-person:<space>:<id>`).
public enum PhotoCollection: Hashable, Codable, Sendable {
  case album(RemoteId)
  case space(RemoteId)
  case person(RemoteId)
  case spacePerson(space: RemoteId, person: RemoteId)

  /// Nil for any other: a source this build does not know, or none at all.
  public init?(identity: String) {
    guard let collection = Self.parse(identity) else { return nil }
    self = collection
  }

  private static func parse(_ identity: String) -> PhotoCollection? {
    guard let colon = identity.firstIndex(of: ":") else { return nil }
    let rest = String(identity[identity.index(after: colon)...])
    switch identity[..<colon] {
    case "album": return RemoteId(rest).map { .album($0) }
    case "space": return RemoteId(rest).map { .space($0) }
    case "person": return RemoteId(rest).map { .person($0) }
    case "space-person":
      let parts = rest.split(separator: ":", omittingEmptySubsequences: false)
      guard parts.count == 2, let space = RemoteId(String(parts[0])), let person = RemoteId(String(parts[1])) else { return nil }
      return .spacePerson(space: space, person: person)
    default: return nil
    }
  }

  public var identity: String {
    switch self {
    case let .album(id): "album:\(id)"
    case let .space(id): "space:\(id)"
    case let .person(id): "person:\(id)"
    case let .spacePerson(space, person): "space-person:\(space):\(person)"
    }
  }
}
