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
  /// `album` carries the likes and comments of an album link.
  case asset(RemoteId, album: RemoteId? = nil)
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
  /// Its pages have a stack of their own.
  case cleanup
  /// It always opens closed, with the question for the PIN.
  case lockedFolder
  /// A folder of the server's files by its path, "/" being the top.
  case folder(String)
  /// The tags of one level: the first, or those under a path.
  case tags(path: String? = nil)
  /// The photos of a tag and of those under it. Its ids are those known when it was opened, one per person who has the path.
  case tag(String, ids: [RemoteId])
  /// One of the Library's own lists.
  case photoList(LibraryList)
  /// The albums of the photo library, and one of them by its local identifier.
  case deviceAlbums
  case deviceAlbum(String)
}
