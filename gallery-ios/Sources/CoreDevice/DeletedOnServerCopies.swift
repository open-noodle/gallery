import CoreAPI
import CoreModel
import Foundation

// The one way past `DeviceDeletionSwitch`, made while it was off; it does not depend on it, so it
// stays when the switch is turned off again. This path deletes only photos the server itself deleted
// (`DeletedOnServer`, which the backup screen lists), only when the user pressed Delete for them, and only through the system's
// own question, which the user may decline. Before that each photo is read again, as `CheckedDeletion` reads a copy (the same
// code): it must still be the bytes the server had, and still the same version just before the system is asked. What fails
// either check stays and is said to have stayed.

/// The photos that passed `DeletedOnServerCopies`' checks after the user asked: the deleter's only proof that it may delete
/// them while the switch is off. Made in this file alone (its initializer is fileprivate, and a source rule holds that).
public struct DeletedOnServerAllowance: Sendable {
  public let photos: [DeviceKey]

  fileprivate init(_ photos: [DeviceKey]) { self.photos = photos }
}

/// Takes the photos of an allowance out of the library. The system asks the user; those that are gone come back, none when the
/// user declined.
public protocol DeletedOnServerRemover: Sendable {
  func remove(_ allowance: DeletedOnServerAllowance) async throws -> Set<DeviceKey>
}

/// Deletes from this device what the server deleted, and nothing else.
public final class DeletedOnServerCopies: DeletedOnServerRemoval {
  private let library: any PhotoLibrary
  private let files: PhotoFiles
  private let remover: any DeletedOnServerRemover

  public convenience init(_ library: any PhotoLibrary, _ reader: any PhotoReader, remover: any DeletedOnServerRemover) {
    self.init(library, reader, remover: remover, clock: ContinuousClock())
  }

  init(
    _ library: any PhotoLibrary, _ reader: any PhotoReader, remover: any DeletedOnServerRemover, clock: any Clock<Duration>,
    stall: Duration = .seconds(30)
  ) {
    self.library = library
    files = PhotoFiles(library, reader, clock, stall: stall)
    self.remover = remover
  }

  public func remove(_ photos: [DeletedOnServer]) async -> CopyDeletion {
    var offered: [DeviceKey: DeletedOnServer] = [:]
    for photo in photos where offered[photo.device] == nil { offered[photo.device] = photo }
    if offered.isEmpty { return CopyDeletion() }
    var kept: [DeviceKey: CopyRefusal] = [:], sure: [DeviceKey: DeviceVersion] = [:]
    let now = Dictionary(((try? await library.photos(Array(offered.keys))) ?? []).map { ($0.key, $0) }) { a, _ in a }
    for (key, offer) in offered {
      guard let photo = now[key] else {
        kept[key] = .gone
        continue
      }
      switch await files.readNow(photo) {
      case let .success(digest):
        // The bytes the server had, read now. A Live Photo's video went with its photo on the server.
        if digest.photo == offer.sha1 { sure[key] = photo.version } else { kept[key] = .differs }
      case let .failure(unread) where unread.reason == .inCloud && !offer.isInherited && photo.version == offer.version:
        // Only in iCloud: its checksum was read from its own bytes at this very version, and an edit moves the version.
        sure[key] = photo.version
      case let .failure(unread): kept[key] = unread.reason
      }
    }
    let same = await stillAsChecked(library, sure, kept: &kept), whole = Set(same)
    // A frame that is not among them may be nowhere else.
    let checked = await withWholeBursts(library, same, kept: &kept, else: .notOnServer) { _, frame in whole.contains(frame.key) }
    if checked.isEmpty { return CopyDeletion(kept: kept) }
    let gone = (try? await remover.remove(DeletedOnServerAllowance(checked))) ?? []
    return CopyDeletion(deleted: gone, kept: kept, declined: gone.isEmpty)
  }
}
