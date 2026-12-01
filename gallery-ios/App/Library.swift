import CoreAPI
import CoreDB
import CoreDevice
import CoreGraphics
import CoreHTTP
import CoreModel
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
  let loader: ImageLoader
  let pictures: LibraryPictures
  private let network: any NetworkState

  init(_ db: CoreDatabase, _ sessions: SessionManager, _ connection: ServerConnection, _ settings: AppSettingsPort, _ base: AppBase) {
    let log = base.log, photos = SystemPhotoLibrary()
    network = base.network
    device = DeviceIndex(
      photos, SystemPhotoReader(), DeviceStore(db), session: sessions.state, foreground: base.foreground.isUp,
      conditions: hashRules.conditions, freeSpace: freeSpace, onProblem: { log.error("device", $0, $1) }
    )
    let timelines = DatabaseTimelines(db, session: sessions.state) { log.error("timeline", "cannot be read", $0) }
    self.timelines = timelines
    catalog = PhotoCatalog { rows in
      do {
        return try await timelines.facts(rows)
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
  }

  /// Whatever needs neither a screen nor a session.
  func start(_ link: LiveValue<ServerLink?>, _ settings: AppSettingsPort) {
    device.start()
    loader.prepare()
    Task { [timelines, catalog] in
      for await _ in timelines.factChanges() {
        catalog.refresh()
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
    Task { [loader, timelines, network] in
      // Once a process is enough: after that what is new is looked at, or comes with the next start.
      let prefetch = Prefetch(loader, facts: { try await timelines.facts($0) }, isAllowed: {
        guard link.value?.isAvailable == true, link.value?.state == .reachable else { return false }
        guard network.use.costsNothing else { return false }
        return await MainActor.run { UIApplication.shared.applicationState == .active && Self.isCharging }
      })
      while !Task.isCancelled {
        // Not while everything else starts.
        try? await Task.sleep(for: .seconds(30))
        guard link.value?.state == .reachable, await MainActor.run(body: { Self.isCharging }) else { continue }
        for await state in timelines.open(.main(.both)).states() {
          if case let .ready(snapshot) = state, snapshot.count > 0 {
            _ = await prefetch.run(snapshot)
            break
          }
        }
        return
      }
    }
    Task { [pictures] in
      var was = settings.value.preferRemote
      for await now in settings.state.values() where now.preferRemote != was {
        was = now.preferRemote
        pictures.recovered()
      }
    }
  }
}

extension Library {
  @MainActor static var isCharging: Bool {
    UIDevice.current.isBatteryMonitoringEnabled = true
    return UIDevice.current.batteryState == .charging || UIDevice.current.batteryState == .full
  }
}

/// The account's pictures on this device. The hook that clears them exists before anything that fills them.
final class PictureCache: Sendable {
  /// The system may remove it, and it is in no backup.
  static let folder = URL.cachesDirectory.appendingPathComponent("pictures")

  private let pictures = Mutex<LibraryPictures?>(nil)

  func filled(by pictures: LibraryPictures) { self.pictures.withLock { $0 = pictures } }

  var hook: SessionEndHook {
    SessionEndHook { [self] _, reason in
      guard reason.clears.contains(.caches) else { return }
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
