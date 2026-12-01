import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization

/// The library gave no bytes for too long.
struct Stalled: Error {}

/// Reads one file of a photo, and does not wait for ever for one that gives no bytes: that one is left behind.
func readWatched(
  _ context: UploadContext, _ key: DeviceKey, _ part: OriginalPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
  take: @escaping @Sendable (Data) throws -> Void
) async throws {
  let beats = Mutex(0)
  let (ends, end) = AsyncStream<Result<Void, any Error>>.makeStream()
  let reading = Task {
    do {
      try await context.originals.read(key, part, network: network) { fraction in
        beats.withLock { $0 += 1 }
        progress(fraction)
      } take: { data in
        beats.withLock { $0 += 1 }
        try take(data)
      }
      end.yield(.success(()))
    } catch {
      end.yield(.failure(error))
    }
  }
  let watching = Task {
    var last = -1
    while (try? await context.clock.sleep(for: context.limits.stall)) != nil {
      let now = beats.withLock { $0 }
      if now == last {
        end.yield(.failure(Stalled()))
        return
      }
      last = now
    }
  }
  defer {
    reading.cancel()
    watching.cancel()
  }
  for await result in ends { return try result.get() }
  // Cancelled.
  throw CancellationError()
}

func digest(_ context: UploadContext, _ key: DeviceKey, _ part: OriginalPart, network: Bool) async throws -> Data {
  let sha1 = Mutex(Insecure.SHA1())
  try await readWatched(context, key, part, network: network, progress: { _ in }) { data in sha1.withLock { $0.update(data: data) } }
  return sha1.withLock { Data($0.finalize()) }
}

/// A photo that has to be read before it can be sent: fetched from iCloud, kept on the disk because nobody knows its size, or
/// hashed because the user wants it now.
struct Preparing: Sendable {
  enum Mode: Sendable { case stage, hash }

  let context: UploadContext
  let item: BackupItem
  let kind: UploadKind
  let mode: Mode
  /// Its bytes may come from iCloud.
  let network: Bool

  enum End: Sendable {
    case staged(StagedPhoto)
    case hashed(sha1: Data, paired: Data?)
    /// Others are in the way.
    case full
    case noSpace, noNetwork, noAccess, withdrawn
    case failed(UploadError)
    case broken(any Error)

    var isStaged: Bool { if case .staged = self { true } else { false } }
  }

  func run() async -> End {
    let (ends, post) = AsyncStream<End>.makeStream()
    let preparing = Task {
      let end = await prepare()
      post.yield(end)
      return end
    }
    let stopping = Task { if let why = await context.untilStopped(item, kind) { post.yield(end(of: why)) } }
    var first: End?
    for await end in ends {
      first = end
      break
    }
    stopping.cancel()
    preparing.cancel()
    // It may have become ready in the same moment: nothing of it stays behind.
    let prepared = await preparing.value
    if let first, !first.isStaged, case let .staged(photo) = prepared { photo.delete() }
    return first ?? prepared
  }

  private func end(of why: GaveUp) -> End {
    switch why {
    case .changed: .failed(.changed)
    case .gone: .failed(.gone)
    default: .withdrawn
    }
  }

  private func prepare() async -> End {
    let made = Mutex<[StagedWriter]>([])
    let files = Mutex<[StagedFile]>([])
    func discard() {
      files.withLock { $0 }.forEach { $0.delete() }
      made.withLock { $0 }.forEach { $0.cancel() }
    }
    do {
      guard let before = try await context.originals.photo(item.device) else { return .failed(.gone) }
      if before.photo.version != item.version { return .failed(.changed) }
      var digests: [Data?] = []
      for part in OriginalPart.allCases where part == .photo || item.isLivePhoto {
        do {
          digests.append(try await read(part, made, files))
        } catch OriginalError.gone where part == .pairedVideo {
          digests.append(nil)
        }
      }
      let after = try await context.originals.photo(item.device)
      guard let after, after.photo.version == item.version, let sha1 = digests[0] else {
        discard()
        return .failed(after == nil ? .gone : .changed)
      }
      try Task.checkCancellation()
      if mode == .hash { return .hashed(sha1: sha1, paired: digests.count > 1 ? digests[1] : nil) }
      let staged = files.withLock { $0 }
      return .staged(StagedPhoto(version: item.version, photo: staged[0], video: staged.count > 1 ? staged[1] : nil))
    } catch {
      discard()
      return Self.end(error, isInCloud: network)
    }
  }

  private static func end(_ error: any Error, isInCloud: Bool) -> End {
    switch error {
    case is CancellationError: .withdrawn
    case is Stalled: .failed(isInCloud ? .cloud : .unreadable)
    case Staging.Refused.full: .full
    case Staging.Refused.noSpace, OriginalError.noSpace: .noSpace
    case OriginalError.noNetwork: .noNetwork
    case OriginalError.noAccess: .noAccess
    case OriginalError.gone: .failed(.gone)
    case OriginalError.inCloud: .failed(.cloud)
    case OriginalError.unreadable: .failed(isInCloud ? .cloud : .unreadable)
    default: .broken(error)
    }
  }

  private func read(
    _ part: OriginalPart, _ made: borrowing Mutex<[StagedWriter]>, _ files: borrowing Mutex<[StagedFile]>
  ) async throws -> Data {
    if mode == .hash { return try await digest(context, item.device, part, network: false) }
    let writer = try context.staging.create(mates: files.withLock { $0 })
    made.withLock { $0.append(writer) }
    // The photo is most of the waiting, the moving part most of the bytes.
    let parts = item.isLivePhoto ? 2.0 : 1.0, done = part == .photo ? 0.0 : 1.0
    try await readWatched(context, item.device, part, network: network) { [context, item, kind] fraction in
      context.board.show(item, kind, .fetching((done + fraction) / parts))
    } take: { try writer.write($0) }
    let file = try writer.finish()
    made.withLock { $0.removeAll { $0 === writer } }
    files.withLock { $0.append(file) }
    return file.sha1
  }
}
