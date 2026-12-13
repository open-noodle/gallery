import CoreDevice
import CoreModel
import Foundation
import Photos
import Synchronization

/// Reads the files of the photo library, whole and never converted.
public struct SystemPhotoReader: PhotoReader {
  public init() {}

  public func read(
    _ key: DeviceKey, _ part: PhotoPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
    take: @escaping @Sendable (Data) throws -> Void
  ) async throws {
    let status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
    guard status == .authorized || status == .limited else { throw PhotoReadError.noAccess }
    guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [key.localIdentifier], options: nil).firstObject,
          let resource = Self.resource(asset, part)
    else { throw PhotoReadError.gone }
    let request = Request()
    try await withTaskCancellationHandler {
      try await withCheckedThrowingContinuation { continuation in
        request.start(resource, network: network, progress: progress, take: take) { continuation.resume(with: $0) }
      }
    } onCancel: {
      request.stop(CancellationError())
    }
  }

  private static func resource(_ asset: PHAsset, _ part: PhotoPart) -> PHAssetResource? {
    let resources = PhotoResources(asset)
    return switch part {
    case .current: asset.type.flatMap { resources.current($0) }
    case .pairedVideo: resources.pairedVideo
    }
  }

  /// One reading. Ends once: with the last byte, with what `take` threw, or when it is stopped, whatever PhotoKit does after.
  private final class Request: Sendable {
    private struct State {
      var id: PHAssetResourceDataRequestID?
      var end: ((Result<Void, any Error>) -> Void)?
      var stopped: (any Error)?
      /// The bytes are handed on outside of the lock, so a stop in between lets one block through.
      var isOver: Bool { stopped != nil }
    }

    private let state = Mutex(State())

    func start(
      _ resource: PHAssetResource, network: Bool, progress: @escaping @Sendable (Double) -> Void,
      take: @escaping @Sendable (Data) throws -> Void, end: @escaping @Sendable (Result<Void, any Error>) -> Void
    ) {
      let stopped = state.withLock { state in
        if state.stopped == nil { state.end = end }
        return state.stopped
      }
      if let stopped { return end(.failure(stopped)) }
      let options = PHAssetResourceRequestOptions()
      options.isNetworkAccessAllowed = network
      options.progressHandler = { [self] fraction in if !state.withLock({ $0.isOver }) { progress(fraction) } }
      let id = PHAssetResourceManager.default().requestData(for: resource, options: options) { [self] data in
        if state.withLock({ $0.isOver }) { return }
        do {
          try take(data)
        } catch {
          stop(error)
        }
      } completionHandler: { [self] error in
        finish(error.map { .failure(Self.reason($0)) } ?? .success(()))
      }
      let isOver = state.withLock { state in
        state.id = id
        return state.isOver
      }
      if isOver { PHAssetResourceManager.default().cancelDataRequest(id) }
    }

    func stop(_ error: any Error) {
      let id = state.withLock { state in
        if state.stopped == nil { state.stopped = error }
        return state.id
      }
      // Not inside of a cancellation, which holds a lock that ending the request needs, with one of PhotoKit's held meanwhile.
      if let id { Task.detached { PHAssetResourceManager.default().cancelDataRequest(id) } }
      finish(.failure(error))
    }

    private func finish(_ result: Result<Void, any Error>) {
      let end = state.withLock { state in
        defer { state.end = nil }
        return state.end
      }
      end?(result)
    }

    private static func reason(_ error: any Error) -> any Error {
      guard let photos = error as? PHPhotosError else { return PhotoReadError.unreadable("\((error as NSError).domain) \((error as NSError).code)") }
      switch photos.code {
      case .userCancelled: return CancellationError()
      case .networkAccessRequired: return PhotoReadError.inCloud
      case .networkError: return PhotoReadError.noNetwork
      case .notEnoughSpace: return PhotoReadError.noSpace
      case .accessRestricted, .accessUserDenied: return PhotoReadError.noAccess
      case .missingResource, .identifierNotFound: return PhotoReadError.gone
      default: return PhotoReadError.unreadable("PHPhotosError \(photos.errorCode)")
      }
    }
  }
}

/// Free space that the system would let an app have, by clearing caches if needed.
public func freeSpace() -> Int64 {
  let home = URL(fileURLWithPath: NSHomeDirectory())
  let values = try? home.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
  return values?.volumeAvailableCapacityForImportantUsage ?? 0
}
