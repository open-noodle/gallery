import CoreModel
import Foundation

// The widgets' shelf (35). The extension holds no token and asks no server: the app writes what the widgets may show, already
// decoded, scaled and written again, with what to say and where a tap goes. Nothing the extension reads can be more than this.

/// What one widget can show: the photos of all, of favorites, of today's memories or of one album.
public enum ShelfKey: Hashable, Sendable, Codable {
  case all, favorites, memories
  case album(RemoteId)

  public var name: String {
    switch self {
    case .all: "all"
    case .favorites: "favorites"
    case .memories: "memories"
    case let .album(id): "album:\(id)"
    }
  }

  public init?(name: String) {
    switch name {
    case "all": self = .all
    case "favorites": self = .favorites
    case "memories": self = .memories
    default:
      guard name.hasPrefix("album:"), let id = RemoteId(String(name.dropFirst(6))) else { return nil }
      self = .album(id)
    }
  }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.singleValueContainer()
    guard let key = ShelfKey(name: try box.decode(String.self)) else {
      throw DecodingError.dataCorruptedError(in: box, debugDescription: "no shelf")
    }
    self = key
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.singleValueContainer()
    try box.encode(name)
  }
}

/// Where a tap on a photo goes: the photo, or the memory it is in.
public enum ShelfLink: Hashable, Sendable, Codable {
  case photo(RemoteId)
  case memory(RemoteId)

  /// The scheme the app registers, which the widget's bundle names (`DeepLinkScheme`, from the build's identity): the preview
  /// answers only its own, the real app the public one (spec, finding 13). `DeepLinkParser` reads both as Flutter's links.
  public static func scheme(info: [String: Any]) -> String {
    (info["DeepLinkScheme"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "noodle-gallery-preview"
  }

  public var url: URL? { url(scheme: Self.scheme(info: Bundle.main.infoDictionary ?? [:])) }

  public func url(scheme: String) -> URL? {
    switch self {
    case let .photo(id): URL(string: "\(scheme)://asset?id=\(id)")
    case let .memory(id): URL(string: "\(scheme)://memory?id=\(id)")
    }
  }
}

public struct ShelfPhoto: Hashable, Sendable, Codable {
  public var id: RemoteId
  /// In the shelf's folder.
  public var file: String
  /// A memory's title; nil elsewhere.
  public var caption: String?
  public var link: ShelfLink

  public init(id: RemoteId, file: String, caption: String? = nil, link: ShelfLink) {
    self.id = id
    self.file = file
    self.caption = caption
    self.link = link
  }
}

public struct ShelfSet: Hashable, Sendable, Codable {
  public var photos: [ShelfPhoto]
  /// Some could not be fetched (the server did not answer); with none at all, the widget says so.
  public var isIncomplete: Bool

  public init(_ photos: [ShelfPhoto], isIncomplete: Bool = false) {
    self.photos = photos
    self.isIncomplete = isIncomplete
  }
}

public struct ShelfAlbum: Hashable, Sendable, Codable {
  public var id: RemoteId
  public var name: String

  public init(id: RemoteId, name: String) {
    self.id = id
    self.name = name
  }
}

/// All that is written, at once.
public struct Shelf: Hashable, Sendable, Codable {
  public static let currentFormat = 1
  public var format = Shelf.currentFormat
  /// Epoch milliseconds.
  public var writtenAt: Int64
  public var sets: [String: ShelfSet]
  /// Those a widget may be set to, whether their photos are here or not.
  public var albums: [ShelfAlbum]

  public init(writtenAt: Int64, sets: [ShelfKey: ShelfSet] = [:], albums: [ShelfAlbum] = []) {
    self.writtenAt = writtenAt
    self.sets = Dictionary(uniqueKeysWithValues: sets.map { ($0.key.name, $0.value) })
    self.albums = albums
  }

  public subscript(key: ShelfKey) -> ShelfSet? {
    get { sets[key.name] }
    set { sets[key.name] = newValue }
  }

  public var files: Set<String> { Set(sets.values.flatMap { $0.photos.map(\.file) }) }
}

/// How much there may be. A widget's memory is 30 MB (spec 9), and the shelf is in every backup of the group's folder unless
/// excluded, so it is small.
public struct ShelfBounds: Hashable, Sendable {
  /// Photos of one set: a widget shows one every 20 minutes, 12 of them as Flutter's memories widget does.
  public var perSet = 12
  /// Albums whose photos are kept: those widgets were set to most recently.
  public var albums = 4
  /// Albums a widget can be set to.
  public var listed = 500
  public var nameLength = 200
  /// Shorter side of a picture in pixels, which fills a large widget on the largest phone; the longer is cut at `longest`.
  public var side = 1000
  public var longest = 2000
  public var bytesPerPicture = 1_000_000
  public var bytes = 40_000_000
  /// A widget that asked for an album this long ago no longer counts (it was removed, or set to another).
  public var wishAge: Int64 = 14 * 86_400_000

  public init() {}
  public static let standard = ShelfBounds()
}
