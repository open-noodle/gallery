import CoreAPI
import CoreModel
import Foundation

/// Photos the app itself put into the library (16.6). They are indexed and hashed at once, from their bytes, so the plan of the
/// backup knows them as the server's before it looks.
public struct SavedPhotos: Sendable {
  private let catalog: any DeviceCatalog
  private let library: any PhotoLibrary
  private let files: PhotoFiles

  public init(_ catalog: any DeviceCatalog, _ library: any PhotoLibrary, _ reader: any PhotoReader) {
    self.catalog = catalog
    self.library = library
    files = PhotoFiles(library, reader, ContinuousClock(), stall: .seconds(30))
  }

  /// Returns how many have a checksum now. The others are hashed like any photo, and the server's check keeps them from being
  /// sent twice.
  @discardableResult
  public func take(_ keys: [DeviceKey]) async -> Int {
    guard !keys.isEmpty else { return 0 }
    await catalog.refresh()
    var taken = 0
    for photo in (try? await library.photos(keys)) ?? [] {
      let job = HashJob(
        row: 0, key: photo.key, name: photo.name, type: photo.type, isLivePhoto: photo.playbackStyle == .livePhoto,
        version: photo.version, attempts: 0
      )
      guard case let .bytes(sha1, paired) = await files.read(job, network: false, progress: { _ in }) else { continue }
      if (try? await catalog.storeChecksum(photo.key, photo.version, sha1: sha1, paired: paired)) == true { taken += 1 }
    }
    return taken
  }
}
