@preconcurrency import AVFoundation
import CoreDevice
import CoreGraphics
import CoreModel
import Foundation
@preconcurrency import Photos
import Synchronization
#if canImport(UIKit)
import UIKit

/// What the viewer shows of the photo library, as it is now. Reads only; from iCloud only when it may.
public struct ViewerMedia: Sendable {
  public init() {}

  /// The file of a photo, with its edits.
  public func picture(_ key: DeviceKey, network: Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> Data {
    let asset = try Self.asset(key)
    return try await Request<Data>().run { done in
      let options = PHImageRequestOptions()
      options.version = .current
      options.deliveryMode = .highQualityFormat
      options.isNetworkAccessAllowed = network
      options.progressHandler = { fraction, _, _, _ in progress(fraction) }
      return PHImageManager.default().requestImageDataAndOrientation(for: asset, options: options) { data, _, _, info in
        done(data.map { .success($0) } ?? .failure(Self.reason(info)))
      }
    }
  }

  /// The first picture of a video, no larger than `box`.
  public func poster(_ key: DeviceKey, box: CGSize, network: Bool) async throws -> CGImage {
    let asset = try Self.asset(key)
    return try await Request<CGImage>().run { done in
      let options = PHImageRequestOptions()
      options.deliveryMode = .highQualityFormat
      options.resizeMode = .fast
      options.isNetworkAccessAllowed = network
      return PHImageManager.default().requestImage(for: asset, targetSize: box, contentMode: .aspectFit, options: options) {
        image, info in
        done(image?.cgImage.map { .success($0) } ?? .failure(Self.reason(info)))
      }
    }
  }

  /// A video with its edits; slow motion is a composition, so this is not always a file.
  public func video(_ key: DeviceKey, network: Bool) async throws -> AVAsset {
    let asset = try Self.asset(key)
    return try await Request<AVAsset>().run { done in
      let options = PHVideoRequestOptions()
      options.version = .current
      options.deliveryMode = .highQualityFormat
      options.isNetworkAccessAllowed = network
      return PHImageManager.default().requestAVAsset(forVideo: asset, options: options) { video, _, info in
        done(video.map { .success($0) } ?? .failure(Self.reason(info)))
      }
    }
  }

  public func livePhoto(_ key: DeviceKey, box: CGSize, network: Bool) async throws -> PHLivePhoto {
    let asset = try Self.asset(key)
    guard asset.mediaSubtypes.contains(.photoLive) else { throw PhotoReadError.gone }
    return try await Request<PHLivePhoto>().run { done in
      let options = PHLivePhotoRequestOptions()
      options.version = .current
      options.deliveryMode = .highQualityFormat
      options.isNetworkAccessAllowed = network
      return PHImageManager.default().requestLivePhoto(for: asset, targetSize: box, contentMode: .aspectFit, options: options) {
        photo, info in
        done(photo.map { .success($0) } ?? .failure(Self.reason(info)))
      }
    }
  }

  private static func asset(_ key: DeviceKey) throws -> PHAsset {
    let status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
    guard status == .authorized || status == .limited else { throw PhotoReadError.noAccess }
    guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [key.localIdentifier], options: nil).firstObject else {
      throw PhotoReadError.gone
    }
    return asset
  }

  private static func reason(_ info: [AnyHashable: Any]?) -> any Error {
    if info?[PHImageCancelledKey] as? Bool == true { return CancellationError() }
    if info?[PHImageResultIsInCloudKey] as? Bool == true { return PhotoReadError.inCloud }
    guard let error = info?[PHImageErrorKey] as? NSError else { return PhotoReadError.unreadable("no picture") }
    return PhotoReadError.unreadable("\(error.domain) \(error.code)")
  }

  /// One request. Answered once, whatever PhotoKit says again.
  private final class Request<Value>: Sendable {
    private struct State {
      var id: PHImageRequestID?
      var end: CheckedContinuation<Sent, any Error>?
      var isOver = false
    }

    // What PhotoKit hands out is not changed by anybody.
    private struct Sent: @unchecked Sendable { let value: Value }
    private let state = Mutex(State())

    func run(_ start: @escaping @Sendable (@escaping @Sendable (Result<Value, any Error>) -> Void) -> PHImageRequestID)
      async throws -> Value
    {
      try await withTaskCancellationHandler {
        try await withCheckedThrowingContinuation { (end: CheckedContinuation<Sent, any Error>) in
          let over = state.withLock { state in
            if !state.isOver { state.end = end }
            return state.isOver
          }
          if over { return end.resume(throwing: CancellationError()) }
          let id = start { [self] result in finish(result.map { Sent(value: $0) }) }
          let cancelled = state.withLock { state in
            state.id = id
            return state.isOver
          }
          if cancelled { PHImageManager.default().cancelImageRequest(id) }
        }
      } onCancel: {
        stop()
      }.value
    }

    /// Not PhotoKit inside of a cancellation, which holds a lock that ending the request needs.
    private func stop() {
      let id = state.withLock { $0.id }
      if let id { Task.detached { PHImageManager.default().cancelImageRequest(id) } }
      finish(.failure(CancellationError()))
    }

    private func finish(_ result: Result<Sent, any Error>) {
      let end = state.withLock { state in
        state.isOver = true
        defer { state.end = nil }
        return state.end
      }
      end?.resume(with: result)
    }
  }
}
#endif
