import CoreDevice
import CoreModel
import Foundation
import Photos

/// How many bytes the files of a photo have, as far as the system tells: not a promise, and public from iOS 27 only. Before that
/// it is read by key, as today's apps read it, and not asked for where the system does not know the key.
public func systemFileSizes(_ key: DeviceKey) async -> [PhotoPart: Int64] {
  guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [key.localIdentifier], options: nil).firstObject else { return [:] }
  let resources = PhotoResources(asset)
  var sizes: [PhotoPart: Int64] = [:]
  sizes[.current] = asset.type.flatMap { resources.current($0) }.flatMap(size)
  sizes[.pairedVideo] = resources.pairedVideo.flatMap(size)
  return sizes
}

private func size(_ resource: PHAssetResource) -> Int64? {
  guard resource.responds(to: NSSelectorFromString("fileSize")) else { return nil }
  return (resource.value(forKey: "fileSize") as? NSNumber)?.int64Value
}
