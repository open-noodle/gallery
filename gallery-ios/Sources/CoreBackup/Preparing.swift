import CoreAPI
import CoreModel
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

/// A photo is read as a whole before it is sent, see `Staging`; from iCloud, if it may.
struct Preparing: Sendable {
  let context: UploadContext
  let item: BackupItem
  let kind: UploadKind
  let parts: [OriginalPart]
  /// Its bytes may come from iCloud.
  let network: Bool

  enum End: Sendable {
    case staged(StagedPhoto)
    /// Others are in the way.
    case full
    case noSpace, noNetwork, noAccess, withdrawn
    /// Only there, and it may not come from there now.
    case inCloud
    case failed(UploadError)
    case broken(any Error)

    var isStaged: Bool { if case .staged = self { true } else { false } }
  }

  /// What has to be read of a photo for what it needs.
  static func parts(of item: BackupItem) -> [OriginalPart] {
    if item.task != .upload { return [.pairedVideo] }
    return item.isLivePhoto ? [.photo, .pairedVideo] : [.photo]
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
    var files: [OriginalPart: StagedFile] = [:]
    func discard() { for file in files.values { file.delete() } }
    do {
      guard let before = try await context.originals.photo(item.device) else { return .failed(.gone) }
      if before.photo.version != item.version { return .failed(.changed) }
      for part in parts {
        do {
          files[part] = try await read(part, mates: Array(files.values))
        } catch OriginalError.gone where part == .pairedVideo {
          // It calls itself a Live Photo and has no video: `Transfer` asks the user (`UploadError.noMotion`).
        } catch OriginalError.unreadable where part == .pairedVideo && !network {
          // Damaged here. From iCloud it may be iCloud's doing, which is tried again as any fetch is.
        }
      }
      let after = try await context.originals.photo(item.device)
      guard let after, after.photo.version == item.version else {
        discard()
        return .failed(after == nil ? .gone : .changed)
      }
      try Task.checkCancellation()
      return .staged(StagedPhoto(version: item.version, files: files))
    } catch {
      discard()
      return end(error)
    }
  }

  private func end(_ error: any Error) -> End {
    switch error {
    case is CancellationError: .withdrawn
    case is Stalled, OriginalError.unreadable: .failed(network ? .cloud : .unreadable)
    case Staging.Refused.full: .full
    case Staging.Refused.noSpace, OriginalError.noSpace: .noSpace
    case OriginalError.noNetwork: .noNetwork
    case OriginalError.noAccess: .noAccess
    case OriginalError.gone: .failed(.gone)
    case OriginalError.inCloud: network ? .failed(.cloud) : .inCloud
    default: .broken(error)
    }
  }

  private func read(_ part: OriginalPart, mates: [StagedFile]) async throws -> StagedFile {
    let writer = try context.staging.create(fromCloud: network, mates: mates)
    do {
      let done = Double(mates.count), all = Double(parts.count)
      try await readWatched(context, item.device, part, network: network) { [context, item, kind] fraction in
        context.board.show(item, kind, .fetching((done + fraction) / all))
      } take: { try writer.write($0) }
      try Task.checkCancellation()
      let file = try writer.finish()
      // A reading that ended well and gave nothing. The server refuses such a file, so it is not sent: an empty video is no
      // video, as a missing one, and an empty photo could not be read.
      if file.size == 0 {
        file.delete()
        throw part == .pairedVideo ? OriginalError.gone : OriginalError.unreadable
      }
      return file
    } catch {
      writer.cancel()
      throw error
    }
  }
}
