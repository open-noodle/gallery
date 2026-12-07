import CoreAPI
import CoreDevice
import CoreModel
import Foundation
import Photos

/// The one file of the sources that may delete from the photo library (LintTests), and it does nothing while
/// `DeviceDeletionSwitch` is off, whoever calls it, except for photos the server deleted that passed `DeletedOnServerCopies`'
/// checks after the user asked for them (an allowance, which only that file can make). The system asks the user, and keeps what
/// goes in Recently Deleted.
public struct PhotoDeleter: PhotoRemover, DeletedOnServerRemover {
  public init() {}

  public func remove(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
    guard DeviceDeletionSwitch.isOn else { return [] }
    return try await delete(photos)
  }

  public func remove(_ allowance: DeletedOnServerAllowance) async throws -> Set<DeviceKey> { try await delete(allowance.photos) }

  /// Deletion of what the server deleted, behind its checks.
  public static func deletedOnServer() -> any DeletedOnServerRemoval {
    DeletedOnServerCopies(SystemPhotoLibrary(), SystemPhotoReader(), remover: PhotoDeleter())
  }

  /// What the plans of the actions, the locked folder and Free up space delete through (16d, 30.3, 33): the switch, and for a
  /// copy its bytes read now and `server` asked now.
  public static func checked(server: any CopyCheck) -> any DeviceDeletion {
    CheckedDeletion(SystemPhotoLibrary(), SystemPhotoReader(), server: server, remover: PhotoDeleter())
  }

  private func delete(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
    if photos.isEmpty { return [] }
    let found = PHAsset.fetchAssets(withLocalIdentifiers: photos.map(\.localIdentifier), options: nil)
    var there = Set<DeviceKey>()
    found.enumerateObjects { asset, _, _ in there.insert(DeviceKey(asset.localIdentifier)) }
    // What Photos no longer has is already gone: nothing to ask about, and no refusal.
    let gone = Set(photos).subtracting(there)
    if there.isEmpty { return gone }
    try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.deleteAssets(found) }
    return there.union(gone)
  }
}
