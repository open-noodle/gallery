import CoreAPI
import CoreDevice
import CoreModel
import Foundation
import Photos

/// The one file of the sources that may delete from the photo library (LintTests), and it does nothing while
/// `DeviceDeletionSwitch` is off, whoever calls it. The system asks the user, and keeps what goes in Recently Deleted.
public struct PhotoDeleter: PhotoRemover {
  public init() {}

  public func remove(_ photos: [DeviceKey]) async throws -> Set<DeviceKey> {
    guard DeviceDeletionSwitch.isOn else { return [] }
    let found = PHAsset.fetchAssets(withLocalIdentifiers: photos.map(\.localIdentifier), options: nil)
    var gone = Set<DeviceKey>()
    found.enumerateObjects { asset, _, _ in gone.insert(DeviceKey(asset.localIdentifier)) }
    if gone.isEmpty { return [] }
    try await PHPhotoLibrary.shared().performChanges { PHAssetChangeRequest.deleteAssets(found) }
    return gone
  }
}
