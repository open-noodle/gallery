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
  case logs
  /// `album` carries the likes and comments of an album link.
  case asset(RemoteId, album: RemoteId? = nil)
  case album(RemoteId)
  case albumActivity(RemoteId)
  case space(RemoteId)
  /// A space's albums, at the top or in one of its folders (19).
  case spaceAlbums(RemoteId, folder: RemoteId? = nil)
  case spaceAlbum(RemoteId, album: RemoteId)
  case person(RemoteId)
  /// Nil is today's lane.
  case memory(RemoteId? = nil)
  /// All of them.
  case memories
}
