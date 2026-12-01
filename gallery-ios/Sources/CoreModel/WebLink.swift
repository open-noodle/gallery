import Foundation

/// Links to the web pages both apps have claimed (31.3): what the path names, wherever in it that is. An asset under an album
/// opens with that album, so its likes and comments work.
enum WebLink {
  static let hosts: Set<String> = ["my.immich.app", "my.noodle.gallery"]

  static func route(host: String, path: String) -> Route? {
    guard hosts.contains(host.lowercased()) else { return nil }
    func id(after name: String) -> RemoteId? {
      path.ranges(of: "/\(name)/").lazy.compactMap { RemoteId(String(path[$0.upperBound...].prefix(36))) }.first
    }
    if let asset = id(after: "photos") { return .asset(asset, album: id(after: "albums")) }
    if let album = id(after: "albums") { return .album(album) }
    if let person = id(after: "people") { return .person(person) }
    return path == "/memory" ? .memory() : nil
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
