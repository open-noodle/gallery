import CoreGraphics
import CoreModel
import Foundation
import Photos
import Synchronization
#if os(iOS)
  import UIKit
#else
  import AppKit
#endif

/// Pictures of the photo library, as large as they are asked for. Nothing is kept.
public final class SystemPhotoPictures: Sendable {
  public enum Failure: Error, Hashable, Sendable {
    /// No such photo, or it may not be seen.
    case gone
    /// Its bytes are only in iCloud, and the network may not be used, or does not work.
    case inCloud
    /// The library gave no answer, or none in time.
    case unavailable
  }

  public struct Picture: @unchecked Sendable {  // CGImage never changes.
    public let image: CGImage
    /// A small stand-in of one whose bytes are in iCloud.
    public let isStandIn: Bool
  }

  /// Photos that were just asked for. The library's own objects never change; `version` makes one out of date.
  private struct Known: Sendable {
    var assets: [String: PHAsset] = [:]
    var order: [String] = []
  }

  private let known = Mutex(Known())
  private let patience: Duration
  private static let most = 4_000

  public init(patience: Duration = .seconds(20)) { self.patience = patience }

  /// The shorter side is `side` pixels or what the photo has. With `network` the bytes may be fetched from iCloud; `progress` is
  /// from 0 to 1. Throws `Failure`.
  public func picture(
    _ key: DeviceKey, version: Int64?, side: Int, network: Bool, progress: @escaping @Sendable (Double) -> Void = { _ in }
  ) async throws -> Picture {
    let status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
    guard status == .authorized || status == .limited else { throw Failure.gone }
    guard let asset = asset(key, version) else { throw Failure.gone }
    let short = max(1, min(asset.pixelWidth, asset.pixelHeight))
    let scale = min(1, Double(side) / Double(short))
    let size = CGSize(width: (Double(asset.pixelWidth) * scale).rounded(.up), height: (Double(asset.pixelHeight) * scale).rounded(.up))
    do {
      return Picture(image: try await request(asset, size, network: network, fast: false, progress), isStandIn: false)
    } catch Failure.inCloud where !network {
      // What the library keeps of it on the device.
      return Picture(image: try await request(asset, size, network: false, fast: true, progress), isStandIn: true)
    }
  }

  private func asset(_ key: DeviceKey, _ version: Int64?) -> PHAsset? {
    let name = "\(key.localIdentifier) \(version ?? 0)"
    if let asset = known.withLock({ $0.assets[name] }) { return asset }
    guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [key.localIdentifier], options: nil).firstObject else { return nil }
    known.withLock { known in
      if known.assets.updateValue(asset, forKey: name) == nil { known.order.append(name) }
      if known.order.count > Self.most {
        for old in known.order.prefix(Self.most / 4) { known.assets[old] = nil }
        known.order.removeFirst(Self.most / 4)
      }
    }
    return asset
  }

  private func request(
    _ asset: PHAsset, _ size: CGSize, network: Bool, fast: Bool, _ progress: @escaping @Sendable (Double) -> Void
  ) async throws -> CGImage {
    let request = Request()
    // From iCloud it takes as long as it takes.
    let limit = network ? nil : Task { [patience] in
      try await Task.sleep(for: patience)
      request.stop(Failure.unavailable)
    }
    defer { limit?.cancel() }
    return try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { continuation in
        request.start(asset, size, network: network, fast: fast, progress) { continuation.resume(with: $0) }
      }
    } onCancel: {
      request.stop(CancellationError())
    }
  }

  /// Ends once, with a picture, a failure, or when it is stopped, whatever PhotoKit does after.
  private final class Request: Sendable {
    private struct State {
      var id: PHImageRequestID?
      var end: (@Sendable (Result<CGImage, any Error>) -> Void)?
      var stopped: (any Error)?
    }

    private let state = Mutex(State())

    func start(
      _ asset: PHAsset, _ size: CGSize, network: Bool, fast: Bool, _ progress: @escaping @Sendable (Double) -> Void,
      end: @escaping @Sendable (Result<CGImage, any Error>) -> Void
    ) {
      let stopped = state.withLock { state in
        if state.stopped == nil { state.end = end }
        return state.stopped
      }
      if let stopped { return end(.failure(stopped)) }
      let options = PHImageRequestOptions()
      options.deliveryMode = fast ? .fastFormat : .highQualityFormat
      options.resizeMode = .fast
      options.version = .current
      options.isNetworkAccessAllowed = network
      options.progressHandler = { [self] fraction, _, _, _ in if state.withLock({ $0.end != nil }) { progress(fraction) } }
      let id = PHImageManager.default().requestImage(for: asset, targetSize: size, contentMode: .aspectFit, options: options) {
        [self] image, info in
        if info?[PHImageCancelledKey] as? Bool == true { return finish(.failure(CancellationError())) }
        guard let image else {
          let isFar = info?[PHImageResultIsInCloudKey] as? Bool == true
            || (info?[PHImageErrorKey] as? PHPhotosError)?.code == .networkAccessRequired
          let isGone = (info?[PHImageErrorKey] as? PHPhotosError)?.code == .identifierNotFound
          return finish(.failure(isFar ? Failure.inCloud : isGone ? Failure.gone : Failure.unavailable))
        }
        finish(Self.upright(image).map { .success($0) } ?? .failure(Failure.unavailable))
      }
      let isOver = state.withLock { state in
        state.id = id
        return state.stopped != nil
      }
      if isOver { PHImageManager.default().cancelImageRequest(id) }
    }

    func stop(_ error: any Error) {
      let id = state.withLock { state in
        if state.stopped == nil { state.stopped = error }
        return state.id
      }
      // Not inside of a cancellation, which holds a lock that ending the request needs, with one of PhotoKit's held meanwhile.
      if let id { Task.detached { PHImageManager.default().cancelImageRequest(id) } }
      finish(.failure(error))
    }

    private func finish(_ result: Result<CGImage, any Error>) {
      let end = state.withLock { state in
        defer { state.end = nil }
        return state.end
      }
      end?(result)
    }

    #if os(iOS)
      private static func upright(_ image: UIImage) -> CGImage? {
        guard image.imageOrientation != .up || image.cgImage == nil else { return image.cgImage }
        let format = UIGraphicsImageRendererFormat()
        format.scale = image.scale
        format.preferredRange = .standard
        return UIGraphicsImageRenderer(size: image.size, format: format).image { _ in image.draw(at: .zero) }.cgImage
      }
    #else
      private static func upright(_ image: NSImage) -> CGImage? { image.cgImage(forProposedRect: nil, context: nil, hints: nil) }
    #endif
  }
}
