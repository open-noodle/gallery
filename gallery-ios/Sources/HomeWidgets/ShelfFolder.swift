import CoreModel
import Foundation

/// The shelf's files in the app group's folder. The app writes the shelf and its pictures; the extension reads them and writes
/// only which albums its widgets were set to. Files are readable from the first unlock on, so widgets draw on a locked phone,
/// and are in no backup: they are the account's and leave with it.
public struct ShelfFolder: Sendable {
  public let url: URL

  static let shelfName = "shelf.json"
  static let wishesName = "wishes.json"
  static let languageName = "language.json"
  /// The extension reads no more than this of a file it did not write.
  static let largestFile = 4_000_000

  public init(_ url: URL) { self.url = url }

  /// Nil where the group is not there: an unsigned build has none.
  public static func appGroup(_ id: String?) -> ShelfFolder? {
    guard let id, !id.isEmpty, !id.hasPrefix("$("),
          let group = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: id) else { return nil }
    return ShelfFolder(group.appendingPathComponent("widgets", isDirectory: true))
  }

  // Reading, in either process

  /// Nil: nobody is signed in, or the app has written nothing yet.
  public func shelf() -> Shelf? {
    guard let data = read(Self.shelfName), var shelf = try? JSONDecoder().decode(Shelf.self, from: data),
          shelf.format == Shelf.currentFormat else { return nil }
    // A name is a file of this folder and nothing else.
    for (name, set) in shelf.sets { shelf.sets[name]?.photos = set.photos.filter { Self.isPlain($0.file) } }
    return shelf
  }

  public func picture(_ photo: ShelfPhoto) -> URL? { Self.isPlain(photo.file) ? url.appendingPathComponent(photo.file) : nil }

  /// The language the app speaks, for what the widgets say. Nil: the system's.
  public func language() -> String? {
    read(Self.languageName).flatMap { try? JSONDecoder().decode(String.self, from: $0) }
  }

  /// Albums widgets were set to, with when they last asked (epoch milliseconds).
  public func wishes() -> [RemoteId: Int64] {
    guard let data = read(Self.wishesName), let all = try? JSONDecoder().decode([String: Int64].self, from: data) else { return [:] }
    return Dictionary(all.compactMap { key, at in RemoteId(key).map { ($0, at) } }, uniquingKeysWith: max)
  }

  // Writing

  /// A widget is set to `album`: the app prepares its photos at its next look.
  public func wish(_ album: RemoteId, now: Int64, bounds: ShelfBounds = .standard) throws {
    var all = wishes().filter { now - $0.value < bounds.wishAge }
    all[album] = now
    let kept = all.sorted { $0.value > $1.value }.prefix(bounds.albums * 4)
    try write(JSONEncoder().encode(Dictionary(uniqueKeysWithValues: kept.map { ($0.key.description, $0.value) })), Self.wishesName)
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

  /// Pictures nobody names any more. What a crash left halfway goes too.
  func prune(keeping: Set<String>) {
    let kept = keeping.union([Self.shelfName, Self.wishesName, Self.languageName])
    for name in (try? FileManager.default.contentsOfDirectory(atPath: url.path)) ?? [] where !kept.contains(name) {
      try? FileManager.default.removeItem(at: url.appendingPathComponent(name))
    }
  }

  /// The account's: the shelf first, so that no widget names a picture that is gone, then its pictures and wishes. The language
  /// stays: it is the device's.
  func clear() throws {
    let manager = FileManager.default
    guard manager.fileExists(atPath: url.path) else { return }
    let shelf = url.appendingPathComponent(Self.shelfName)
    if manager.fileExists(atPath: shelf.path) { try manager.removeItem(at: shelf) }
    for name in try manager.contentsOfDirectory(atPath: url.path) where name != Self.languageName {
      try manager.removeItem(at: url.appendingPathComponent(name))
    }
  }

  private func prepare() throws {
    guard !FileManager.default.fileExists(atPath: url.path) else { return }
    try FileManager.default.createDirectory(
      at: url, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication]
    )
    var values = URLResourceValues()
    values.isExcludedFromBackup = true
    var folder = url
    try folder.setResourceValues(values)
  }

  private func read(_ name: String) -> Data? {
    let file = url.appendingPathComponent(name)
    guard size(name) <= Self.largestFile else { return nil }
    return try? Data(contentsOf: file)
  }

  static func isPlain(_ name: String) -> Bool {
    !name.isEmpty && name.count <= 80 && !name.hasPrefix(".") && name.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == ".") }
  }
}
