import CoreModel
import Foundation

/// What a widget finds in the folder.
public enum ShelfContents: Hashable, Sendable {
  /// No shelf: nobody is signed in, or the app has written nothing yet.
  case signedOut
  /// A shelf this build cannot read (a newer format, or a file half written): the app writes it again at its next run.
  case waiting
  case ready(Shelf)

  public init(_ shelf: Shelf?) { self = shelf.map(Self.ready) ?? .signedOut }
}

/// The shelf's files in the app group's folder. The app writes the shelf and its pictures; the extension reads them and writes
/// only which sources its widgets were set to and their state. Files are readable from the first unlock on, so widgets draw on
/// a locked phone, and are in no backup: they are the account's and leave with it.
public struct ShelfFolder: Sendable {
  public let url: URL

  static let shelfName = "shelf.json"
  static let wishesName = "wishes.json"
  static let languageName = "language.json"
  /// The photo frames' state (`WidgetState`), written by the extension.
  static let stateName = "widget-state.json"
  /// The `BackgroundUpload` extension's progress, which it writes itself: never the shelf, since both write whole files.
  public static let uploadProgressName = UploadProgress.fileName
  /// Files that are not pictures, which a prune keeps.
  static let declared: Set<String> = [shelfName, wishesName, languageName, stateName, uploadProgressName]
  /// The extension reads no more than this of a file it did not write.
  static let largestFile = 4_000_000
  /// States kept, the most recent first: more than widgets placed at once.
  static let mostStates = 64

  public init(_ url: URL) { self.url = url }

  /// Nil where the group is not there: an unsigned build has none.
  public static func appGroup(_ id: String?) -> ShelfFolder? {
    guard let id, !id.isEmpty, !id.hasPrefix("$("),
          let group = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: id) else { return nil }
    return ShelfFolder(group.appendingPathComponent(UploadProgress.folderName, isDirectory: true))
  }

  // Reading, in either process

  /// The format first, then the shelf as that format. Anything there that is not a shelf this build reads is waiting, never
  /// signed out: the app writes it again.
  public func contents() -> ShelfContents {
    guard has(Self.shelfName) else { return .signedOut }
    guard let data = read(Self.shelfName),
          let head = try? JSONDecoder().decode(Head.self, from: data), let format = head.format, (1...Shelf.currentFormat).contains(format),
          var shelf = try? JSONDecoder().decode(Shelf.self, from: data) else { return .waiting }
    // A name is a file of this folder and nothing else.
    for (name, set) in shelf.sets { shelf.sets[name]?.photos = set.photos.filter { Self.isPlain($0.file) } }
    for (identity, facts) in shelf.facts {
      shelf.facts[identity]?.cover = facts.cover.flatMap { Self.isPlain($0.file) ? $0 : nil }
      shelf.facts[identity]?.recent = facts.recent?.filter { Self.isPlain($0.file) }
      shelf.facts[identity]?.newest = facts.newest?.filter { Self.isPlain($0.file) }
      shelf.facts[identity]?.face = facts.face.flatMap { Self.isPlain($0) ? $0 : nil }
    }
    for (list, people) in shelf.birthdays {
      shelf.birthdays[list] = people.map { one in
        var one = one
        one.face = one.face.flatMap { Self.isPlain($0) ? $0 : nil }
        return one
      }
    }
    if let cleanup = shelf.cleanup {
      shelf.cleanup?.queues = cleanup.queues.map { one in
        var one = one
        one.picture = one.picture.flatMap { Self.isPlain($0) ? $0 : nil }
        return one
      }
    }
    // A family of a later build is not one a widget can be set to here.
    shelf.collections.removeAll { if case .unknown = $0.family { true } else { false } }
    return .ready(shelf)
  }

  private struct Head: Decodable { let format: Int? }

  /// Nil: there is none this build reads.
  public func shelf() -> Shelf? {
    if case let .ready(shelf) = contents() { return shelf }
    return nil
  }

  public func picture(_ photo: ShelfPhoto) -> URL? { picture(photo.file) }

  /// A picture of the folder by its name, such as a face.
  public func picture(_ file: String) -> URL? { Self.isPlain(file) ? url.appendingPathComponent(file) : nil }

  /// The language the app speaks, for what the widgets say. Nil: the system's.
  public func language() -> String? {
    read(Self.languageName).flatMap { try? JSONDecoder().decode(String.self, from: $0) }
  }

  /// Sources widgets were set to, with when they last asked (epoch milliseconds). The first widgets wrote an album's bare id.
  public func wishes() -> [WidgetSource: Int64] {
    guard let data = read(Self.wishesName), let all = try? JSONDecoder().decode([String: Int64].self, from: data) else { return [:] }
    return Dictionary(
      all.compactMap { key, at in
        let source = WidgetSource(entity: key)
        return Self.isWished(source) ? (source, at) : nil
      },
      uniquingKeysWith: max
    )
  }

  /// A photo frame's state, if it has one.
  public func widgetState(_ key: WidgetStateKey) -> WidgetState? { states()[key.text] }

  /// Its state, made now and kept when it has none.
  public func widgetState(_ key: WidgetStateKey, now: Int64, seed: () -> UInt64 = WidgetState.newSeed) -> WidgetState {
    if let state = widgetState(key) { return state }
    let state = WidgetState(seed: seed(), start: now)
    try? setWidgetState(state, for: key)
    return state
  }

  private func states() -> [String: WidgetState] {
    guard let data = read(Self.stateName),
          let all = try? JSONDecoder().decode([String: Tolerant<WidgetState>].self, from: data) else { return [:] }
    return all.compactMapValues(\.value)
  }

  // Writing

  /// A widget is set to `source`: the app prepares its photos at its next look. Only sources with photos are asked for.
  public func wish(_ source: WidgetSource, now: Int64, bounds: ShelfBounds = .standard) throws {
    guard Self.isWished(source) else { return }
    var all = wishes().filter { now - $0.value < bounds.wishAge }
    all[source] = now
    let kept = all.sorted { $0.value > $1.value }.prefix(bounds.albums * 4)
    try write(JSONEncoder().encode(Dictionary(uniqueKeysWithValues: kept.map { ($0.key.identity, $0.value) })), Self.wishesName)
  }

  /// A source the app prepares something for: a photo set, All Spaces (Space pulse's: every Space's facts), a birthdays list, or
  /// Cleanup's figures.
  static func isWished(_ source: WidgetSource) -> Bool {
    if source.shelfKey != nil || source == .spaces { return true }
    if case .birthdays = source { return true }
    return source == .cleanup
  }

  public func wish(_ album: RemoteId, now: Int64, bounds: ShelfBounds = .standard) throws {
    try wish(.album(album), now: now, bounds: bounds)
  }

  /// Written by the extension, for one key; the oldest go past `mostStates`.
  public func setWidgetState(_ state: WidgetState, for key: WidgetStateKey) throws {
    var all = states()
    all[key.text] = state
    let kept = all.sorted { $0.value.start != $1.value.start ? $0.value.start > $1.value.start : $0.key < $1.key }.prefix(Self.mostStates)
    try write(JSONEncoder().encode(Dictionary(uniqueKeysWithValues: kept.map { ($0.key, $0.value) })), Self.stateName)
  }

  func setLanguage(_ tag: String) throws { try write(JSONEncoder().encode(tag), Self.languageName) }

  func write(_ shelf: Shelf) throws { try write(JSONEncoder().encode(shelf), Self.shelfName) }

  func write(_ data: Data, _ name: String) throws {
    try prepare()
    try data.write(to: url.appendingPathComponent(name), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
  }

  func has(_ name: String) -> Bool { FileManager.default.fileExists(atPath: url.appendingPathComponent(name).path) }

  func size(_ name: String) -> Int {
    ((try? FileManager.default.attributesOfItem(atPath: url.appendingPathComponent(name).path))?[.size] as? NSNumber)?.intValue ?? 0
  }

  /// Pictures nobody names any more. What a crash left halfway goes too; the declared files stay.
  func prune(keeping: Set<String>) {
    let kept = keeping.union(Self.declared)
    for name in (try? FileManager.default.contentsOfDirectory(atPath: url.path)) ?? [] where !kept.contains(name) {
      try? FileManager.default.removeItem(at: url.appendingPathComponent(name))
    }
  }

  /// The account's: the shelf first, so that no widget names a picture that is gone, then its pictures, wishes and states. The
  /// language stays: it is the device's.
  func clear() throws {
    let manager = FileManager.default
    guard manager.fileExists(atPath: url.path) else { return }
    let shelf = url.appendingPathComponent(Self.shelfName)
    if manager.fileExists(atPath: shelf.path) { try manager.removeItem(at: shelf) }
    for name in try manager.contentsOfDirectory(atPath: url.path) where name != Self.languageName {
      try manager.removeItem(at: url.appendingPathComponent(name))
    }
  }

  func prepare() throws {
    guard !FileManager.default.fileExists(atPath: url.path) else { return }
    try FileManager.default.createDirectory(
      at: url, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
    )
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    var folder = url
    try folder.setResourceValues(values)
  }

  func read(_ name: String) -> Data? {
    let file = url.appendingPathComponent(name)
    guard size(name) <= Self.largestFile else { return nil }
    return try? Data(contentsOf: file)
  }

  static func isPlain(_ name: String) -> Bool {
    !name.isEmpty && name.count <= 80 && !name.hasPrefix(".") && name.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == ".") }
  }
}
