import CoreAPI
import CoreModel
import Foundation

/// Takes photos out of the library of this device. The system asks the user; those that are gone come back, none when the user
/// declined.
public protocol PhotoRemover: Sendable {
  func remove(_ photos: [DeviceKey]) async throws -> Set<DeviceKey>
}

/// What lies between a plan and the photo library: the switch, and for copies the bytes, read now, and the server, asked
/// now. An inherited checksum, or one of yesterday, proves nothing.
public final class CheckedDeletion: DeviceDeletion {
  private let library: any PhotoLibrary
  private let files: PhotoFiles
  private let server: any CopyCheck
  private let remover: any PhotoRemover
  private let allowed: Bool

  public convenience init(
    _ library: any PhotoLibrary, _ reader: any PhotoReader, server: any CopyCheck, remover: any PhotoRemover
  ) {
    self.init(library, reader, server: server, remover: remover, allowed: DeviceDeletionSwitch.isOn)
  }

  /// `allowed` is for tests: what they remove is no photo.
  init(
    _ library: any PhotoLibrary, _ reader: any PhotoReader, server: any CopyCheck, remover: any PhotoRemover, allowed: Bool,
    clock: any Clock<Duration> = ContinuousClock(), stall: Duration = .seconds(30)
  ) {
    self.library = library
    files = PhotoFiles(library, reader, clock, stall: stall)
    self.server = server
    self.remover = remover
    self.allowed = allowed
  }

  public var isAllowed: Bool { allowed }

  /// A copy the device's index still lists but Photos no longer has is already removed: nobody is asked about it, and it is
  /// no refusal. When the library cannot be read, every copy is taken to be there and the system decides.
  public func deleteEverywhere(_ copies: [DeviceKey]) async -> CopyDeletion {
    guard allowed, !copies.isEmpty else { return CopyDeletion() }
    let there = (try? await library.photos(copies)).map { Set($0.map(\.key)) } ?? Set(copies)
    let gone = Set(copies.filter { !there.contains($0) })
    let asked = copies.filter { there.contains($0) }
    if asked.isEmpty { return CopyDeletion(deleted: gone) }
    let removed = await remove(asked, kept: [:])
    return removed.declined ? removed : CopyDeletion(deleted: removed.deleted.union(gone), kept: removed.kept)
  }

  public func check(_ copies: [DeviceKey]) async -> CheckedCopies {
    guard allowed else { return CheckedCopies() }
    var out = CheckedCopies(), digests: [DeviceKey: CopyDigest] = [:], versions: [DeviceKey: DeviceVersion] = [:]
    var photos = Dictionary(((try? await library.photos(copies)) ?? []).map { ($0.key, $0) }) { a, _ in a }
    // Deleting the cover of a burst deletes every frame of it.
    var frames: [DeviceKey: [DeviceKey]] = [:]
    for key in copies {
      guard let photo = photos[key], photo.burst?.role == .cover else { continue }
      do {
        let others = try await library.otherFrames(photo)
        frames[key] = others
        for frame in try await library.photos(others.filter { photos[$0] == nil }) { photos[frame.key] = frame }
      } catch {
        photos[key] = nil
        out.kept[key] = .unreadable
      }
    }
    var refused = out.kept, seen = Set<DeviceKey>()
    for key in copies + frames.values.joined() where refused[key] == nil && seen.insert(key).inserted {
      guard let photo = photos[key] else {
        refused[key] = .gone
        continue
      }
      switch await files.readNow(photo) {
      case let .success(digest):
        if photo.playbackStyle == .livePhoto, digest.video == nil {
          refused[key] = .incomplete
        } else {
          digests[key] = digest
          versions[key] = photo.version
        }
      case let .failure(refusal): refused[key] = refusal.reason
      }
    }
    if !digests.isEmpty { refused.merge(await server.refusals(digests)) { a, _ in a } }
    for key in copies {
      let others = frames[key] ?? []
      if let why = refused[key] ?? others.lazy.compactMap({ refused[$0] }).first {
        out.kept[key] = why
      } else if let version = versions[key] {
        out.sure[key] = version
        if frames[key] != nil { out.frames[key] = versions.filter { others.contains($0.key) } }
      }
    }
    return out
  }

  public func remove(_ checked: CheckedCopies) async -> CopyDeletion {
    guard allowed, !checked.sure.isEmpty else { return CopyDeletion(kept: checked.kept) }
    var kept = checked.kept
    let same = await stillAsChecked(library, checked.sure, kept: &kept)
    let sure = await withWholeBursts(library, same, kept: &kept, else: .differs) { cover, frame in
      checked.frames[cover]?[frame.key] == frame.version
    }
    if sure.isEmpty { return CopyDeletion(kept: kept) }
    return await remove(sure, kept: kept)
  }

  private func remove(_ keys: [DeviceKey], kept: [DeviceKey: CopyRefusal]) async -> CopyDeletion {
    let gone = (try? await remover.remove(keys)) ?? []
    return CopyDeletion(deleted: gone, kept: kept, declined: gone.isEmpty)
  }
}

/// Why a photo's bytes could not be read now; a `CopyRefusal` as an error.
struct Unread: Error {
  let reason: CopyRefusal
}

extension PhotoFiles {
  /// The bytes of `photo` as they are now on this device, never from iCloud: what is only there takes no room here, and
  /// fetching it to compare is not this check's to do.
  func readNow(_ photo: DevicePhoto) async -> Result<CopyDigest, Unread> {
    let isLive = photo.playbackStyle == .livePhoto
    let job = HashJob(
      row: 0, key: photo.key, name: photo.name, type: photo.type, isLivePhoto: isLive, version: photo.version, attempts: 0
    )
    switch await read(job, network: false, progress: { _ in }) {
    case let .bytes(sha1, paired): return .success(CopyDigest(photo: sha1, video: paired))
    case .inCloud, .noNetwork: return .failure(Unread(reason: .inCloud))
    case .failed(.changing): return .failure(Unread(reason: .differs))
    case .failed(.gone): return .failure(Unread(reason: .gone))
    case .failed, .noSpace, .noAccess, .stopped: return .failure(Unread(reason: .unreadable))
    }
  }
}

/// Of `checked`, those the library still has at the version they were checked at, read again just before the system is asked;
/// the others go to `kept`.
func stillAsChecked(
  _ library: any PhotoLibrary, _ checked: [DeviceKey: DeviceVersion], kept: inout [DeviceKey: CopyRefusal]
) async -> [DeviceKey] {
  var sure: [DeviceKey] = []
  let now = Dictionary(((try? await library.photos(Array(checked.keys))) ?? []).map { ($0.key, $0.version) }) { a, _ in a }
  for (key, version) in checked {
    if now[key] == version { sure.append(key) } else { kept[key] = now[key] == nil ? .gone : .differs }
  }
  return sure
}

extension PhotoLibrary {
  /// Every frame but the cover. Throws when not all of them can be seen: under limited access the system's picker gives out a
  /// burst's cover alone, and deleting it still takes every frame.
  fileprivate func otherFrames(_ cover: DevicePhoto) async throws -> [DeviceKey] {
    guard let burst = cover.burst else { return [] }
    guard access() == .full else { throw LibraryUnavailable("not every frame of a burst can be seen") }
    return try await frames(ofBurst: burst.id).filter { $0 != cover.key }
  }
}

/// `keys` without the covers of bursts that have a frame that is not safe to lose, now: the system deletes every frame with the
/// cover. Those go to `kept`, for the reason `why`.
func withWholeBursts(
  _ library: any PhotoLibrary, _ keys: [DeviceKey], kept: inout [DeviceKey: CopyRefusal], else why: CopyRefusal,
  isSafe: (_ cover: DeviceKey, _ frame: DevicePhoto) -> Bool
) async -> [DeviceKey] {
  guard !keys.isEmpty else { return [] }
  guard let photos = try? await library.photos(keys) else {
    for key in keys { kept[key] = .unreadable }
    return []
  }
  var unsafe: [DeviceKey: CopyRefusal] = [:]
  for photo in photos where photo.burst?.role == .cover {
    do {
      let others = try await library.otherFrames(photo), there = try await library.photos(others)
      if there.count < others.count || !there.allSatisfy({ isSafe(photo.key, $0) }) { unsafe[photo.key] = why }
    } catch {
      unsafe[photo.key] = .unreadable
    }
  }
  kept.merge(unsafe) { _, now in now }
  return keys.filter { unsafe[$0] == nil }
}
