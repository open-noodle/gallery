import CryptoKit
import Foundation
import Synchronization

/// Files in `folder`, at most `limit` bytes of them, those not used for longest removed first. One process, any thread, blocking.
///
/// The folder is the index: a name is the hash of its key, and its time is when it was last used. So the system may clear it any
/// time, which is a miss and nothing else, and nothing has to be kept in step. A file is written beside and renamed, so one cut
/// short never gets a name. Evicting makes room for what has arrived: without a server nothing arrives, so nothing goes.
final class DiskCache: Sendable {
  private struct Entry {
    var size: Int
    /// Seconds since 1970.
    var used: Double
  }

  private struct State {
    /// Nil until the folder was read, which is needed to make room and not to read a file.
    var entries: [String: Entry]?
    var total = 0
    /// Read before the folder was.
    var early: [String: Double] = [:]
    var limit: Int
  }

  private let folder: URL
  private let now: @Sendable () -> Double
  private let state: Mutex<State>

  /// Once an hour is enough to tell what was used lately, and a write per photo drawn is not.
  private static let touch = 3_600.0
  private static let part = ".part"

  init(_ folder: URL, limit: Int, now: @escaping @Sendable () -> Double = { Date().timeIntervalSince1970 }) {
    self.folder = folder
    self.now = now
    state = Mutex(State(limit: limit))
  }

  var size: Int { state.withLock { load(&$0); return $0.total } }

  /// A smaller one holds from the next write on.
  func setLimit(_ limit: Int) { state.withLock { $0.limit = limit } }

  /// Reads the folder, so that nobody has to wait for that later.
  func prepare() { state.withLock { load(&$0) } }

  func get(_ key: String) -> Data? {
    let name = Self.name(key), file = file(name)
    // A file is whole: it is renamed when it is. The first photos of a start do not wait for a list of a hundred thousand.
    let known = state.withLock { state -> Entry?? in state.entries.map { $0[name] } }
    if case .some(.none) = known { return nil }
    let data = (try? Data(contentsOf: file)).flatMap { $0.isEmpty ? nil : $0 }
    let time = now()
    let touched = state.withLock { state -> Bool in
      guard state.entries != nil else {
        if data != nil { state.early[name] = time }
        return false
      }
      guard var entry = state.entries?[name] else { return false }
      guard let data, data.count == entry.size else {
        state.total -= entry.size
        state.entries?[name] = nil
        try? FileManager.default.removeItem(at: file)
        return false
      }
      guard time - entry.used > Self.touch else { return false }
      entry.used = time
      state.entries?[name] = entry
      return true
    }
    if touched { Self.stamp(file, time) }
    if let known, let entry = known, data?.count != entry.size { return nil }
    return data
  }

  func contains(_ key: String) -> Bool {
    let name = Self.name(key)
    if let known = state.withLock({ $0.entries.map { $0[name] != nil } }) { return known }
    return FileManager.default.fileExists(atPath: file(name).path)
  }

  /// A cache that cannot be written to is an empty one.
  func put(_ key: String, _ data: Data) {
    let name = Self.name(key), file = file(name), part = folder.appendingPathComponent(name + Self.part)
    state.withLock { state in
      guard data.count <= state.limit else { return }
      load(&state)
      do {
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        try data.write(to: part, options: Self.options)
        guard rename(part.path, file.path) == 0 else { throw CocoaError(.fileWriteUnknown) }
      } catch {
        try? FileManager.default.removeItem(at: part)
        return
      }
      let time = now()
      state.total += data.count - (state.entries?[name]?.size ?? 0)
      state.entries?[name] = Entry(size: data.count, used: time)
      trim(&state, keeping: name)
    }
  }

  func remove(_ key: String) {
    let name = Self.name(key)
    state.withLock { state in
      load(&state)
      guard let entry = state.entries?.removeValue(forKey: name) else { return }
      state.total -= entry.size
      try? FileManager.default.removeItem(at: file(name))
    }
  }

  func clear() {
    state.withLock { state in
      try? FileManager.default.removeItem(at: folder)
      state.entries = [:]
      state.early = [:]
      state.total = 0
    }
  }

  /// What has just arrived stays, also when the clock was set back since the others came.
  private func trim(_ state: inout State, keeping kept: String? = nil) {
    guard state.total > state.limit, let entries = state.entries else { return }
    // A tenth more than needed, or every write from now on would sort all of them.
    let goal = state.limit - state.limit / 10
    for (name, entry) in entries.sorted(by: { $0.value.used < $1.value.used }) {
      if state.total <= goal { return }
      if name == kept { continue }
      state.entries?[name] = nil
      state.total -= entry.size
      try? FileManager.default.removeItem(at: file(name))
    }
  }

  private func load(_ state: inout State) {
    guard state.entries == nil else { return }
    var read: [String: Entry] = [:]
    let time = now()
    let keys: Set<URLResourceKey> = [.fileSizeKey, .contentModificationDateKey, .isDirectoryKey]
    let walk = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: Array(keys))
    for case let found as URL in walk ?? FileManager.DirectoryEnumerator() {
      autoreleasepool {
        guard let values = try? found.resourceValues(forKeys: keys), values.isDirectory == false else { return }
        let name = found.lastPathComponent
        if name.hasSuffix(Self.part) {
          try? FileManager.default.removeItem(at: found)
        } else {
          let size = values.fileSize ?? 0
          // Not in the future, or it would outlive everything once the clock was set back.
          read[name] = Entry(size: size, used: min(values.contentModificationDate?.timeIntervalSince1970 ?? 0, time))
          state.total += size
        }
      }
    }
    // Nobody saw these being used.
    for (name, used) in state.early where read[name] != nil { read[name]?.used = used }
    state.early = [:]
    state.entries = read
    trim(&state)
  }

  // 256 folders: a file system lists a hundred thousand files in one slowly.
  private func file(_ name: String) -> URL { folder.appendingPathComponent(String(name.prefix(2))).appendingPathComponent(name) }

  private static func name(_ key: String) -> String {
    SHA256.hash(data: Data(key.utf8)).prefix(16).map { ($0 < 16 ? "0" : "") + String($0, radix: 16) }.joined()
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
