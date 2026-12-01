import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// Photos that were fetched from iCloud, or prepared, until they are sent. Swept at the start: what is not sent is fetched again.
public final class Staging: Sendable {
  /// What all of them may take together.
  public static let cap: Int64 = 1 << 30
  /// What stays free on the device.
  public static let reserve: Int64 = 2 << 30

  enum Refused: Error, Equatable {
    /// Others are in the way; alone it may be larger than the cap.
    case full
    /// Less than the reserve would stay free.
    case noSpace
  }

  private let folder: URL
  private let cap: Int64
  private let reserve: Int64
  private let freeSpace: @Sendable () -> Int64
  private let used = Mutex<[URL: Int64]>([:])

  /// `folder` is ours alone, and not in backups.
  public init(_ folder: URL, cap: Int64 = Staging.cap, reserve: Int64 = Staging.reserve, freeSpace: @escaping @Sendable () -> Int64) {
    self.folder = folder
    self.cap = cap
    self.reserve = reserve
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
  /// Whether more can be staged now.
  var hasSpace: Bool { freeSpace() >= reserve }

  /// `mates` are parts of the same photo, which are never in its way.
  func create(mates: [StagedFile] = []) throws -> StagedWriter {
    guard hasSpace else { throw Refused.noSpace }
    let url = folder.appendingPathComponent(UUID().uuidString)
    let isMade = FileManager.default.createFile(atPath: url.path, contents: nil)
    guard isMade, let handle = try? FileHandle(forWritingTo: url) else { throw Refused.noSpace }
    used.withLock { $0[url] = 0 }
    return StagedWriter(self, url, handle, mates: Set(mates.map(\.url)))
  }

  fileprivate func grow(_ url: URL, by count: Int, mates: Set<URL>, checksSpace: Bool) throws {
    if checksSpace, freeSpace() - Int64(count) < reserve { throw Refused.noSpace }
    try used.withLock { used in
      // Cancelled, and whoever reads it has not heard of it.
      guard used[url] != nil else { throw Refused.full }
      let others = used.keys.contains { $0 != url && !mates.contains($0) }
      if others, used.values.reduce(0, +) + Int64(count) > cap { throw Refused.full }
      used[url, default: 0] += Int64(count)
    }
  }

  fileprivate func remove(_ url: URL) {
    try? FileManager.default.removeItem(at: url)
    used.withLock { _ = $0.removeValue(forKey: url) }
  }

  fileprivate func file(_ url: URL, _ size: Int64, _ sha1: Data) -> StagedFile { StagedFile(staging: self, url: url, size: size, sha1: sha1) }
}

/// Written by one thread at a time.
final class StagedWriter: Sendable {
  private struct State {
    var sha1 = Insecure.SHA1()
    var size: Int64 = 0
    var sinceCheck = 0
  }

  private static let checkEvery = 16 << 20
  private let staging: Staging
  private let url: URL
  private let mates: Set<URL>
  private let handle: FileHandle
  private let state = Mutex(State())

  fileprivate init(_ staging: Staging, _ url: URL, _ handle: FileHandle, mates: Set<URL>) {
    self.staging = staging
    self.url = url
    self.handle = handle
    self.mates = mates
  }

  func write(_ data: Data) throws {
    let checks = state.withLock { state in
      state.sinceCheck += data.count
      defer { if state.sinceCheck >= Self.checkEvery { state.sinceCheck = 0 } }
      return state.sinceCheck >= Self.checkEvery
    }
    try staging.grow(url, by: data.count, mates: mates, checksSpace: checks)
    do {
      try handle.write(contentsOf: data)
    } catch {
      throw Staging.Refused.noSpace
    }
    state.withLock { state in
      state.sha1.update(data: data)
      state.size += Int64(data.count)
    }
  }

  func finish() throws -> StagedFile {
    do {
      try handle.close()
    } catch {
      throw Staging.Refused.noSpace
    }
    let (size, sha1) = state.withLock { ($0.size, Data($0.sha1.finalize())) }
    return staging.file(url, size, sha1)
  }

  func cancel() {
    try? handle.close()
    staging.remove(url)
  }
}

struct StagedFile: Sendable {
  fileprivate let staging: Staging
  let url: URL
  let size: Int64
  let sha1: Data

  /// On a thread that may wait.
  func read(_ take: (Data) throws -> Void) throws {
    let handle = try FileHandle(forReadingFrom: url)
    defer { try? handle.close() }
    while let piece = try handle.read(upToCount: 256 * 1024), !piece.isEmpty { try take(piece) }
  }

  func delete() { staging.remove(url) }
}

/// One version of a photo.
struct StagedPhoto: Sendable {
  let version: DeviceVersion
  let photo: StagedFile
  let video: StagedFile?

  func delete() {
    photo.delete()
    video?.delete()
  }
}
