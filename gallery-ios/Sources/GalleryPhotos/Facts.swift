import CoreAPI
import CoreDevice
import CoreModel
import Foundation
import Photos
import UniformTypeIdentifiers

extension PHAsset {
  var key: DeviceKey { DeviceKey(localIdentifier) }

  /// By name, also a frame of a burst that Photos shows only inside of it: without being asked to, PhotoKit answers with nothing.
  static func named(_ ids: [String], _ options: PHFetchOptions = PHFetchOptions()) -> PHFetchResult<PHAsset> {
    options.includeAllBurstAssets = true
    return fetchAssets(withLocalIdentifiers: ids, options: options)
  }

  static func named(_ key: DeviceKey) -> PHAsset? { named([key.localIdentifier]).firstObject }

  var burst: BurstPlace? {
    burstIdentifier.map { BurstPlace(id: $0, role: representsBurst ? .cover : burstSelectionTypes.isEmpty ? .rest : .picked) }
  }

  /// Nil for what is neither a photo nor a video.
  var type: DeviceAssetType? {
    switch mediaType {
    case .image: .image
    case .video: .video
    default: nil
    }
  }

  var look: PhotoLook {
    PhotoLook(
      modifiedAt: modificationDate.map(milliseconds), createdAt: createdAt, width: pixelWidth == 0 ? nil : pixelWidth,
      height: pixelHeight == 0 ? nil : pixelHeight, isFavorite: isFavorite, burst: burst
    )
  }

  /// Part of the version, so it must not move by itself. A photo without one is dated 1970.
  private var createdAt: Int64 { creationDate.map(milliseconds) ?? 0 }

  /// Nil for what has no file that could be uploaded.
  func photo(_ resources: PhotoResources) -> DevicePhoto? {
    guard let type, let current = resources.current(type),
          let name = Resources.name(resources.facts, type, listed: Undocumented.name(of: self))
    else { return nil }
    let look = look
    var photo = DevicePhoto(
      key: key, name: name, extension: Resources.extension(name), type: type, playbackStyle: style,
      isShared: sourceType.contains(.typeCloudShared),
      version: DeviceVersion(
        adjustedAt: adjustmentTimestamp.map(milliseconds), createdAt: look.createdAt, width: look.width, height: look.height,
        resourceName: current.originalFilename
      )
    )
    photo.modifiedAt = look.modifiedAt
    photo.durationMs = type == .video ? Int64((duration * 1000).rounded()) : nil
    photo.isFavorite = look.isFavorite
    photo.latitude = location?.coordinate.latitude
    photo.longitude = location?.coordinate.longitude
    photo.otherParts = Resources.others(resources.facts, type)
    photo.burst = look.burst
    return photo
  }

  private var style: CoreAPI.PlaybackStyle {
    switch playbackStyle {
    case .image: .image
    case .imageAnimated: .imageAnimated
    case .livePhoto: .livePhoto
    case .video: .video
    case .videoLooping: .videoLooping
    default: .unknown
    }
  }
}

/// The files of one photo.
struct PhotoResources {
  let all: [PHAssetResource]
  let facts: [ResourceFacts]

  init(_ asset: PHAsset) {
    all = PHAssetResource.assetResources(for: asset)
    facts = all.map { resource in
      ResourceFacts(
        kind: resource.kind, name: resource.originalFilename, isCurrent: Undocumented.isCurrent(resource),
        isRaw: resource.contentType.conforms(to: .rawImage)
      )
    }
  }

  func current(_ type: DeviceAssetType) -> PHAssetResource? { Resources.current(facts, type).map { all[$0] } }
  var pairedVideo: PHAssetResource? { Resources.pairedVideo(facts).map { all[$0] } }
}

extension PHAssetResource {
  fileprivate var kind: ResourceKind {
    switch type {
    case .photo: .photo
    case .video: .video
    case .audio: .audio
    case .alternatePhoto: .alternatePhoto
    case .fullSizePhoto: .fullSizePhoto
    case .fullSizeVideo: .fullSizeVideo
    case .adjustmentData: .adjustmentData
    case .adjustmentBasePhoto: .adjustmentBasePhoto
    case .pairedVideo: .pairedVideo
    case .fullSizePairedVideo: .fullSizePairedVideo
    case .adjustmentBasePairedVideo: .adjustmentBasePairedVideo
    case .adjustmentBaseVideo: .adjustmentBaseVideo
    case .photoProxy: .photoProxy
    @unknown default: .unknown
    }
  }
}
