import CoreAPI
import CoreModel
import Foundation
import Photos
import Synchronization

/// Adds photos to the library, and can do nothing else with it: no photo is changed and none is deleted. The one file of the
/// sources that may create one (LintTests).
public struct PhotoAdder: PhotoSaver {
  public init() {}

  /// Where everything may be read, adding is allowed, too. Else only adding is asked for.
  public func mayAdd() async -> Bool {
    let all = PHPhotoLibrary.authorizationStatus(for: .readWrite)
    if all == .authorized || all == .limited { return true }
    let adding = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
    return adding == .authorized || adding == .limited
  }

  public func save(_ media: SavedMedia, name: String) async throws -> DeviceKey? {
    let added = Mutex<String?>(nil)
    do {
      try await PHPhotoLibrary.shared().performChanges {
        let request = PHAssetCreationRequest.forAsset()
        for (type, url) in Self.resources(media) {
          let options = PHAssetResourceCreationOptions()
          options.originalFilename = type == .pairedVideo ? Self.movie(name) : name
          request.addResource(with: type, fileURL: url, options: options)
        }
        let id = request.placeholderForCreatedAsset?.localIdentifier
        added.withLock { $0 = id }
      }
    } catch {
      throw Self.reason(error)
    }
    return added.withLock { $0 }.map { DeviceKey($0) }
  }

  private static func resources(_ media: SavedMedia) -> [(PHAssetResourceType, URL)] {
    switch media {
    case let .image(url): [(.photo, url)]
    case let .video(url): [(.video, url)]
    case let .livePhoto(image, video): [(.photo, image), (.pairedVideo, video)]
    }
  }

  private static func movie(_ name: String) -> String { (name as NSString).deletingPathExtension + ".MOV" }

  private static func reason(_ error: any Error) -> SaveError {
    let error = error as NSError
    guard error.domain == PHPhotosErrorDomain else { return .failed("\(error.domain) \(error.code)") }
    switch PHPhotosError.Code(rawValue: error.code) {
    case .accessRestricted, .accessUserDenied: return .notAllowed
    case .notEnoughSpace: return .noSpace
    // All of PhotoKit's words for "not such a file", of which the Flutter app takes every one as "no pair".
    default: return .refused
    }
  }
}
