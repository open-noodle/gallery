import CoreModel

/// The user's tags, and which of their albums each is on (`GET /tags/albums`). The same tags as on photos; an album's are its
/// viewer's own, whoever's album it is (specs/2026-12-30-album-tags-design.md).
public struct AlbumTags: Hashable, Sendable {
  /// By path.
  public let tags: [PhotoTag]
  /// The albums each tag was put on, by tag.
  public let albums: [RemoteId: Set<RemoteId>]
  /// The albums each tag finds: its own and those of the tags below it.
  private let found: [RemoteId: Set<RemoteId>]

  public init(_ tags: [PhotoTag] = [], _ albums: [RemoteId: Set<RemoteId>] = [:]) {
    self.tags = tagChoices(tags, query: "").tags
    self.albums = albums
    let byPath = Dictionary(tags.map { ($0.value, $0.id) }) { a, _ in a }
    var found: [RemoteId: Set<RemoteId>] = [:]
    for tag in tags {
      guard let own = albums[tag.id], !own.isEmpty else { continue }
      var path = tag.value[...]
      while true {
        if let id = byPath[String(path)] { found[id, default: []].formUnion(own) }
        guard let slash = path.lastIndex(of: "/") else { break }
        path = path[..<slash]
      }
    }
    self.found = found
  }

  /// The tags put on this album itself.
  public func on(_ album: RemoteId) -> [PhotoTag] { tags.filter { albums[$0.id]?.contains(album) == true } }

  /// Those that find at least one of `albums`.
  public func choices(in albums: some Collection<RemoteId>) -> [PhotoTag] {
    let here = Set(albums)
    return tags.filter { tag in found[tag.id].map { !$0.isDisjoint(with: here) } ?? false }
  }

  public func finds(_ tag: RemoteId, _ album: RemoteId) -> Bool { found[tag]?.contains(album) == true }

  /// With `add` on the album and `remove` off it.
  public func changing(_ album: RemoteId, add: [PhotoTag], remove: [RemoteId]) -> AlbumTags {
    var albums = albums
    for tag in add { albums[tag.id, default: []].insert(album) }
    for tag in remove { albums[tag]?.remove(album) }
    return AlbumTags(tags + add.filter { new in !tags.contains { $0.id == new.id } }, albums)
  }
}

/// Which albums the user's tags are on.
public protocol AlbumTagsPort: Sendable {
  /// As the server last said them, for while it does not answer.
  func kept() async -> AlbumTags?
  /// Nil where there are none to show: the server does not know them, or the user has turned tags off.
  func read() async throws -> AlbumTags?
  /// Puts chosen and new tags on the album, or takes some off it, and says how it is then.
  func change(_ now: AlbumTags, _ album: RemoteId, add: [PhotoTag], new: [String], remove: [RemoteId]) async throws -> AlbumTags
}

public struct NoAlbumTags: AlbumTagsPort {
  public init() {}
  public func kept() async -> AlbumTags? { nil }
  public func read() async throws -> AlbumTags? { nil }
  public func change(_ now: AlbumTags, _: RemoteId, add _: [PhotoTag], new _: [String], remove _: [RemoteId]) async throws -> AlbumTags { now }
}
