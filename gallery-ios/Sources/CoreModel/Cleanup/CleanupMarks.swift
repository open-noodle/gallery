import Foundation

/// A decision on one photo. Nothing reaches the server until it is applied.
public enum CleanupMark: String, CaseIterable, Codable, Sendable { case keep, favorite, trash }

/// Keeps the order in which keys were first set, which is the order requests list them in.
struct OrderedMap<Value: Hashable & Sendable>: Hashable, Sendable {
  private(set) var keys: [String] = []
  private var values: [String: Value] = [:]

  subscript(key: String) -> Value? {
    get { values[key] }
    set {
      if let newValue {
        if values.updateValue(newValue, forKey: key) == nil { keys.append(key) }
      } else if values.removeValue(forKey: key) != nil {
        keys.removeAll { $0 == key }
      }
    }
  }

  var isEmpty: Bool { keys.isEmpty }
  var count: Int { keys.count }
  var pairs: [(key: String, value: Value)] { keys.compactMap { key in values[key].map { (key, $0) } } }

  mutating func removeAll(where gone: (String) -> Bool) {
    keys.removeAll(where: gone)
    values = values.filter { !gone($0.key) }
  }
}

/// The marks of one session and the steps back through them. A step is one decision, over one photo or many, and holds what
/// each was before.
public struct CleanupMarks: Hashable, Sendable {
  struct Change: Hashable, Sendable {
    let id: String
    let mark: CleanupMark?
  }

  private var marks = OrderedMap<CleanupMark>()
  private(set) var history: [[Change]] = []

  public init() {}

  public var isEmpty: Bool { marks.isEmpty }
  public var count: Int { marks.count }
  public var canUndo: Bool { !history.isEmpty }
  /// In the order they were first marked.
  public var ids: [String] { marks.keys }
  public subscript(id: String) -> CleanupMark? { marks[id] }
  public func count(_ mark: CleanupMark) -> Int { ids(mark).count }
  public func ids(_ mark: CleanupMark) -> [String] { marks.pairs.filter { $0.value == mark }.map(\.key) }

  public mutating func mark(_ id: String, _ mark: CleanupMark) { set([Change(id: id, mark: mark)]) }

  /// One step back for all of them.
  public mutating func mark(_ ids: [String], _ mark: CleanupMark) { set(ids.map { Change(id: $0, mark: mark) }) }

  /// The grid's tap: none, keep, favorite, trash, none.
  public mutating func cycle(_ id: String) {
    let next: CleanupMark? = switch marks[id] {
    case nil: .keep
    case .keep: .favorite
    case .favorite: .trash
    case .trash: nil
    }
    set([Change(id: id, mark: next)])
  }

  private mutating func set(_ changes: [Change]) {
    guard !changes.isEmpty else { return }
    history.append(changes.map { Change(id: $0.id, mark: marks[$0.id]) })
    apply(changes)
  }

  private mutating func apply(_ changes: [Change]) {
    for change in changes { marks[change.id] = change.mark }
  }

  /// False with nothing to undo.
  @discardableResult public mutating func undo() -> Bool {
    guard let step = history.popLast() else { return false }
    apply(step)
    return true
  }

  public mutating func clear() { self = CleanupMarks() }

  /// What was applied goes, and the steps with it: they may point at it.
  public mutating func settle(_ ids: Set<String>) {
    marks.removeAll(where: ids.contains)
    history = []
  }

  /// Marks of photos that are no longer there, and their steps, go.
  public mutating func keep(only present: (String) -> Bool) {
    marks.removeAll { !present($0) }
    history = history.map { $0.filter { present($0.id) } }.filter { !$0.isEmpty }
  }
}

// Saved as JSON. An entry that cannot be read is left out instead of losing all of them.
extension CleanupMarks {
  public init(saved: Data) {
    guard let json = try? JSONSerialization.jsonObject(with: saved) as? [String: Any] else { return }
    func change(_ raw: Any) -> Change? {
      guard let pair = raw as? [Any], pair.count == 2, let id = pair[0] as? String else { return nil }
      return Change(id: id, mark: (pair[1] as? String).flatMap(CleanupMark.init))
    }
    for entry in (json["marks"] as? [Any] ?? []).compactMap(change) { marks[entry.id] = entry.mark }
    history = (json["history"] as? [Any] ?? []).map { ($0 as? [Any] ?? []).compactMap(change) }.filter { !$0.isEmpty }
  }

  /// Nil when there is nothing to keep.
  public var saved: Data? {
    guard !isEmpty else { return nil }
    func row(_ id: String, _ mark: CleanupMark?) -> [Any] { [id, mark?.rawValue ?? NSNull()] }
    let json: [String: Any] = [
      "marks": marks.pairs.map { row($0.key, $0.value) }, "history": history.map { $0.map { row($0.id, $0.mark) } },
    ]
    return try? JSONSerialization.data(withJSONObject: json)
  }
}

/// Where pending marks are kept as they are made, one file per user and day or queue, so a crash loses none.
public protocol CleanupStore: Sendable {
  func load(_ key: String) async -> Data?
  /// Nil removes it. Never fails: this is a safety net and must not stop anyone from deciding.
  func save(_ key: String, _ data: Data?) async
}

public enum CleanupStoreKey {
  public static func rewind(user: String, monthDay: Int) -> String { "rewind-\(user)-\(monthDay)" }
  public static func queue(user: String, _ queue: CleanupQueue) -> String { "\(queue.rawValue)-\(user)" }
}

/// Writes whole files, one after the other.
public actor CleanupFileStore: CleanupStore {
  private let folder: URL
  public init(folder: URL) { self.folder = folder }

  private func file(_ key: String) -> URL {
    let safe = String(
      key.unicodeScalars.map {
        $0.isASCII && ($0.properties.isAlphabetic || "0123456789_.-".unicodeScalars.contains($0)) ? Character($0) : "_"
      })
    return folder.appendingPathComponent(safe + ".json")
  }

  public func load(_ key: String) -> Data? { try? Data(contentsOf: file(key)) }

  public func save(_ key: String, _ data: Data?) {
    guard let data else {
      try? FileManager.default.removeItem(at: file(key))
      return
    }
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    try? data.write(to: file(key), options: .atomic)
  }
}
