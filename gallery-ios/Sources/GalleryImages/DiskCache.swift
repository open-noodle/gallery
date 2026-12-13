import CryptoKit
import Foundation
import Synchronization

/// Files in `folder`, at most `limit` bytes of them, those not used for longest removed first. One process, any thread, blocking.
///
/// The folder is the index: a name is the hash of its key, and its time is when it was last used. So the system may clear it any
/// time, which is a miss and nothing else, and nothing has to be kept in step. A file is written beside and renamed, so one cut
/// short never gets a name. Evicting makes room for what has arrived: without a server nothing arrives, so nothing goes.
///
/// Whoever reads waits for nothing that is long: the folder is listed, and what goes is sorted, without the lock.
final class DiskCache: Sendable {
  /// Of a file. Half a million of them fit into memory.
  struct Name: Hashable, Sendable {
    fileprivate let high: UInt64
    fileprivate let low: UInt64

    init(_ key: String) {
      let hash = SHA256.hash(data: Data(key.utf8)).withUnsafeBytes { $0.loadUnaligned(as: (UInt64, UInt64).self) }
      (high, low) = (UInt64(bigEndian: hash.0), UInt64(bigEndian: hash.1))
    }

    fileprivate init?(file: String) {
      guard file.utf8.count == 32, let high = UInt64(file.prefix(16), radix: 16), let low = UInt64(file.suffix(16), radix: 16)
      else { return nil }
      (self.high, self.low) = (high, low)
    }

    fileprivate var text: String {
      [high, low].map { part in
        let digits = String(part, radix: 16)
        return String(repeating: "0", count: 16 - digits.count) + digits
      }.joined()
    }
  }

  struct Entry: Equatable {
    var size: Int
    /// Seconds since 1970.
    var used: Double
  }

  /// What became of a file that was brought before anybody asked for it.
  enum Brought { case kept, full }

  private struct State {
    /// Nil until the folder was read, which is needed to make room and not to read a file.
    var entries: [Name: Entry]?
    var total = 0
    /// Read before the folder was.
    var early: [Name: Double] = [:]
    /// While the folder is being read: what came, and, as nil, what went.
    var meanwhile: [Name: Entry?]? = [:]
    var limit: Int
    var isTrimming = false
    /// How often.
    var cleared = 0
    /// When something was used last. Never goes back, as the clock may, so that what came last is never the first to go.
    var clock = 0.0
    /// Those somebody counts, and how many of them are here.
    var followed = Set<Name>()
    var present = 0
    var changed: @Sendable () -> Void = {}

    mutating func set(_ name: Name, _ entry: Entry) {
      if entries == nil {
        meanwhile?[name] = entry
        return
      }
      let old = entries?.updateValue(entry, forKey: name)
      total += entry.size - (old?.size ?? 0)
      if old == nil, followed.contains(name) { present += 1 }
      meanwhile?[name] = entry
    }

    mutating func drop(_ name: Name) {
      meanwhile?[name] = .some(nil)
      guard let old = entries?.removeValue(forKey: name) else { return }
      total -= old.size
      if followed.contains(name) { present -= 1 }
    }

    mutating func tick(_ now: Double) -> Double {
      clock = max(now, clock + 0.001)
      return clock
    }
  }

  private let folder: URL
  private let now: @Sendable () -> Double
  private let state: Mutex<State>
  private let reading = Mutex(())
  /// Runs what takes a while.
  private let later: @Sendable (@escaping @Sendable () -> Void) -> Void
  /// For a test: what happens while the folder is read, or room is made, without the lock.
  private let meanwhile: @Sendable (Phase) -> Void

  enum Phase { case reading, trimming }

  /// Once an hour is enough to tell what was used lately, and a write per photo drawn is not.
  private static let touch = 3_600.0
  private static let part = ".part"
  /// Of this process: a file that is being written is not cut short.
  private static let run = UUID().uuidString

  /// Of the tests' kind: everything at once.
  static let atOnce: @Sendable (@escaping @Sendable () -> Void) -> Void = { $0() }
  static let inBackground: @Sendable (@escaping @Sendable () -> Void) -> Void = { queue.async(execute: $0) }
  private static let queue = DispatchQueue(label: "pictures.cache", qos: .utility)

  init(
    _ folder: URL, limit: Int, now: @escaping @Sendable () -> Double = { Date().timeIntervalSince1970 },
    later: @escaping @Sendable (@escaping @Sendable () -> Void) -> Void = DiskCache.inBackground,
    meanwhile: @escaping @Sendable (Phase) -> Void = { _ in }
  ) {
    self.folder = folder
    self.now = now
    self.later = later
    self.meanwhile = meanwhile
    state = Mutex(State(limit: limit))
  }

  var size: Int {
    prepare()
    return state.withLock { $0.total }
  }

  var limit: Int { state.withLock { $0.limit } }

  /// A tenth below the limit. That far files are removed when there are too many, or every write from then on would sort all of
  /// them; and only that far files are brought that nobody asked for, or what they push out would be brought again, for ever.
  static func fill(_ limit: Int) -> Int { limit - limit / 10 }

  /// A smaller one makes room at once, and nobody who reads waits for that.
  func setLimit(_ limit: Int) {
    let isLess = state.withLock { state in
      defer { state.limit = limit }
      return limit < state.limit
    }
    guard isLess else { return }
    later { [weak self] in
      self?.prepare()
      self?.trimIfNeeded()
    }
  }

  /// Reads the folder, so that nobody has to wait for that later.
  func prepare() { reading.withLock { _ in if state.withLock({ $0.entries == nil }) { read() } } }

  /// Reads it again: the system may have removed some of it.
  func check() { reading.withLock { _ in read() } }

  /// Counts those of `names` that are here from now on. `changed` comes with every one that does or goes, on whoever is the cause.
  func follow(_ names: Set<Name>, changed: @escaping @Sendable () -> Void) {
    state.withLock { state in
      state.followed = names
      state.changed = changed
      Self.count(&state)
    }
  }

  var present: Int { state.withLock { $0.present } }

  func get(_ key: String) -> Data? {
    let name = Name(key), file = file(name)
    // A file is whole: it is renamed when it is. The first photos of a start do not wait for a list of a hundred thousand.
    let known = state.withLock { state -> Entry?? in state.entries.map { $0[name] } }
    if case .some(.none) = known { return nil }
    let data = (try? Data(contentsOf: file)).flatMap { $0.isEmpty ? nil : $0 }
    let time = now()
    var isGone = false
    let touched = state.withLock { state -> Bool in
      guard state.entries != nil else {
        if data != nil { state.early[name] = time }
        return false
      }
      guard var entry = state.entries?[name] else { return false }
      guard let data, data.count == entry.size else {
        state.drop(name)
        try? FileManager.default.removeItem(at: file)
        isGone = true
        return false
      }
      guard time - entry.used > Self.touch else { return false }
      entry.used = state.tick(time)
      state.set(name, entry)
      return true
    }
    if isGone { tell() }
    if touched { Self.stamp(file, time) }
    if let known, let entry = known, data?.count != entry.size { return nil }
    return data
  }

  func contains(_ key: String) -> Bool { contains(Name(key)) }

  func contains(_ name: Name) -> Bool {
    if let known = state.withLock({ $0.entries.map { $0[name] != nil } }) { return known }
    return FileManager.default.fileExists(atPath: file(name).path)
  }

  /// A cache that cannot be written to is an empty one.
  func put(_ key: String, _ data: Data) {
    guard data.count <= limit else { return }
    _ = write(Name(key), data) { _ in true }
    // Room can only be made once it is known what is there.
    if state.withLock({ $0.entries != nil }) { trimIfNeeded() } else { later { [weak self] in self?.prepare() } }
  }

  /// For what nobody asked for yet, and where there is room for it: nothing goes for its sake. It counts as used at `used`, so
  /// what is worth less goes first.
  func bring(_ key: String, _ data: Data, used: Double) throws -> Brought {
    prepare()
    let name = Name(key)
    let time = min(max(used, 1), now())
    switch write(name, data, used: time, where: { $0.total + data.count <= Self.fill($0.limit) }) {
    case true?:
      Self.stamp(file(name), time)
      return .kept
    case false?: return .full
    case nil: throw ImageError.unavailable
    }
  }

  /// Nil when it cannot be written, false when it may not.
  private func write(_ name: Name, _ data: Data, used: Double? = nil, where isWelcome: (State) -> Bool) -> Bool? {
    let file = file(name), part = folder.appendingPathComponent("\(name.text).\(UUID().uuidString).\(Self.run)\(Self.part)")
    do {
      try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
      try data.write(to: part, options: Self.options)
    } catch {
      try? FileManager.default.removeItem(at: part)
      return nil
    }
    let result = state.withLock { state -> Bool? in
      guard isWelcome(state) else { return false }
      guard rename(part.path, file.path) == 0 else { return nil }
      state.set(name, Entry(size: data.count, used: used ?? state.tick(now())))
      return true
    }
    if result == true { tell() } else { try? FileManager.default.removeItem(at: part) }
    return result
  }

  func remove(_ key: String) {
    let name = Name(key)
    state.withLock { state in
      state.drop(name)
      try? FileManager.default.removeItem(at: file(name))
    }
    tell()
  }

  func clear() {
    state.withLock { state in
      try? FileManager.default.removeItem(at: folder)
      state.entries = [:]
      state.early = [:]
      // Whoever lists the folder now lists what is gone.
      state.meanwhile = state.meanwhile.map { _ in [:] }
      state.total = 0
      state.present = 0
      state.cleared += 1
    }
    tell()
  }

  private func tell() { state.withLock { $0.changed }() }

  private func trimIfNeeded() {
    let begins = state.withLock { state in
      guard state.entries != nil, state.total > state.limit, !state.isTrimming else { return false }
      state.isTrimming = true
      return true
    }
    if begins { later { [weak self] in self?.trim() } }
  }

  /// A few at a time, so that whoever reads waits a moment at most.
  private func trim() {
    while true {
      let entries = state.withLock { $0.entries ?? [:] }
      let oldest = entries.sorted { $0.value.used < $1.value.used }
      meanwhile(.trimming)
      var at = 0
      while at < oldest.count {
        let some = oldest[at..<min(at + 16, oldest.count)]
        at += some.count
        let isEnough = state.withLock { state in
          for (name, entry) in some {
            if state.total <= Self.fill(state.limit) { return true }
            // Used since, or another by now.
            guard state.entries?[name] == entry else { continue }
            state.drop(name)
            try? FileManager.default.removeItem(at: file(name))
          }
          return false
        }
        if isEnough { break }
      }
      tell()
      // What came meanwhile may have been too much again.
      let isOver = state.withLock { state in
        if state.total > state.limit { return false }
        state.isTrimming = false
        return true
      }
      if isOver { return }
    }
  }

  /// In `reading`.
  private func read() {
    let cleared = state.withLock { state in
      if state.meanwhile == nil { state.meanwhile = [:] }
      return state.cleared
    }
    let time = now()
    var found: [Name: Entry] = [:]
    let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey, .isDirectoryKey]
    let walk = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: Array(keys))
    for case let url as URL in walk ?? FileManager.DirectoryEnumerator() {
      autoreleasepool {
        guard let values = try? url.resourceValues(forKeys: keys), values.isDirectory == false else { return }
        let file = url.lastPathComponent
        if let name = Name(file: file) {
          // Not in the future, or it would outlive everything once the clock was set back.
          let used = min(values.contentModificationDate?.timeIntervalSince1970 ?? 0, time)
          found[name] = Entry(size: values.fileSize ?? 0, used: used)
        } else if !file.hasSuffix(Self.run + Self.part) {
          try? FileManager.default.removeItem(at: url)
        }
      }
    }
    meanwhile(.reading)
    state.withLock { state in
      if state.cleared != cleared { found = [:] }
      for (name, entry) in state.meanwhile ?? [:] { found[name] = entry }
      state.meanwhile = nil
      // Nobody saw these being used.
      for (name, used) in state.early where found[name] != nil { found[name]?.used = used }
      state.early = [:]
      if let before = state.entries {
        for (name, entry) in before where found[name]?.size == entry.size { found[name]?.used = entry.used }
      }
      state.entries = found
      state.total = found.values.reduce(0) { $0 + $1.size }
      state.clock = max(state.clock, time)
      Self.count(&state)
    }
    tell()
    trimIfNeeded()
  }

  private static func count(_ state: inout State) {
    state.present = state.entries.map { entries in state.followed.count { entries[$0] != nil } } ?? 0
  }

  // 256 folders: a file system lists a hundred thousand files in one slowly.
  private func file(_ name: Name) -> URL {
    let text = name.text
    return folder.appendingPathComponent(String(text.prefix(2))).appendingPathComponent(text)
  }

  private static func stamp(_ file: URL, _ time: Double) {
    try? FileManager.default.setAttributes([.modificationDate: Date(timeIntervalSince1970: time)], ofItemAtPath: file.path)
  }

  /// Pictures of the user's, so not readable before the phone was unlocked for the first time.
  private static var options: Data.WritingOptions {
    #if os(iOS)
      [.completeFileProtectionUntilFirstUserAuthentication]
    #else
      []
    #endif
  }
}
