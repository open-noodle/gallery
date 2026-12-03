/// The Library's own lists of photos (20.3): what the database already has, so they open without the server.
public enum LibraryList: String, CaseIterable, Codable, Sendable {
  case favorites, videos, recentlyAdded, recentlyTaken, archive, trash
}
