import Foundation

public enum DeepLink: Hashable, Sendable {
  case open(Route)
  /// Sign in first, then go there.
  case needsSession(Route)
  case unsupported
}

/// Same links as the Flutter app's `DeepLinkService.handleScheme`: the destination is the URI's host, its id a query
/// parameter. Whether the id exists is for the destination to find out. The preview registers only its own scheme
/// (spec, finding 13); the others are parsed so that they work once this app may have them.
public enum DeepLinkParser {
  private static let schemes: Set<String> = ["immich", "noodle-gallery", "noodle-gallery-preview"]

  public static func parse(_ link: String, signedIn: Bool) -> DeepLink {
    guard let route = route(link) else { return .unsupported }
    return signedIn ? .open(route) : .needsSession(route)
  }

  private static func route(_ link: String) -> Route? {
    // Without the flag, what is no link (a stray "|") is repaired, and a repaired link is not the one that was sent.
    guard let parts = URLComponents(string: link, encodingInvalidCharacters: false),
          let scheme = parts.scheme?.lowercased() else { return nil }
    if scheme == "https" { return WebLink.route(host: parts.host ?? "", path: parts.path) }
    guard schemes.contains(scheme) else { return nil }
    let query = query(parts.percentEncodedQuery)
    let id = query["id"].flatMap { RemoteId($0) }
    switch parts.host?.lowercased() {
    // A memory link without an id opens today's lane; with one that is no id it opens nothing.
    case "memory": return query["id"] == nil ? .memory() : id.map { .memory($0) }
    case "asset": return id.map { .asset($0) }
    case "album": return id.map { .album($0) }
    case "space": return id.map { .space($0) }
    case "people": return id.map { .person($0) }
    case "activity": return query["albumId"].flatMap { RemoteId($0) }.map { .albumActivity($0) }
    default: return nil
    }
  }

  /// The last of a repeated parameter wins, as in Dart's `Uri.queryParameters`.
  private static func query(_ raw: String?) -> [String: String] {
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
