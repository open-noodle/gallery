import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// Files that were read from the library, until they are sent. PhotoKit hands all files of the app over on one queue
/// (measured), so a file is never read as slowly as a connection takes it: that would hold up every other one, hashing
/// included. Small ones stay in memory. The rest is swept at the start: what was not sent is read again.
public final class Staging: Sendable {
  /// What all of them may take together.
  public static let cap: Int64 = 1 << 30
  /// What stays free on the device while something is fetched from iCloud.
  public static let reserve: Int64 = 2 << 30
  /// The same for what is on the device anyway and copied for as long as it is sent: who has little space needs a backup most.
  public static let localReserve: Int64 = 256 << 20
  /// What stays in memory, of one file.
  static let inMemory = 8 << 20

  enum Refused: Error, Equatable {
    /// Others are in the way; alone it may be larger than the cap.
    case full
    /// Less than the reserve would stay free.
    case noSpace
  }

  private let folder: URL
  private let cap: Int64
  private let reserve: Int64
  private let localReserve: Int64
  fileprivate let inMemory: Int
  private let freeSpace: @Sendable () -> Int64
  private let used = Mutex<[UUID: Int64]>([:])

  /// `folder` is ours alone, and not in backups.
  public convenience init(_ folder: URL, freeSpace: @escaping @Sendable () -> Int64) {
    self.init(
      folder, cap: Self.cap, reserve: Self.reserve, localReserve: Self.localReserve, inMemory: Self.inMemory, freeSpace: freeSpace
    )
  }

  init(
    _ folder: URL, cap: Int64, reserve: Int64, localReserve: Int64, inMemory: Int, freeSpace: @escaping @Sendable () -> Int64
  ) {
    self.folder = folder
    self.cap = cap
    self.reserve = reserve
    self.localReserve = localReserve
    self.inMemory = inMemory
    self.freeSpace = freeSpace
  }

  public func sweep() {
    used.withLock { $0 = [:] }
    try? FileManager.default.removeItem(at: folder)
    var attributes: [FileAttributeKey: Any] = [:]
    #if os(iOS)
    attributes[.protectionKey] = FileProtectionType.completeUntilFirstUserAuthentication
    #endif
    try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true, attributes: attributes)
  }

  var isEmpty: Bool { used.withLock { $0.isEmpty } }
  var total: Int64 { used.withLock { $0.values.reduce(0, +) } }

  /// `mates` are parts of the same photo, which are never in its way.
  func create(fromCloud: Bool, mates: [StagedFile] = []) throws -> StagedWriter {
    if fromCloud, freeSpace() < reserve { throw Refused.noSpace }
    let id = UUID()
    used.withLock { $0[id] = 0 }
    return StagedWriter(self, id, folder.appendingPathComponent(id.uuidString), fromCloud: fromCloud, mates: Set(mates.map(\.id)))
  }

  fileprivate func grow(_ id: UUID, by count: Int, mates: Set<UUID>) throws {
    try used.withLock { used in
      // Cancelled, and whoever reads it has not heard of it.
      guard used[id] != nil else { throw Refused.full }
      let others = used.keys.contains { $0 != id && !mates.contains($0) }
      if others, used.values.reduce(0, +) + Int64(count) > cap { throw Refused.full }
      used[id, default: 0] += Int64(count)
    }
  }

  fileprivate func checkSpace(_ count: Int, fromCloud: Bool) throws {
    if freeSpace() - Int64(count) < (fromCloud ? reserve : localReserve) { throw Refused.noSpace }
  }

  fileprivate func remove(_ id: UUID, _ url: URL) {
    try? FileManager.default.removeItem(at: url)
    used.withLock { _ = $0.removeValue(forKey: id) }
  }
}

/// Written by one thread at a time.
final class StagedWriter: Sendable {
  private struct State {
    var sha1 = Insecure.SHA1()
    var size: Int64 = 0
    var memory = Data()
    var file: FileHandle?
    var sinceCheck = 0
    var isOver = false
  }

  private static let checkEvery = 16 << 20
  private let staging: Staging
  private let id: UUID
  private let url: URL
  private let fromCloud: Bool
  private let mates: Set<UUID>
  private let state = Mutex(State())

  fileprivate init(_ staging: Staging, _ id: UUID, _ url: URL, fromCloud: Bool, mates: Set<UUID>) {
    self.staging = staging
    self.id = id
    self.url = url
    self.fromCloud = fromCloud
    self.mates = mates
  }

  func write(_ data: Data) throws {
    try staging.grow(id, by: data.count, mates: mates)
    try state.withLock { state in
      if state.isOver { throw Staging.Refused.full }
      state.sha1.update(data: data)
      state.size += Int64(data.count)
      if state.file == nil, state.memory.count + data.count <= staging.inMemory { return state.memory.append(data) }
      try toDisk(&state, data)
    }
  }

  private func toDisk(_ state: inout State, _ data: Data) throws {
    let isFirst = state.file == nil
    state.sinceCheck += data.count
    if isFirst || state.sinceCheck >= Self.checkEvery {
      state.sinceCheck = 0
      try staging.checkSpace(data.count + state.memory.count, fromCloud: fromCloud)
    }
    do {
      if isFirst {
        guard FileManager.default.createFile(atPath: url.path, contents: nil) else { throw Staging.Refused.noSpace }
        state.file = try FileHandle(forWritingTo: url)
        try state.file?.write(contentsOf: state.memory)
        state.memory = Data()
      }
      try state.file?.write(contentsOf: data)
    } catch {
      throw Staging.Refused.noSpace
    }
  }

  func finish() throws -> StagedFile {
    try state.withLock { state in
      state.isOver = true
      do {
        try state.file?.close()
      } catch {
        throw Staging.Refused.noSpace
      }
      return StagedFile(
        staging: staging, id: id, url: url, memory: state.file == nil ? state.memory : nil, size: state.size,
        sha1: Data(state.sha1.finalize())
      )
    }
  }

  func cancel() {
    state.withLock { state in
      state.isOver = true
      state.memory = Data()
      try? state.file?.close()
    }
    staging.remove(id, url)
  }
}

struct StagedFile: Sendable {
  fileprivate let staging: Staging
  fileprivate let id: UUID
  let url: URL
  fileprivate let memory: Data?
  let size: Int64
  let sha1: Data

  /// On a thread that may wait.
  func read(_ take: (Data) throws -> Void) throws {
    if let memory { return try take(memory) }
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    // Each block would else stay until the thread has nothing to do any more.
    while try autoreleasepool(invoking: {
      guard let piece = try handle.read(upToCount: 256 * 1024), !piece.isEmpty else { return false }
      try take(piece)
      return true
    }) {}
  }

  func delete() { staging.remove(id, url) }
}

/// Files of one version of a photo.
struct StagedPhoto: Sendable {
  let version: DeviceVersion
  let files: [OriginalPart: StagedFile]

  subscript(part: OriginalPart) -> StagedFile? { files[part] }
  func delete() { files.values.forEach { $0.delete() } }
}
