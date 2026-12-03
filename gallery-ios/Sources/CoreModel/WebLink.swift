import Foundation

/// Links to the web pages both apps have claimed (31.3): what the path names, wherever in it that is. An asset under an album
/// opens with that album, so its likes and comments work.
enum WebLink {
  static let hosts: Set<String> = ["my.immich.app", "my.noodle.gallery"]

  static func route(host: String, path: String) -> Route? {
    guard hosts.contains(host.lowercased()) else { return nil }
    if let asset = id(after: "photos", in: path) { return .asset(asset, album: id(after: "albums", in: path)) }
    if let album = id(after: "albums", in: path) { return .album(album) }
    if let person = id(after: "people", in: path) { return .person(person) }
    return path == "/memory" ? .memory() : nil
  }

  private static func id(after name: String, in path: String) -> RemoteId? {
    path.ranges(of: "/\(name)/").lazy.compactMap { RemoteId(String(path[$0.upperBound...].prefix(36))) }.first
  }

  /// The path of `link` below the web address of `server` (its `/api` address), if the link is on that server: the same
  /// scheme, host and port, and a path inside the server's own. Nil for any other.
  static func below(_ link: URLComponents, server: String) -> String? {
    guard let home = URLComponents(string: server), let scheme = home.scheme?.lowercased(), scheme == link.scheme?.lowercased(),
          let host = home.host?.lowercased(), host == link.host?.lowercased(), link.user == nil, link.password == nil
    else { return nil }
    let port = { (port: Int?) in port ?? (scheme == "https" ? 443 : 80) }
    guard port(home.port) == port(link.port) else { return nil }
    var base = home.path.hasSuffix("/") ? String(home.path.dropLast()) : home.path
    if base.hasSuffix("/api") { base.removeLast(4) }
    let path = link.path
    guard base.isEmpty || path == base || path.hasPrefix(base + "/") else { return nil }
    return String(path.dropFirst(base.count))
  }

  /// The pages of the server's web app, as its routes name them: the same as `route`, and also its spaces and a memory by id.
  static func serverRoute(_ path: String, query: [String: String]) -> Route? {
    if let asset = id(after: "photos", in: path) { return .asset(asset, album: id(after: "albums", in: path)) }
    if let album = id(after: "albums", in: path) { return .album(album) }
    if let space = id(after: "spaces", in: path) { return .space(space) }
    if let person = id(after: "people", in: path) { return .person(person) }
    guard path == "/memory" else { return nil }
    return query["id"] == nil ? .memory() : query["id"].flatMap { RemoteId($0) }.map { .memory($0) }
  }
}

/// Where the web shows a photo opened from this surface (16.7), below the server's address.
public func webPath(of photo: RemoteId, on surface: ActionSurface) -> String {
  let page = switch surface {
  case .favorites: "/favorites"
  case .trash: "/trash"
  case .archive: "/archive"
  default: ""
  }
  return "\(page)/photos/\(photo)"
}
