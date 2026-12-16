import CoreModel
import Foundation

// The widgets' shelf. The extension holds no token and asks no server: the app writes what the widgets may show, already
// decoded, scaled and written again, with what to say and where a tap goes. Nothing the extension reads can be more than this.
//
// Format 2 is the last breaking one (`specs/2026-12-15-native-widgets-design.md`, "Shelf format 2"): after it only optional
// fields, sections and set keys are added, and an item a reader cannot read (an enum case it does not know, a field of the
// wrong type) is skipped on its own, never the whole file.

/// A set of photos on the shelf: of all, of favorites, of today's memories, or of a collection.
public enum ShelfKey: Hashable, Sendable, Codable {
  case all, favorites, memories
  case album(RemoteId)
  case space(RemoteId)
  case person(RemoteId)
  case spacePerson(space: RemoteId, person: RemoteId)

  /// Its source's identity.
  public var name: String { source.identity }

  public var source: WidgetSource {
    switch self {
    case .all: .all
    case .favorites: .favorites
    case .memories: .memories
    case let .album(id): .album(id)
    case let .space(id): .space(id)
    case let .person(id): .person(id)
    case let .spacePerson(space, person): .spacePerson(space: space, person: person)
    }
  }

  public init?(name: String) {
    guard let key = WidgetSource(identity: name).shelfKey else { return nil }
    self = key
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

/// Where a tap goes: a deep link without its scheme (`asset?id=…`, `memory?id=…`). A widget opens any of them without knowing
/// its kind.
public struct ShelfLink: Hashable, Sendable, Codable {
  public var path: String

  public init(path: String) { self.path = path }

  public static func photo(_ id: RemoteId) -> ShelfLink { ShelfLink(path: "asset?id=\(id)") }
  public static func memory(_ id: RemoteId) -> ShelfLink { ShelfLink(path: "memory?id=\(id)") }

  /// The scheme the app registers, which the widget's bundle names (`DeepLinkScheme`, from the build's identity): the preview
  /// answers only its own, the real app the public one. `DeepLinkParser` reads both as Flutter's links.
  public static func scheme(info: [String: Any]) -> String {
    (info["DeepLinkScheme"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "noodle-gallery-preview"
  }

  public var url: URL? { url(scheme: Self.scheme(info: Bundle.main.infoDictionary ?? [:])) }

  public func url(scheme: String) -> URL? { URL(string: "\(scheme)://\(path)") }

  public init(from decoder: any Decoder) throws {
    if let box = try? decoder.singleValueContainer(), let path = try? box.decode(String.self) {
      guard !path.isEmpty, !path.contains("://") else {
        throw DecodingError.dataCorruptedError(in: box, debugDescription: "not a link")
      }
      self.path = path
      return
    }
    // Format 1: Swift's own encoding of the enum it was, `{"photo":{"_0":id}}` or `{"memory":{"_0":id}}`.
    let cases = try decoder.container(keyedBy: AnyKey.self)
    if let photo = try? cases.nestedContainer(keyedBy: AnyKey.self, forKey: AnyKey("photo")) {
      self = .photo(try photo.decode(RemoteId.self, forKey: AnyKey("_0")))
    } else if let memory = try? cases.nestedContainer(keyedBy: AnyKey.self, forKey: AnyKey("memory")) {
      self = .memory(try memory.decode(RemoteId.self, forKey: AnyKey("_0")))
    } else {
      throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "a link of another kind"))
    }
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.singleValueContainer()
    try box.encode(path)
  }
}

/// A memory a photo is of.
public struct ShelfMemory: Hashable, Sendable, Codable {
  public var id: RemoteId
  public var title: String
  public var yearsAgo: Int?
  public var count: Int?
  /// `yearsAgo` and `count` as the app says them, in its language and plural forms, which the extension's strings cannot.
  public var yearsAgoText: String?
  public var countText: String?

  public init(
    id: RemoteId, title: String, yearsAgo: Int? = nil, count: Int? = nil, yearsAgoText: String? = nil, countText: String? = nil
  ) {
    self.id = id
    self.title = title
    self.yearsAgo = yearsAgo
    self.count = count
    self.yearsAgoText = yearsAgoText
    self.countText = countText
  }

  enum CodingKeys: String, CodingKey { case id, title, yearsAgo, count, yearsAgoText, countText }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    id = try box.decode(RemoteId.self, forKey: .id)
    title = try box.decode(String.self, forKey: .title)
    yearsAgo = try? box.decodeIfPresent(Int.self, forKey: .yearsAgo)
    count = try? box.decodeIfPresent(Int.self, forKey: .count)
    yearsAgoText = try? box.decodeIfPresent(String.self, forKey: .yearsAgoText)
    countText = try? box.decodeIfPresent(String.self, forKey: .countText)
  }
}

public struct ShelfPhoto: Hashable, Sendable, Codable {
  public var id: RemoteId
  /// In the shelf's folder.
  public var file: String
  /// A memory's title; nil elsewhere.
  public var caption: String?
  public var link: ShelfLink
  /// Its local date taken, `yyyy-MM-dd`.
  public var takenAt: String?
  /// City, or city and country.
  public var place: String?
  /// Whose it is, when not the viewer's.
  public var ownerName: String?
  public var memory: ShelfMemory?

  public init(
    id: RemoteId, file: String, caption: String? = nil, link: ShelfLink, takenAt: String? = nil, place: String? = nil,
    ownerName: String? = nil, memory: ShelfMemory? = nil
  ) {
    self.id = id
    self.file = file
    self.caption = caption
    self.link = link
    self.takenAt = takenAt
    self.place = place
    self.ownerName = ownerName
    self.memory = memory
  }

  enum CodingKeys: String, CodingKey { case id, file, caption, link, takenAt, place, ownerName, memory }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    id = try box.decode(RemoteId.self, forKey: .id)
    file = try box.decode(String.self, forKey: .file)
    link = try box.decode(ShelfLink.self, forKey: .link)
    // What only adds to the picture is dropped alone when a reader cannot read it.
    caption = try? box.decodeIfPresent(String.self, forKey: .caption)
    takenAt = try? box.decodeIfPresent(String.self, forKey: .takenAt)
    place = try? box.decodeIfPresent(String.self, forKey: .place)
    ownerName = try? box.decodeIfPresent(String.self, forKey: .ownerName)
    memory = try? box.decodeIfPresent(ShelfMemory.self, forKey: .memory)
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

  enum CodingKeys: String, CodingKey { case photos, isIncomplete }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    photos = try box.decode([Tolerant<ShelfPhoto>].self, forKey: .photos).compactMap(\.value)
    isIncomplete = (try? box.decodeIfPresent(Bool.self, forKey: .isIncomplete)) ?? false
  }
}

/// What the app lists as an album, for the collections.
public struct ShelfAlbum: Hashable, Sendable, Codable {
  public var id: RemoteId
  public var name: String

  public init(id: RemoteId, name: String) {
    self.id = id
    self.name = name
  }
}

/// A source a widget may be set to: an album, a Space, a person.
public struct ShelfCollection: Hashable, Sendable, Codable {
  public enum Family: Hashable, Sendable, Codable {
    case album, space, person
    /// Of a later build: skipped.
    case unknown(String)

    public var name: String {
      switch self {
      case .album: "album"
      case .space: "space"
      case .person: "person"
      case let .unknown(name): name
      }
    }

    public init(name: String) {
      switch name {
      case "album": self = .album
      case "space": self = .space
      case "person": self = .person
      default: self = .unknown(name)
      }
    }

    public init(from decoder: any Decoder) throws { self.init(name: try decoder.singleValueContainer().decode(String.self)) }

    public func encode(to encoder: any Encoder) throws {
      var box = encoder.singleValueContainer()
      try box.encode(name)
    }
  }

  public var identity: String
  public var name: String
  public var family: Family
  /// Where a picker lists it.
  public var section: String?

  public init(identity: String, name: String, family: Family, section: String? = nil) {
    self.identity = identity
    self.name = name
    self.family = family
    self.section = section
  }

  public init(album: ShelfAlbum) { self.init(identity: WidgetSource.album(album.id).identity, name: album.name, family: .album) }

  public var source: WidgetSource { WidgetSource(identity: identity) }
}

/// Who last added to a Space, as the Spaces list says, with their colour from the member list.
public struct ShelfContributor: Hashable, Sendable, Codable {
  public var id: RemoteId
  public var name: String
  public var color: String?

  public init(id: RemoteId, name: String, color: String? = nil) {
    self.id = id
    self.name = name
    self.color = color
  }
}

/// What is known of a collection besides its photos. Every field is optional: a server or an app that has not got it leaves
/// it out, and the widget shows less.
public struct ShelfFacts: Hashable, Sendable, Codable {
  public var name: String?
  /// A Space's colour.
  public var color: String?
  public var count: Int?
  public var cover: ShelfPhoto?
  // Spaces, from the Spaces list.
  public var newCount: Int?
  public var lastContributor: ShelfContributor?
  /// Epoch milliseconds.
  public var lastActivityAt: Int64?
  /// The newest by date taken, up to four.
  public var recent: [ShelfPhoto]?
  /// The viewer has never opened it.
  public var neverOpened: Bool?
  /// The newest by upload time, up to `ShelfBounds.mosaic`: written for an album or a Space a mosaic is set to.
  public var newest: [ShelfPhoto]?
  // People.
  /// `yyyy-MM-dd`.
  public var birthDate: String?
  /// Photos of them uploaded in the last 7 days.
  public var addedThisWeek: Int?
  /// Their face's picture in the shelf's folder, written for somebody a person widget is set to.
  public var face: String?

  public init(
    name: String? = nil, color: String? = nil, count: Int? = nil, cover: ShelfPhoto? = nil, newCount: Int? = nil,
    lastContributor: ShelfContributor? = nil, lastActivityAt: Int64? = nil, recent: [ShelfPhoto]? = nil, neverOpened: Bool? = nil,
    newest: [ShelfPhoto]? = nil, birthDate: String? = nil, addedThisWeek: Int? = nil, face: String? = nil
  ) {
    self.name = name
    self.color = color
    self.count = count
    self.cover = cover
    self.newCount = newCount
    self.lastContributor = lastContributor
    self.lastActivityAt = lastActivityAt
    self.recent = recent
    self.neverOpened = neverOpened
    self.newest = newest
    self.birthDate = birthDate
    self.addedThisWeek = addedThisWeek
    self.face = face
  }

  enum CodingKeys: String, CodingKey {
    case name, color, count, cover, newCount, lastContributor, lastActivityAt, recent, neverOpened, newest, birthDate, addedThisWeek, face
  }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    name = try? box.decodeIfPresent(String.self, forKey: .name)
    color = try? box.decodeIfPresent(String.self, forKey: .color)
    count = try? box.decodeIfPresent(Int.self, forKey: .count)
    cover = try? box.decodeIfPresent(ShelfPhoto.self, forKey: .cover)
    newCount = try? box.decodeIfPresent(Int.self, forKey: .newCount)
    lastContributor = try? box.decodeIfPresent(ShelfContributor.self, forKey: .lastContributor)
    lastActivityAt = try? box.decodeIfPresent(Int64.self, forKey: .lastActivityAt)
    recent = (try? box.decodeIfPresent([Tolerant<ShelfPhoto>].self, forKey: .recent))?.compactMap(\.value)
    neverOpened = try? box.decodeIfPresent(Bool.self, forKey: .neverOpened)
    newest = (try? box.decodeIfPresent([Tolerant<ShelfPhoto>].self, forKey: .newest))?.compactMap(\.value)
    birthDate = try? box.decodeIfPresent(String.self, forKey: .birthDate)
    addedThisWeek = try? box.decodeIfPresent(Int.self, forKey: .addedThisWeek)
    face = try? box.decodeIfPresent(String.self, forKey: .face)
  }

  var photos: [ShelfPhoto] { (cover.map { [$0] } ?? []) + (recent ?? []) + (newest ?? []) }
}

/// Somebody of a birthdays list, as the People list (or one Space's people) names them. Only the identity, name and birth date
/// must be there; anything else a reader cannot read is left out.
public struct ShelfBirthday: Hashable, Sendable, Codable {
  /// `person:<id>` or `space-person:<spaceId>:<id>`.
  public var identity: String
  public var name: String
  /// `yyyy-MM-dd`, or `--MM-dd` without a year.
  public var birthDate: String
  /// Their face's picture in the shelf's folder.
  public var face: String?
  /// The Space they are of, for somebody of a Space.
  public var spaceName: String?
  public var isPet: Bool?
  public var isFavorite: Bool?

  public init(
    identity: String, name: String, birthDate: String, face: String? = nil, spaceName: String? = nil, isPet: Bool? = nil,
    isFavorite: Bool? = nil
  ) {
    self.identity = identity
    self.name = name
    self.birthDate = birthDate
    self.face = face
    self.spaceName = spaceName
    self.isPet = isPet
    self.isFavorite = isFavorite
  }

  enum CodingKeys: String, CodingKey { case identity, name, birthDate, face, spaceName, isPet, isFavorite }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    identity = try box.decode(String.self, forKey: .identity)
    name = try box.decode(String.self, forKey: .name)
    birthDate = try box.decode(String.self, forKey: .birthDate)
    face = try? box.decodeIfPresent(String.self, forKey: .face)
    spaceName = try? box.decodeIfPresent(String.self, forKey: .spaceName)
    isPet = try? box.decodeIfPresent(Bool.self, forKey: .isPet)
    isFavorite = try? box.decodeIfPresent(Bool.self, forKey: .isFavorite)
  }
}

/// A queue of the Cleanup overview, as it counted it. Only the id and the count must be there.
public struct ShelfCleanupQueue: Hashable, Sendable, Codable {
  /// The server's name of the queue (`space_hogs`, `blurry`, ...). One this build does not know is not shown.
  public var id: String
  public var count: Int
  public var bytes: Int64?
  /// The server is still analysing it: its count is "so far".
  public var analysing: Bool?
  /// Its first photo's picture in the shelf's folder, and that photo, which the app checks and sweeps as it does the others.
  public var picture: String?
  public var photo: RemoteId?

  public init(id: String, count: Int, bytes: Int64? = nil, analysing: Bool? = nil, picture: String? = nil, photo: RemoteId? = nil) {
    self.id = id
    self.count = count
    self.bytes = bytes
    self.analysing = analysing
    self.picture = picture
    self.photo = photo
  }

  enum CodingKeys: String, CodingKey { case id, count, bytes, analysing, picture, photo }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    id = try box.decode(String.self, forKey: .id)
    count = try box.decode(Int.self, forKey: .count)
    bytes = try? box.decodeIfPresent(Int64.self, forKey: .bytes)
    analysing = try? box.decodeIfPresent(Bool.self, forKey: .analysing)
    picture = try? box.decodeIfPresent(String.self, forKey: .picture)
    photo = try? box.decodeIfPresent(RemoteId.self, forKey: .photo)
  }
}

/// What the Cleanup overview counted when the app last asked, written while a Cleanup widget is placed.
public struct ShelfCleanup: Hashable, Sendable, Codable {
  /// Epoch milliseconds: numbers older than a day show their age.
  public var fetchedAt: Int64
  /// What could be freed: the overview's "Could still free", over the queues that answered.
  public var bytes: Int64
  /// False on a server without cleanup.
  public var supported: Bool?
  public var queues: [ShelfCleanupQueue]

  public init(fetchedAt: Int64, bytes: Int64 = 0, supported: Bool? = nil, queues: [ShelfCleanupQueue] = []) {
    self.fetchedAt = fetchedAt
    self.bytes = bytes
    self.supported = supported
    self.queues = queues
  }

  enum CodingKeys: String, CodingKey { case fetchedAt, bytes, supported, queues }

  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    fetchedAt = try box.decode(Int64.self, forKey: .fetchedAt)
    bytes = (try? box.decodeIfPresent(Int64.self, forKey: .bytes)) ?? 0
    supported = try? box.decodeIfPresent(Bool.self, forKey: .supported)
    queues = (try? box.decodeIfPresent([Tolerant<ShelfCleanupQueue>].self, forKey: .queues))?.compactMap(\.value) ?? []
  }

  var pictures: [String] { queues.compactMap(\.picture) }
  var photos: [RemoteId] { queues.compactMap { $0.picture == nil ? nil : $0.photo } }

  /// Without the pictures of `gone`.
  func without(_ gone: Set<RemoteId>) -> ShelfCleanup {
    var kept = self
    for at in kept.queues.indices where kept.queues[at].photo.map(gone.contains) == true {
      kept.queues[at].picture = nil
      kept.queues[at].photo = nil
    }
    return kept
  }
}

/// This phone's backup, as the app last knew it.
public struct ShelfBackup: Hashable, Sendable, Codable {
  public enum State: Hashable, Sendable, Codable {
    case running, idle, paused, failed, off
    /// Of a later build: drawn as nothing in particular.
    case unknown(String)

    public var name: String {
      switch self {
      case .running: "running"
      case .idle: "idle"
      case .paused: "paused"
      case .failed: "failed"
      case .off: "off"
      case .unknown: "unknown"
      }
    }

    public init(name: String) {
      switch name {
      case "running": self = .running
      case "idle": self = .idle
      case "paused": self = .paused
      case "failed": self = .failed
      case "off": self = .off
      default: self = .unknown(name)
      }
    }

    public init(from decoder: any Decoder) throws { self.init(name: try decoder.singleValueContainer().decode(String.self)) }

    public func encode(to encoder: any Encoder) throws {
      var box = encoder.singleValueContainer()
      if case let .unknown(name) = self { try box.encode(name) } else { try box.encode(self.name) }
    }
  }

  public var total: Int
  public var done: Int
  public var waiting: Int
  public var state: State
  /// Why it is paused or failed.
  public var reason: String?
  /// Epoch milliseconds of the newest upload the server accepted.
  public var lastUploadAt: Int64?

  public init(total: Int, done: Int, waiting: Int, state: State, reason: String? = nil, lastUploadAt: Int64? = nil) {
    self.total = total
    self.done = done
    self.waiting = waiting
    self.state = state
    self.reason = reason
    self.lastUploadAt = lastUploadAt
  }
}

/// All that is written, at once.
public struct Shelf: Hashable, Sendable, Codable {
  public static let currentFormat = 2
  public var format = Shelf.currentFormat
  /// Epoch milliseconds.
  public var writtenAt: Int64
  /// The signed-in account's key: a widget set up under another account finds nothing of its own.
  public var account: String?
  public var sets: [String: ShelfSet]
  /// Those a widget may be set to, whether their photos are here or not.
  public var collections: [ShelfCollection]
  /// By identity.
  public var facts: [String: ShelfFacts]
  public var backup: ShelfBackup?
  /// The Birthdays widget's lists by identity (`birthdays`, or `birthdays:space:<id>`), written while one is placed.
  public var birthdays: [String: [ShelfBirthday]]
  /// The Cleanup widget's figures, written while one is placed.
  public var cleanup: ShelfCleanup?

  public init(
    writtenAt: Int64, account: String? = nil, sets: [ShelfKey: ShelfSet] = [:], collections: [ShelfCollection] = [],
    facts: [String: ShelfFacts] = [:], backup: ShelfBackup? = nil, birthdays: [String: [ShelfBirthday]] = [:],
    cleanup: ShelfCleanup? = nil
  ) {
    self.cleanup = cleanup
    self.birthdays = birthdays
    self.writtenAt = writtenAt
    self.account = account
    self.sets = Dictionary(uniqueKeysWithValues: sets.map { ($0.key.name, $0.value) })
    self.collections = collections
    self.facts = facts
    self.backup = backup
  }

  public init(writtenAt: Int64, sets: [ShelfKey: ShelfSet] = [:], albums: [ShelfAlbum]) {
    self.init(writtenAt: writtenAt, sets: sets, collections: albums.map(ShelfCollection.init(album:)))
  }

  public subscript(key: ShelfKey) -> ShelfSet? {
    get { sets[key.name] }
    set { sets[key.name] = newValue }
  }

  /// The albums of the collections.
  public var albums: [ShelfAlbum] {
    collections.compactMap { one in
      guard case let .album(id) = one.source else { return nil }
      return ShelfAlbum(id: id, name: one.name)
    }
  }

  public func collection(_ source: WidgetSource) -> ShelfCollection? { collections.first { $0.identity == source.identity } }

  public var files: Set<String> {
    var all = Set(sets.values.flatMap { $0.photos.map(\.file) })
    for one in facts.values {
      all.formUnion(one.photos.map(\.file))
      if let face = one.face { all.insert(face) }
    }
    for list in birthdays.values { all.formUnion(list.compactMap(\.face)) }
    if let cleanup { all.formUnion(cleanup.pictures) }
    return all
  }

  enum CodingKeys: String, CodingKey { case format, writtenAt, account, sets, albums, collections, facts, backup, birthdays, cleanup }

  /// Format 1 or 2; any other throws, and the folder reads it as waiting for the app.
  public init(from decoder: any Decoder) throws {
    let box = try decoder.container(keyedBy: CodingKeys.self)
    format = try box.decode(Int.self, forKey: .format)
    writtenAt = (try? box.decodeIfPresent(Int64.self, forKey: .writtenAt)) ?? 0
    sets = try box.decode([String: Tolerant<ShelfSet>].self, forKey: .sets).compactMapValues(\.value)
    switch format {
    case 1:
      account = nil
      collections = try box.decode([ShelfAlbum].self, forKey: .albums).map(ShelfCollection.init(album:))
      facts = [:]
      backup = nil
      birthdays = [:]
      cleanup = nil
    case 2:
      account = try? box.decodeIfPresent(String.self, forKey: .account)
      collections = (try? box.decodeIfPresent([Tolerant<ShelfCollection>].self, forKey: .collections))?.compactMap(\.value) ?? []
      facts = (try? box.decodeIfPresent([String: Tolerant<ShelfFacts>].self, forKey: .facts))?.compactMapValues(\.value) ?? [:]
      backup = try? box.decodeIfPresent(ShelfBackup.self, forKey: .backup)
      birthdays = (try? box.decodeIfPresent([String: [Tolerant<ShelfBirthday>]].self, forKey: .birthdays))?
        .mapValues { $0.compactMap(\.value) } ?? [:]
      cleanup = try? box.decodeIfPresent(ShelfCleanup.self, forKey: .cleanup)
    default:
      throw DecodingError.dataCorruptedError(forKey: .format, in: box, debugDescription: "format \(format)")
    }
    format = Self.currentFormat
  }

  public func encode(to encoder: any Encoder) throws {
    var box = encoder.container(keyedBy: CodingKeys.self)
    try box.encode(Self.currentFormat, forKey: .format)
    try box.encode(writtenAt, forKey: .writtenAt)
    try box.encodeIfPresent(account, forKey: .account)
    try box.encode(sets, forKey: .sets)
    try box.encode(collections, forKey: .collections)
    if !facts.isEmpty { try box.encode(facts, forKey: .facts) }
    try box.encodeIfPresent(backup, forKey: .backup)
    if !birthdays.isEmpty { try box.encode(birthdays, forKey: .birthdays) }
    try box.encodeIfPresent(cleanup, forKey: .cleanup)
  }
}

/// How much there may be. A widget's memory is 30 MB, and the shelf is in every backup of the group's folder unless
/// excluded, so it is small.
public struct ShelfBounds: Hashable, Sendable {
  /// Photos of one set: a widget shows one every 20 minutes, 12 of them as Flutter's memories widget does.
  public var perSet = 12
  /// Collections whose photos are kept: those widgets were set to most recently.
  public var albums = 4
  /// Cells of the largest mosaic.
  public var mosaic = 9
  /// Collections a widget can be set to: albums, Spaces and people together.
  public var listed = 500
  public var nameLength = 200
  /// Shorter side of a picture in pixels, which fills a large widget on the largest phone; the longer is cut at `longest`.
  public var side = 1000
  public var longest = 2000
  public var bytesPerPicture = 1_000_000
  public var bytes = 40_000_000
  /// A widget that asked for a source this long ago no longer counts (it was removed, or set to another).
  public var wishAge: Int64 = 14 * 86_400_000
  /// People of one birthdays list, the soonest first, and of those the faces written.
  public var birthdays = 100
  public var birthdayFaces = 12
  /// Queues of the Cleanup widget's figures, and of those the pictures written: the most a widget shows.
  public var cleanupQueues = 8
  public var cleanupPictures = 3

  public init() {}
  public static let standard = ShelfBounds()
}

/// One item of a list or map: nil where it cannot be read, so the others still are.
struct Tolerant<Value: Decodable>: Decodable {
  let value: Value?
  init(from decoder: any Decoder) throws { value = try? Value(from: decoder) }
}

struct AnyKey: CodingKey {
  let stringValue: String
  var intValue: Int? { nil }
  init(_ string: String) { stringValue = string }
  init?(stringValue: String) { self.stringValue = stringValue }
  init?(intValue: Int) { nil }
}
