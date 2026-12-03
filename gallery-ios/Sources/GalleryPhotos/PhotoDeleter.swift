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

  /// The one thing the app makes of this: deletion of what the server deleted, behind its checks.
  public static func deletedOnServer() -> any DeletedOnServerRemoval {
    DeletedOnServerCopies(SystemPhotoLibrary(), SystemPhotoReader(), remover: PhotoDeleter())
  }

  private func delete(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
    if photos.isEmpty { return [] }
    let found = PHAsset.fetchAssets(withLocalIdentifiers: photos.map(\.localIdentifier), options: nil)
    var gone = Set<DeviceKey>()
    found.enumerateObjects { asset, _, _ in gone.insert(DeviceKey(asset.localIdentifier)) }
    if gone.isEmpty { return [] }
    try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.deleteAssets(found) }
    return gone
  }
}
