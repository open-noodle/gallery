import AVFoundation
import CoreAPI
import CoreModel
import FeatureAlbums
import FeaturePhotos
import FeatureSpaces
import FeatureViewer
import GalleryImages
import GalleryPhotos
import SwiftUI
import UIKit
import UITimeline

// What joins two modules that do not see each other: the photo library's pictures and the server's, for the viewer.

/// The viewer's places of a photo: this device's photo library, and the session's server.
struct ViewerPlaces: PicturePlaces {
  let media = ViewerMedia()
  let server: ViewerServerPictures

  func device(_ row: ViewerRow, network: Bool, progress: @escaping @Sendable (Double) -> Void) async throws -> PictureBytes {
    guard let key = row.ref.device else { throw AppError.gone }
    // A video's picture is its first frame; the box is the screen's, at most.
    if row.isVideo { return .image(try await media.poster(key, box: CGSize(width: 2048, height: 2048), network: network)) }
    return .file(PictureFile(try await media.picture(key, network: network, progress: progress)))
  }

  func preview(_ row: ViewerRow) async throws -> PictureFile {
    guard let id = row.ref.remote else { throw AppError.gone }
    return try await server.preview(id, hash: row.thumbHash)
  }

  func keptPreview(_ row: ViewerRow) async -> PictureFile? {
    guard let id = row.ref.remote else { return nil }
    return await server.kept(id, hash: row.thumbHash)
  }

  func original(_ row: ViewerRow) async throws -> PictureFile {
    guard let id = row.ref.remote else { throw AppError.gone }
    return try await server.original(id)
  }
}

struct ViewerDeviceVideos: DeviceVideos {
  let media = ViewerMedia()

  func video(_ row: ViewerRow, network: Bool) async throws -> AVAsset {
    guard let key = row.ref.device else { throw AppError.gone }
    return try await media.video(key, network: network)
  }
}

// The Photos tab's pictures serve every grid of the session.
extension GridPictures: @retroactive GridPicturing, @retroactive SpacePicturing {
  public var tileDetails: (any TimelineDetails)? { self }
}

/// Sheets of features that only know their content, over whatever is on screen.
@MainActor final class Sheets {
  private weak var shown: UIViewController?
  private let window: () -> UIWindow?
  private let wrap: (AnyView) -> AnyView

  /// `wrap` gives a sheet what the window's views have from their environment.
  init(window: @escaping () -> UIWindow?, wrap: @escaping (AnyView) -> AnyView) {
    self.window = window
    self.wrap = wrap
  }

  func present(_ view: AnyView) {
    guard let window = window() else { return }
    var top = window.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    let host = UIHostingController(rootView: wrap(view))
    shown = host
    top?.present(host, animated: true)
  }

  func dismiss() { shown?.dismiss(animated: true) }

  static func keyWindow() -> UIWindow? {
    UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
  }
}
