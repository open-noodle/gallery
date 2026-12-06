import CoreAPI
import CoreDB
import CoreDevice
import CoreGraphics
import CoreHTTP
import CoreModel
import FeatureSettings
import Foundation
import GalleryImages
import GalleryPhotos
import Synchronization
import UIKit

/// The photos: timelines and facts from the database, pictures, and the photo library of this device.
final class Library: Sendable {
  let timelines: DatabaseTimelines
  let device: DeviceIndex
  let hashRules = HashRules()
  let catalog: PhotoCatalog
  /// Search results this device has no row of, for the catalog and the viewer (search spec 6.3).
  let serverRows: ServerRows
  let loader: ImageLoader
  let pictures: LibraryPictures
  let keeper: LibraryKeeper
  private let network: any NetworkState
  private let foreground: LiveValue<Bool>

  init(_ db: CoreDatabase, _ sessions: SessionManager, _ connection: ServerConnection, _ settings: AppSettingsPort, _ base: AppBase) {
    let log = base.log, photos = SystemPhotoLibrary()
    network = base.network
    foreground = base.foreground.isUp
    device = DeviceIndex(
      photos, SystemPhotoReader(), DeviceStore(db), session: sessions.state, foreground: base.foreground.isUp,
      conditions: hashRules.conditions, freeSpace: freeSpace, onProblem: { log.error("device", $0, $1) }
    )
    let timelines = DatabaseTimelines(db, session: sessions.state) { log.error("timeline", "cannot be read", $0) }
    self.timelines = timelines
    let serverRows = ServerRows()
    self.serverRows = serverRows
    catalog = PhotoCatalog { rows in
      do {
        return try await serverRows.facts(rows) { try await timelines.facts($0) }
      } catch {
        log.error("timeline", "facts cannot be read", error)
        throw error
      }
    }
    loader = ImageLoader(
      folder: PictureCache.folder,
      server: { picture in
        guard case let .active(session) = sessions.state.value else { throw AppError.unauthorized }
        let query = picture.query.sorted { $0.key < $1.key }.map { ($0.key, [$0.value]) }
        return try await connection.picture(session, picture.path, query: query, picture.mediaLimit)
      },
      device: SystemPictures(), preferRemote: { settings.value.preferRemote }
    )
    pictures = LibraryPictures(catalog, loader, folder: PictureCache.folder.appendingPathComponent("squares")) {
      connection.link.value.map { $0.isAvailable } ?? false
    }
    let network = base.network, foreground = base.foreground.isUp, link = connection.link
    keeper = LibraryKeeper(
      loader, snapshot: { await Self.first(timelines.open(.main(.both))) }, facts: { try await timelines.facts($0) },
      rest: {
        guard case .active = sessions.state.value, foreground.value else { return .away }
        if ProcessInfo.processInfo.isLowPowerModeEnabled { return .lowPower }
        if network.isConnected, !network.use.costsNothing { return .network }
        guard let now = link.value, now.state == .reachable, now.isAvailable else { return .server }
        return nil
      }
    )
  }

  /// What the settings show of the pictures on this device.
  var caches: PictureCaches {
    PictureCaches(
      status: keeper.status, sizes: { [loader] in await Task.detached(priority: .utility) { loader.sizes }.value },
      free: {
        let values = try? PictureCache.folder.deletingLastPathComponent().resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage.map { Int($0) }
      },
      clear: { [loader, keeper] in
        await loader.clear()
        // What it counts as here is gone; it fills again as it would.
        keeper.changed()
      }
    )
  }

  /// The timeline as it is now.
  private static func first(_ source: any TimelineSource) async -> IndexSnapshot? {
    for await state in source.states() {
      switch state {
      case let .ready(snapshot): return snapshot
      case .failed: return nil
      case .loading: continue
      }
    }
    return nil
  }

  /// Whatever needs neither a screen nor a session.
  func start(_ link: LiveValue<ServerLink?>, _ settings: AppSettingsPort) {
    device.start()
    // Fewer photos are read at once behind the screen (`HashConditions.parallel`); iCloud downloads stay the engine's own.
    Task { [hashRules, foreground] in for await up in foreground.values() { hashRules.set(HashConditions(isInFront: up)) } }
    let limits = { [loader] (now: AppSettings) in
      loader.setLimits(thumbnails: now.thumbnailLimit.bytes, previews: now.previewLimit.bytes)
    }
    limits(settings.value)
    Task.detached(priority: .utility) { [loader] in loader.prepare() }
    Task(priority: .utility) { [keeper] in await keeper.run() }
    Task { [timelines, catalog, keeper] in
      for await _ in timelines.factChanges() {
        catalog.refresh()
        keeper.changed()
        // A sync writes often, and a mark can wait.
        try? await Task.sleep(for: .milliseconds(500))
      }
    }
    Task { [pictures] in
      var was = false
      for await now in link.values() {
        let isUp = now?.state == .reachable && now?.isAvailable == true
        if isUp, !was { pictures.recovered() }
        was = isUp
      }
    }
    Task { [pictures, keeper] in
      var was = settings.value.preferRemote
      for await now in settings.state.values() {
        limits(now)
        guard now.preferRemote != was else { continue }
        was = now.preferRemote
        pictures.recovered()
        // Another photo's picture may be the device's now.
        keeper.changed()
      }
    }
  }
}

/// The account's pictures on this device. The hook that clears them exists before anything that fills them.
final class PictureCache: Sendable {
  /// The system may remove it, and it is in no backup.
  static let folder = URL.cachesDirectory.appendingPathComponent("pictures")
  /// Faces of people, a folder per account (`KeptFaces`).
  static let faces = folder.appendingPathComponent("faces")

  private let pictures = Mutex<LibraryPictures?>(nil)

  func filled(by pictures: LibraryPictures) { self.pictures.withLock { $0 = pictures } }

  var hook: SessionEndHook {
    SessionEndHook { [self] _, reason in
      guard reason.clears.contains(.caches) else { return }
      if FileManager.default.fileExists(atPath: Self.faces.path) { try FileManager.default.removeItem(at: Self.faces) }
      if let pictures = pictures.withLock({ $0 }) { return await pictures.clear() }
      // Of a session that ended before the process did: nothing uses them yet.
      if FileManager.default.fileExists(atPath: Self.folder.path) { try FileManager.default.removeItem(at: Self.folder) }
    }
  }
}

/// The photo library's pictures as the loader wants them.
private struct SystemPictures: DevicePictures {
  private let photos = SystemPhotoPictures()

  func picture(
    _ picture: DevicePicture, side: Int, isSquare: Bool, network: Bool, progress: @escaping @Sendable (Double) -> Void
  ) async throws -> CGImage {
    do {
      let found = try await photos.picture(picture.key, version: picture.version, side: side, network: network, progress: progress)
      guard isSquare else { return found.image }
      guard let square = Bitmap.square(found.image, side) else { throw ImageError.undecodable }
      return square
    } catch let failure as SystemPhotoPictures.Failure {
      switch failure {
      case .gone: throw ImageError.missing
      case .inCloud: throw ImageError.inCloud
      case .unavailable: throw ImageError.unavailable
      }
    }
  }
}
