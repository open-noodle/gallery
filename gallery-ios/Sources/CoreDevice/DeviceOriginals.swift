import CoreAPI
import CoreModel
import Foundation

/// The photos as they are sent: what the index sees, through the reader that hashes them.
public struct DeviceOriginals: Originals {
  /// How many bytes the library says a part has. Nil when it does not tell.
  public typealias Sizes = @Sendable (DeviceKey) async -> [PhotoPart: Int64]

  private let library: any PhotoLibrary
  private let reader: any PhotoReader
  private let sizes: Sizes

  public init(_ library: any PhotoLibrary, _ reader: any PhotoReader, sizes: @escaping Sizes) {
    self.library = library
    self.reader = reader
    self.sizes = sizes
  }

  public func photo(_ key: DeviceKey) async throws -> OriginalPhoto? {
    guard let photo = try await library.photos([key]).first else {
      // Nothing can be said of a photo when none may be seen.
      if !library.access().canRead { throw OriginalError.noAccess }
      return nil
    }
    // Half an id is none: it would match nothing.
    var cloudId: String?
    if case let .known(id)? = try? await library.cloudIds([key])[key] { cloudId = id }
    let sizes = await sizes(key)
    return OriginalPhoto(
      photo: photo, cloudId: cloudId,
      sizes: Dictionary(uniqueKeysWithValues: sizes.filter { $0.value > 0 }.map { (OriginalPart($0.key), $0.value) })
    )
  }

  public func read(
    _ key: DeviceKey, _ part: OriginalPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
    take: @escaping @Sendable (Data) throws -> Void
  ) async throws {
    do {
      try await reader.read(key, PhotoPart(part), network: network, progress: progress, take: take)
    } catch let error as PhotoReadError {
      throw OriginalError(error)
    }
  }
}

extension OriginalPart {
  fileprivate init(_ part: PhotoPart) {
    self = switch part {
    case .current: .photo
    case .pairedVideo: .pairedVideo
    }
  }
}

extension PhotoPart {
  fileprivate init(_ part: OriginalPart) {
    self = switch part {
    case .photo: .current
    case .pairedVideo: .pairedVideo
    }
  }
}

extension OriginalError {
  fileprivate init(_ error: PhotoReadError) {
    self = switch error {
    case .inCloud: .inCloud
    case .noNetwork: .noNetwork
    case .noSpace: .noSpace
    case .gone: .gone
    case .noAccess: .noAccess
    case .unreadable: .unreadable
    }
  }
}
