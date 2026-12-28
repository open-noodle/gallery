import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Synchronization

enum Reading: Hashable, Sendable {
  /// The photo was `job.version` from before the first byte to after the last.
  case bytes(sha1: Data, paired: Data?)
  case failed(HashFailure)
  case inCloud, noNetwork, noSpace, noAccess
  /// Cancelled.
  case stopped
}

/// Reads whole photos, and does not wait for ever for one that gives no bytes.
final class PhotoFiles: Sendable {
  private let library: any PhotoLibrary
  private let reader: any PhotoReader
  private let clock: any Clock<Duration>
  private let stall: Duration
  /// Reads that were left behind and have not ended.
  let stuck = LiveValue(0)

  init(_ library: any PhotoLibrary, _ reader: any PhotoReader, _ clock: any Clock<Duration>, stall: Duration) {
    self.library = library
    self.reader = reader
    self.clock = clock
    self.stall = stall
  }

  func read(_ job: HashJob, network: Bool, progress: @escaping @Sendable (Double) -> Void) async -> Reading {
    do {
      if let reason = try await outdated(job) { return .failed(reason) }
      let sha1 = try await digest(job.key, .current, network, progress)
      let paired = job.isLivePhoto ? try await video(job.key, network, progress) : nil
      if let reason = try await outdated(job) { return .failed(reason) }
      return .bytes(sha1: sha1, paired: paired)
    } catch is CancellationError {
      return .stopped
    } catch is Stalled {
      return .failed(.stalled)
    } catch PhotoReadError.inCloud {
      return .inCloud
    } catch PhotoReadError.noNetwork {
      return .noNetwork
    } catch PhotoReadError.noSpace {
      return .noSpace
    } catch PhotoReadError.noAccess {
      return .noAccess
    } catch PhotoReadError.gone {
      return .failed(.gone)
    } catch {
      return library.access().canRead ? .failed(.unreadable) : .noAccess
    }
  }

  private func outdated(_ job: HashJob) async throws -> HashFailure? {
    let photo = try await library.photos([job.key]).first
    if photo == nil, !library.access().canRead { throw PhotoReadError.noAccess }
    return photo.map { $0.version == job.version ? nil : .changing } ?? .gone
  }

  /// A photo that calls itself a Live Photo and has no video, or one whose video is damaged or empty, is hashed by its photo: the upload
  /// reads the video again and asks the user when it still cannot. iCloud, the network, a full disk
  /// and a read that gives no bytes are in the way of the whole photo for now, as before.
  private func video(_ key: DeviceKey, _ network: Bool, _ progress: @escaping @Sendable (Double) -> Void) async throws -> Data? {
    do {
      return try await digest(key, .pairedVideo, network, progress)
    } catch PhotoReadError.gone, PhotoReadError.unreadable {
      return nil
    }
  }

  private struct Stalled: Error {}
  private enum State { case reading, left, ended }

  private func digest(
    _ key: DeviceKey, _ part: PhotoPart, _ network: Bool, _ progress: @escaping @Sendable (Double) -> Void
  ) async throws -> Data {
    let sha1 = Mutex(Insecure.SHA1())
    let beats = Mutex(0)
    let bytes = Mutex(0)
    let (ends, end) = AsyncStream<Result<Void, any Error>>.makeStream()
    let state = Mutex(State.reading)
    // Not a child: one that hangs cannot be waited for, only left behind.
    let task = Task { [reader, stuck] in
      let result: Result<Void, any Error>
      do {
        try await reader.read(key, part, network: network) { fraction in
          beats.withLock { $0 += 1 }
          progress(fraction)
        } take: { data in
          beats.withLock { $0 += 1 }
          sha1.withLock { $0.update(data: data) }
          bytes.withLock { $0 += data.count }
        }
        result = .success(())
      } catch {
        result = .failure(error)
      }
      end.yield(result)
      state.withLock { state in
        if state == .left { stuck.update { $0 -= 1 } }
        state = .ended
      }
    }
    let watch = Task { [clock, stall] in
      var last = 0
      while (try? await clock.sleep(for: stall)) != nil {
        let now = beats.withLock { $0 }
        if now == last {
          end.yield(.failure(Stalled()))
          return
        }
        last = now
      }
    }
    defer {
      task.cancel()
      watch.cancel()
    }
    for await result in ends {
      if case .failure(is Stalled) = result {
        state.withLock { state in
          guard state == .reading else { return }
          stuck.update { $0 += 1 }
          state = .left
        }
      }
      try result.get()
      // PhotoKit can end a reading well and have given nothing. No photo is that: the server refuses such a file, and its
      // checksum would be the same for every one of them.
      if bytes.withLock({ $0 }) == 0 { throw PhotoReadError.unreadable("empty") }
      return sha1.withLock { Data($0.finalize()) }
    }
    throw CancellationError()
  }
}
