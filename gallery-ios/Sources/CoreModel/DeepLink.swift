import Foundation

public enum DeepLink: Hashable, Sendable {
  case open(Route)
  /// Sign in first, then go there.
  case needsSession(Route)
  case unsupported
}

/// Same links as the Flutter app's `DeepLinkService.handleScheme`: the destination is the URI's host, its id a query
/// parameter. Whether the id exists is for the destination to find out. The preview registers only its own scheme
///; the others are parsed so that they work once this app may have them. A web address is followed only
/// on the two hosts both apps claim, or on the signed-in server's own address: a link to another server is not this
/// account's, whatever its path says.
public enum DeepLinkParser {
  private static let schemes: Set<String> = ["immich", "noodle-gallery", "noodle-gallery-preview"]

  /// `server` is the signed-in session's address, ending in `/api`.
  public static func parse(_ link: String, signedIn: Bool, server: String? = nil) -> DeepLink {
    guard let route = route(link, server: signedIn ? server : nil) else { return .unsupported }
    return signedIn ? .open(route) : .needsSession(route)
  }

  private static func route(_ link: String, server: String?) -> Route? {
    // Without the flag, what is no link (a stray "|") is repaired, and a repaired link is not the one that was sent.
    guard let parts = URLComponents(string: link, encodingInvalidCharacters: false),
          let scheme = parts.scheme?.lowercased() else { return nil }
    if scheme == "https" || scheme == "http" {
      if scheme == "https", let route = WebLink.route(host: parts.host ?? "", path: parts.path) { return route }
      guard let server, let below = WebLink.below(parts, server: server) else { return nil }
      return WebLink.serverRoute(below, query: query(parts.percentEncodedQuery))
    }
    guard schemes.contains(scheme) else { return nil }
    let query = query(parts.percentEncodedQuery)
    let id = query["id"].flatMap { RemoteId($0) }
    switch parts.host?.lowercased() {
    // A memory link without an id opens today's lane; with one that is no id it opens nothing.
    case "memory": return query["id"] == nil ? .memory() : id.map { .memory($0) }
    // Within a collection a widget names (`in=album:<id>`); one this build does not know opens the photo alone, as before.
    case "asset": return id.map { .asset($0, within: query["in"].flatMap(PhotoCollection.init(identity:))) }
    case "album": return id.map { .album($0) }
    case "space": return id.map { .space($0) }
    // Somebody of a Space has an id of the Space's: with a space that is no id, nothing opens rather than someone else.
    // Without an id, the People page (the Birthdays widget's); with one that is no id, nothing.
    case "people":
      if query["id"] == nil, query["space"] == nil { return .people() }
      guard let id else { return nil }
      guard let space = query["space"] else { return .person(id) }
      return RemoteId(space).map { .spacePerson(id, space: $0) }
    case "activity": return query["albumId"].flatMap { RemoteId($0) }.map { .albumActivity($0) }
    // The widgets' own (`specs/2026-12-15-native-widgets-design.md`, "Deep links").
    case "backup": return query["now"] == "1" ? .backUpNow : .backup
    // On a queue where one is named that the overview has; any other opens Cleanup.
    case "cleanup":
      guard let queue = query["queue"].flatMap(CleanupQueue.init(rawValue:)), CleanupQueue.quickWins.contains(queue) else { return .cleanup }
      return .cleanupQueue(queue)
    case "search": return .search
    case "spaces": return .spaces
    default: return nil
    }
  }

  /// The last of a repeated parameter wins, as in Dart's `Uri.queryParameters`.
  static func query(_ raw: String?) -> [String: String] {
    var out: [String: String] = [:]
    for pair in (raw ?? "").split(separator: "&") {
      let halves = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
      out[decode(halves[0])] = halves.count > 1 ? decode(halves[1]) : ""
    }
    return out
  }

  private static func decode(_ text: Substring) -> String {
    String(text.replacing("+", with: " ")).removingPercentEncoding ?? String(text)
  }
}
