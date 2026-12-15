import CoreGraphics
import CoreModel
import CryptoKit
import Foundation

/// A photo the app could put on the shelf, as the database has it now.
public struct ShelfCandidate: Hashable, Sendable {
  public enum Visibility: String, Sendable { case timeline, archive, hidden, locked }

  public var id: RemoteId
  /// Of its content: an edit is another picture.
  public var version: Int64
  public var isImage: Bool
  public var visibility: Visibility?
  public var isTrashed: Bool
  /// The signed-in user's own, not a partner's or a space's.
  public var isOwn: Bool
  public var isFavorite: Bool
  /// Of a memory: its title, and the memory a tap opens.
  public var caption: String?
  public var memory: RemoteId?
  /// Whose it is, when not the viewer's.
  public var ownerName: String?
  /// Its local date taken, `yyyy-MM-dd`.
  public var takenAt: String?
  public var place: String?
  /// The memory it is in, for what a widget says of it.
  public var memoryFacts: ShelfMemory?

  public init(
    id: RemoteId, version: Int64 = 0, isImage: Bool = true, visibility: Visibility? = .timeline, isTrashed: Bool = false, isOwn: Bool = true,
    isFavorite: Bool = false, caption: String? = nil, memory: RemoteId? = nil, ownerName: String? = nil, takenAt: String? = nil,
    place: String? = nil, memoryFacts: ShelfMemory? = nil
  ) {
    self.id = id
    self.version = version
    self.isImage = isImage
    self.visibility = visibility
    self.isTrashed = isTrashed
    self.isOwn = isOwn
    self.isFavorite = isFavorite
    self.caption = caption
    self.memory = memory
    self.ownerName = ownerName
    self.takenAt = takenAt
    self.place = place
    self.memoryFacts = memoryFacts
  }
}

/// A Space as Space pulse needs it: its facts from the Spaces list, and the photos they name as the database has them now.
public struct ShelfPulseSpace: Sendable {
  public var space: RemoteId
  /// Without pictures: those are written from `cover` and `recent`.
  public var facts: ShelfFacts
  public var cover: ShelfCandidate?
  /// The newest by date taken first.
  public var recent: [ShelfCandidate]

  public init(space: RemoteId, facts: ShelfFacts, cover: ShelfCandidate? = nil, recent: [ShelfCandidate] = []) {
    self.space = space
    self.facts = facts
    self.cover = cover
    self.recent = recent
  }
}

/// Somebody a person widget is set to, as the database has them now: their facts without pictures, their newest still images by
/// date taken, and their face's version (it changes with the picture).
public struct ShelfPerson: Sendable {
  /// Name, count, birth date and photos added this week.
  public var facts: ShelfFacts
  public var recent: [ShelfCandidate]
  public var faceVersion: Int64

  public init(facts: ShelfFacts, recent: [ShelfCandidate] = [], faceVersion: Int64 = 0) {
    self.facts = facts
    self.recent = recent
    self.faceVersion = faceVersion
  }
}

/// What the app knows, for the shelf. Each answer is as the database has it at that moment.
public protocol ShelfLibrary: Sendable {
  func albums() async throws -> [ShelfAlbum]
  /// What a widget may be set to: albums, Spaces and people. By default the albums.
  func collections() async throws -> [ShelfCollection]
  /// The signed-in account's key, for the shelf's header. By default none.
  func account() async throws -> String?
  /// What is known of a collection besides its photos. By default nothing.
  func facts(_ key: ShelfKey) async throws -> ShelfFacts?
  /// Every Space the viewer is in, for Space pulse. By default none.
  func pulse() async throws -> [ShelfPulseSpace]
  /// This phone's backup. By default not known.
  func backup() async throws -> ShelfBackup?
  /// Up to `count` of an album's or a Space's photos, the newest by upload time first, for a mosaic. Nil where no mosaic is
  /// placed: nothing of it is written. By default nil.
  func newest(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate]?
  /// Somebody (a person or a Space person) for the person widget. Nil where no person widget is placed: nothing of it is written.
  /// By default nil.
  func person(_ key: ShelfKey) async throws -> ShelfPerson?
  /// Their face, decoded: the person's thumbnail, or for somebody of a Space the Space's, which asks for membership.
  func face(_ key: ShelfKey, side: Int) async throws -> CGImage
  /// Up to `count` photos at random: of the user's timeline, of its favorites, or of a collection.
  func random(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate]
  /// Today's memories' photos, in their order. Nil while today's memories are not known (the app has not looked yet).
  func memories(count: Int) async throws -> [ShelfCandidate]?
  /// Those of `ids` that are still in `key` (an album's are still in it), as they are now. What is gone is left out.
  func recheck(_ key: ShelfKey, _ ids: [RemoteId]) async throws -> [ShelfCandidate]
  /// Decoded: from the device or the server, as the app shows it. `side` is the shorter side wanted.
  func picture(_ candidate: ShelfCandidate, side: Int) async throws -> CGImage
}

extension ShelfLibrary {
  public func collections() async throws -> [ShelfCollection] { try await albums().map(ShelfCollection.init(album:)) }
  public func account() async throws -> String? { nil }
  public func facts(_ key: ShelfKey) async throws -> ShelfFacts? { nil }
  public func pulse() async throws -> [ShelfPulseSpace] { [] }
  public func backup() async throws -> ShelfBackup? { nil }
  public func newest(_ key: ShelfKey, count: Int) async throws -> [ShelfCandidate]? { nil }
  public func person(_ key: ShelfKey) async throws -> ShelfPerson? { nil }
  public func face(_ key: ShelfKey, side: Int) async throws -> CGImage { throw ShelfError.noFace }
}

/// What may be on a home screen, which anyone who picks up the phone sees: never a locked or hidden photo, nothing in the
/// trash, still images only, and outside a collection the user chose only their own photos, in their timeline
/// (`specs/2026-12-15-native-widgets-design.md`, "What may be shown"; the matrix is `fixtures/widgets/rules.json`'s). Whether a
/// photo is still in its collection (a Space left, a person hidden) is the library's answer, not these rules'.
public enum ShelfRules {
  public static func allows(_ photo: ShelfCandidate, in key: ShelfKey) -> Bool {
    guard photo.isImage, !photo.isTrashed, let visibility = photo.visibility else { return false }
    switch key {
    // An album or a Space shows what is in it as its page does, archived photos too, and those of whoever shares it.
    case .album, .space: return visibility == .timeline || visibility == .archive
    // A person, as the People page shows them: their photos in the timeline, whoever's they are.
    case .person, .spacePerson: return visibility == .timeline
    case .all, .memories: return visibility == .timeline && photo.isOwn
    case .favorites: return visibility == .timeline && photo.isOwn && photo.isFavorite
    }
  }
}

/// Writes the shelf, in the app. Preparing fetches and writes pictures; committing writes the shelf that names them. A clear, at
/// the end of a session, stops a preparation that is under way: nothing it fetches afterwards is written.
public actor ShelfKeeper {
  public struct Prepared: Sendable {
    public let shelf: Shelf
    let epoch: Int
  }

  public enum Failure: Error { case cleared }

  public nonisolated let folder: ShelfFolder
  private let bounds: ShelfBounds
  private let now: @Sendable () -> Int64
  private var epoch = 0
  /// The session's write count, for what is asked elsewhere meanwhile.
  var epochNow: Int { epoch }

  public init(
    _ folder: ShelfFolder, bounds: ShelfBounds = .standard,
    now: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
  ) {
    self.folder = folder
    self.bounds = bounds
    self.now = now
  }

  /// The collections of widgets that asked lately, most recent first, of those there are.
  func wanted(_ collections: [ShelfCollection]) -> [ShelfKey] {
    let known = Set(collections.map(\.identity)), at = now()
    return folder.wishes().filter { known.contains($0.key.identity) && at - $0.value < bounds.wishAge }
      .sorted { $0.value != $1.value ? $0.value > $1.value : $0.key.identity < $1.key.identity }
      .prefix(bounds.albums).compactMap(\.key.shelfKey)
  }

  /// Whether a collection a widget is set to has no photos prepared yet.
  public func isWaiting() -> Bool {
    guard let shelf = folder.shelf() else { return false }
    return wanted(shelf.collections).contains { shelf[$0] == nil }
  }

  public func prepare(_ library: some ShelfLibrary) async throws -> Prepared {
    let epoch = epoch, before = folder.shelf()
    let collections = try await library.collections().filter { $0.source.family == $0.family }.prefix(bounds.listed).map {
      var one = $0
      one.name = String($0.name.prefix(bounds.nameLength))
      return one
    }
    var shelf = Shelf(writtenAt: now(), account: try await library.account(), collections: collections, backup: try await library.backup())
    var bytes = 0
    let wanted = wanted(collections)
    for key in wanted {
      if var facts = try await library.facts(key) {
        // Its pictures are written with the sets' (Batch 1); until then, none is named.
        facts.cover = nil
        facts.recent = nil
        facts.newest = nil
        facts.face = nil
        facts.name = facts.name.map { String($0.prefix(bounds.nameLength)) }
        shelf.facts[key.name] = facts
      }
    }
    for key in [ShelfKey.memories, .all, .favorites] + wanted {
      try Task.checkCancellation()
      let fresh: [ShelfCandidate]
      if key == .memories {
        guard let today = try await library.memories(count: bounds.perSet * 2) else {
          // What there was stays until it is known, as far as it may still be shown.
          if let old = before?[key] { shelf[key] = ShelfSet(try await still(old.photos, key, library), isIncomplete: old.isIncomplete) }
          continue
        }
        fresh = today
      } else {
        fresh = try await library.random(key, count: bounds.perSet * 2)
      }
      var photos: [ShelfPhoto] = [], failed = false
      for candidate in fresh where photos.count < bounds.perSet && ShelfRules.allows(candidate, in: key) {
        guard !photos.contains(where: { $0.id == candidate.id }) else { continue }
        do {
          let (photo, size) = try await put(candidate, key, library, epoch: epoch, budget: bounds.bytes - bytes)
          photos.append(photo)
          bytes += size
        } catch is CancellationError {
          throw CancellationError()
        } catch Failure.cleared {
          throw Failure.cleared
        } catch {
          failed = true
        }
      }
      // The server did not answer: what was there stays, if it may still be shown. A memory's title is of its day, so it does not.
      if failed, photos.count < bounds.perSet, key != .memories, let old = before?[key]?.photos, !old.isEmpty {
        for photo in try await still(old, key, library) where photos.count < bounds.perSet && !photos.contains(where: { $0.id == photo.id }) {
          photos.append(photo)
          bytes += folder.size(photo.file)
        }
      }
      shelf[key] = ShelfSet(photos, isIncomplete: failed)
    }
    try await preparePulse(&shelf, wanted: wanted, library, before: before, epoch: epoch, bytes: &bytes)
    try await prepareMosaic(&shelf, wanted: wanted, library, before: before, epoch: epoch, bytes: &bytes)
    try await preparePeople(&shelf, wanted: wanted, library, before: before, epoch: epoch, bytes: &bytes)
    return Prepared(shelf: shelf, epoch: epoch)
  }

  /// The mosaic's: the newest of each album or Space a widget is set to, when the library names them (a mosaic is placed), up to
  /// `bounds.mosaic`, with their pictures. One the server did not answer for stays as it was, if it may still be shown.
  private func prepareMosaic(
    _ shelf: inout Shelf, wanted: [ShelfKey], _ library: some ShelfLibrary, before: Shelf?, epoch: Int, bytes: inout Int
  ) async throws {
    for key in wanted {
      switch key {
      case .album, .space: break
      default: continue
      }
      try Task.checkCancellation()
      guard let fresh = try await library.newest(key, count: bounds.mosaic * 2) else { continue }
      let old = before?.facts[key.name]?.newest ?? []
      var newest: [ShelfPhoto] = []
      for candidate in fresh where newest.count < bounds.mosaic && ShelfRules.allows(candidate, in: key) {
        guard !newest.contains(where: { $0.id == candidate.id }) else { continue }
        do {
          let (photo, size) = try await put(candidate, key, library, epoch: epoch, budget: bounds.bytes - bytes)
          newest.append(photo)
          bytes += size
        } catch is CancellationError {
          throw CancellationError()
        } catch Failure.cleared {
          throw Failure.cleared
        } catch {
          if let kept = old.first(where: { $0.id == candidate.id && folder.has($0.file) }) { newest.append(kept) }
        }
      }
      var facts = shelf.facts[key.name] ?? ShelfFacts()
      facts.newest = newest
      shelf.facts[key.name] = facts
    }
  }

  /// The person widget's: for each person or Space person a widget is set to, when the library names them (a person widget is
  /// placed), their facts, their newest photos that may be shown (up to four) and their face. A photo or a face the server did not
  /// answer for stays as it was; a face is fetched again only when its version changed.
  private func preparePeople(
    _ shelf: inout Shelf, wanted: [ShelfKey], _ library: some ShelfLibrary, before: Shelf?, epoch: Int, bytes: inout Int
  ) async throws {
    for key in wanted {
      switch key {
      case .person, .spacePerson: break
      default: continue
      }
      try Task.checkCancellation()
      guard let person = try await library.person(key) else { continue }
      let old = before?.facts[key.name]
      var recent: [ShelfPhoto] = []
      for candidate in person.recent where recent.count < 4 && ShelfRules.allows(candidate, in: key) {
        guard !recent.contains(where: { $0.id == candidate.id }) else { continue }
        do {
          let (photo, size) = try await put(candidate, key, library, epoch: epoch, budget: bounds.bytes - bytes)
          recent.append(photo)
          bytes += size
        } catch is CancellationError {
          throw CancellationError()
        } catch Failure.cleared {
          throw Failure.cleared
        } catch {
          if let kept = old?.recent?.first(where: { $0.id == candidate.id && folder.has($0.file) }) { recent.append(kept) }
        }
      }
      var facts = person.facts
      facts.cover = nil
      facts.newest = nil
      facts.name = facts.name.map { String($0.prefix(bounds.nameLength)) }
      facts.recent = recent
      facts.face = try await putFace(key, version: person.faceVersion, library, epoch: epoch, budget: bounds.bytes - bytes)
        ?? old?.face.flatMap { folder.has($0) ? $0 : nil }
      if let face = facts.face { bytes += folder.size(face) }
      shelf.facts[key.name] = facts
    }
  }

  /// Their face's picture, written now unless it is there already; nil when it could not be fetched.
  private func putFace(_ key: ShelfKey, version: Int64, _ library: some ShelfLibrary, epoch: Int, budget: Int) async throws -> String? {
    let digest = SHA256.hash(data: Data("face \(key.name) \(version)".utf8))
    let name = digest.prefix(16).map { String(format: "%02x", $0) }.joined() + ".jpg"
    if folder.has(name) { return name }
    do {
      let image = try await library.face(key, side: Self.faceSide)
      guard let data = ShelfPictures.encode(image, bounds), data.count <= budget else { return nil }
      guard epoch == self.epoch else { throw Failure.cleared }
      try folder.write(data, name)
      return name
    } catch is CancellationError {
      throw CancellationError()
    } catch Failure.cleared {
      throw Failure.cleared
    } catch {
      return nil
    }
  }

  /// A face fills at most a medium widget's height.
  static let faceSide = 400

  /// Space pulse's: the facts of each Space a widget is set to, with its cover and newest photos, and with All Spaces wished
  /// for, every Space's facts, the covers of those a large widget lists and the newest photos of the first.
  private func preparePulse(
    _ shelf: inout Shelf, wanted: [ShelfKey], _ library: some ShelfLibrary, before: Shelf?, epoch: Int, bytes: inout Int
  ) async throws {
    let at = now()
    let all = folder.wishes().contains { $0.key == .spaces && at - $0.value < bounds.wishAge }
    let one = wanted.compactMap { key -> RemoteId? in if case let .space(id) = key { id } else { nil } }
    guard all || !one.isEmpty else { return }
    let listed = Set(shelf.collections.filter { $0.family == .space }.map(\.identity))
    let spaces = try await library.pulse().filter { listed.contains(WidgetSource.space($0.space).identity) }
    func cut(_ facts: ShelfFacts) -> ShelfFacts {
      var facts = facts
      facts.cover = nil
      facts.recent = nil
      facts.newest = nil
      facts.name = facts.name.map { String($0.prefix(bounds.nameLength)) }
      if let who = facts.lastContributor { facts.lastContributor?.name = String(who.name.prefix(bounds.nameLength)) }
      return facts
    }
    var pictured: [RemoteId: (cover: Bool, recent: Bool)] = [:]
    for id in one { pictured[id] = (true, true) }
    if all {
      for space in spaces where shelf.facts[WidgetSource.space(space.space).identity] == nil {
        shelf.facts[WidgetSource.space(space.space).identity] = cut(space.facts)
      }
      let order = WidgetPlanner.pulseOrder(spaces.map { ($0.space, $0.facts) })
      for (at, space) in order.prefix(WidgetPlanner.pulseRows).enumerated() {
        let was = pictured[space.id] ?? (false, false)
        pictured[space.id] = (true, was.recent || at == 0)
      }
    }
    for space in spaces {
      guard let wants = pictured[space.space] else { continue }
      try Task.checkCancellation()
      let key = ShelfKey.space(space.space), old = before?.facts[key.name]
      var facts = cut(space.facts)
      /// Written now, or as it was if the server did not answer.
      func picture(_ candidate: ShelfCandidate) async throws -> ShelfPhoto? {
        guard ShelfRules.allows(candidate, in: key) else { return nil }
        do {
          let (photo, size) = try await put(candidate, key, library, epoch: epoch, budget: bounds.bytes - bytes)
          bytes += size
          return photo
        } catch is CancellationError {
          throw CancellationError()
        } catch Failure.cleared {
          throw Failure.cleared
        } catch {
          return old?.photos.first { $0.id == candidate.id && folder.has($0.file) }
        }
      }
      if wants.cover, let cover = space.cover { facts.cover = try await picture(cover) }
      if wants.recent {
        var recent: [ShelfPhoto] = []
        for candidate in space.recent where recent.count < 4 && !recent.contains(where: { $0.id == candidate.id }) {
          if let photo = try await picture(candidate) { recent.append(photo) }
        }
        facts.recent = recent
      }
      shelf.facts[key.name] = facts
    }
  }

  /// Those of `photos` that may still be shown in `key`, with their pictures.
  private func still(_ photos: [ShelfPhoto], _ key: ShelfKey, _ library: some ShelfLibrary) async throws -> [ShelfPhoto] {
    let allowed = Set(try await library.recheck(key, photos.map(\.id)).filter { ShelfRules.allows($0, in: key) }.map(\.id))
    return photos.filter { allowed.contains($0.id) && folder.has($0.file) }.map { photo in
      // Written by an earlier build, a collection's photo opened alone.
      guard key.source.family != nil else { return photo }
      var linked = photo
      linked.link = .of(photo.id, memory: nil, in: key)
      return linked
    }
  }

  /// Writes it, unless the session ended since it was prepared.
  public func commit(_ prepared: Prepared, language: String? = nil) throws {
    guard prepared.epoch == epoch else { throw Failure.cleared }
    try folder.write(prepared.shelf)
    if let language { try folder.setLanguage(language) }
    folder.prune(keeping: prepared.shelf.files)
  }

  /// Takes off what may no longer be shown (locked, hidden, trashed, gone from its album) without fetching anything. True: it
  /// changed.
  @discardableResult
  public func sweep(_ library: some ShelfLibrary) async throws -> Bool {
    let epoch = epoch
    guard var shelf = folder.shelf() else { return false }
    var changed = false
    // A collection gone from the account (an album deleted, a Space left) goes whole: its widget says it is not found.
    let listed = Set(try await library.collections().map(\.identity))
    let gone = Set(shelf.collections.map(\.identity)).union(shelf.sets.keys).union(shelf.facts.keys).filter { name in
      WidgetSource(identity: name).family != nil && !listed.contains(name)
    }
    if !gone.isEmpty {
      shelf.collections.removeAll { gone.contains($0.identity) }
      for name in gone {
        shelf.sets[name] = nil
        shelf.facts[name] = nil
      }
      changed = true
    }
    // The pictures Space pulse shows of a Space.
    for (name, facts) in shelf.facts where !facts.photos.isEmpty {
      guard let key = ShelfKey(name: name) else { continue }
      let still = Set(try await library.recheck(key, facts.photos.map(\.id)).filter { ShelfRules.allows($0, in: key) }.map(\.id))
      var kept = facts
      if let cover = kept.cover, !still.contains(cover.id) { kept.cover = nil }
      kept.recent = kept.recent?.filter { still.contains($0.id) }
      kept.newest = kept.newest?.filter { still.contains($0.id) }
      if kept != facts {
        shelf.facts[name] = kept
        changed = true
      }
    }
    for (name, set) in shelf.sets {
      guard let key = ShelfKey(name: name) else { continue }
      let still = Set(try await library.recheck(key, set.photos.map(\.id)).filter { ShelfRules.allows($0, in: key) }.map(\.id))
      let kept = set.photos.filter { still.contains($0.id) }
      if kept.count != set.photos.count {
        shelf[key]?.photos = kept
        changed = true
      }
    }
    guard changed else { return false }
    guard epoch == self.epoch else { throw Failure.cleared }
    try folder.write(shelf)
    folder.prune(keeping: shelf.files)
    return true
  }

  /// This phone's backup alone, written when its state changes between two writes of the shelf. True: it changed. Without a
  /// shelf (nobody signed in, or nothing written yet) nothing is written.
  @discardableResult
  public func setBackup(_ backup: ShelfBackup?) throws -> Bool {
    guard var shelf = folder.shelf(), shelf.backup != backup else { return false }
    shelf.backup = backup
    try folder.write(shelf)
    return true
  }

  /// The account's shelf, pictures and wishes are gone, and whatever is being prepared is not written.
  public func clear() throws {
    epoch += 1
    try folder.clear()
  }

  /// The picture, written now unless a clear came first, or as it already is. Its size counts against `budget`.
  private func put(
    _ candidate: ShelfCandidate, _ key: ShelfKey, _ library: some ShelfLibrary, epoch: Int, budget: Int
  ) async throws -> (ShelfPhoto, Int) {
    let name = Self.file(candidate)
    let link = ShelfLink.of(candidate.id, memory: candidate.memory, in: key)
    func cut(_ text: String?) -> String? { text.map { String($0.prefix(bounds.nameLength)) } }
    let photo = ShelfPhoto(
      id: candidate.id, file: name, caption: cut(candidate.caption), link: link, takenAt: candidate.takenAt, place: cut(candidate.place),
      ownerName: cut(candidate.ownerName), memory: candidate.memoryFacts
    )
    if folder.has(name) { return (photo, folder.size(name)) }
    let image = try await library.picture(candidate, side: bounds.side)
    guard let data = ShelfPictures.encode(image, bounds), data.count <= budget else { throw ShelfError.tooLarge }
    // Nothing waits between the check and the write: a clear runs before or after both.
    guard epoch == self.epoch else { throw Failure.cleared }
    try folder.write(data, name)
    return (photo, data.count)
  }

  /// Of the photo and its content, so that an edit is fetched again; nothing in it says whose it is.
  static func file(_ candidate: ShelfCandidate) -> String {
    let digest = SHA256.hash(data: Data("\(candidate.id) \(candidate.version)".utf8))
    return digest.prefix(16).map { String(format: "%02x", $0) }.joined() + ".jpg"
  }
}

enum ShelfError: Error { case tooLarge, noFace }
