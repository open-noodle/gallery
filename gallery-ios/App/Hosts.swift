import AVFoundation
import CoreAPI
import CoreHTTP
import CoreModel
import FeatureActions
import FeatureAlbums
import FeatureEditor
import FeatureSharing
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

  func preview(_ row: ViewerRow) async throws -> PictureFile { try await server.preview(row) }

  func keptPreview(_ row: ViewerRow) async -> PictureFile? { await server.kept(row) }

  func original(_ row: ViewerRow) async throws -> PictureFile {
    guard let id = row.ref.remote else { throw AppError.gone }
    return try await server.original(id)
  }
}

/// The editor's picture: the server's preview of the photo without its edits.
struct EditorServerPictures: EditorPictures {
  let connection: ServerConnection
  let session: Session

  func original(_ id: RemoteId, longest: Int) async throws -> CGImage {
    let data = try await connection.picture(
      session, ["assets", id.description, "thumbnail"], query: [("size", ["preview"]), ("edited", ["false"])], .preview
    )
    guard let image = PictureFile(data).decode(long: longest) else { throw ImageError.undecodable }
    return image
  }

  func depth(_ id: RemoteId) async throws -> CGImage {
    // The server may have to make it first.
    let answer = try await connection.media(session, ["assets", id.description, "adjust", "depth"], headers: [("Accept", "image/*")], deadline: 60)
    guard answer.code == 200, let image = PictureFile(answer.body).decode(long: 4096) else { throw ImageError.undecodable }
    return image
  }
}

/// What is edited on this device: the file as the library shows it, and a new photo beside it.
struct LibraryEditing: DeviceEditing {
  let media = ViewerMedia()
  let adder: any PhotoSaver

  func file(_ key: DeviceKey) async throws -> Data { try await media.picture(key, network: true) { _ in } }

  func mayAdd() async -> Bool { await adder.mayAdd() }

  func add(_ jpeg: Data, name: String) async throws {
    let file = URL.temporaryDirectory.appendingPathComponent(UUID().uuidString).appendingPathExtension("jpg")
    defer { try? FileManager.default.removeItem(at: file) }
    do { try jpeg.write(to: file) } catch CocoaError.fileWriteOutOfSpace { throw SaveError.noSpace }
    _ = try await adder.save(.image(file), name: name)
  }
}

/// The editor waits for the sync's word that a photo's edited files are there.
struct SyncEditReadiness: EditReadiness {
  let sync: any SyncStatusPort
  func edited() -> AsyncStream<RemoteId> { sync.edited() }
}

/// Frames of the untrimmed original, through the viewer's loader with the original's route, so its rules hold.
func originalVideo(_ videos: VideoLoader) -> AssetVideoFrames {
  AssetVideoFrames { id in
    guard let ref = AssetRef(row: RowKey(low: 0), remote: id) else { throw AppError.gone }
    var row = ViewerRow(ref: ref, createdAt: 0)
    row.isVideo = true
    guard let video = await videos.video(row) else { throw AppError.gone }
    return video.asset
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

  /// Over whatever is on top, the viewer included. `fullScreen` covers everything, as the editor does.
  @discardableResult
  func present(_ view: AnyView, fullScreen: Bool = false) -> UIViewController? {
    guard let window = window() else { return nil }
    var top = window.rootViewController
    while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
    let host = UIHostingController(rootView: wrap(view))
    if fullScreen { host.modalPresentationStyle = .fullScreen }
    shown = host
    top?.present(host, animated: true)
    return host
  }

  func dismiss() { shown?.dismiss(animated: true) }

  static func keyWindow() -> UIWindow? {
    UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
  }
}

/// The app's phase for views in a hosting controller of their own. They are outside the scene, where `scenePhase` is always
/// `background`: a grid there would never read its photos.
struct AppPhase: ViewModifier {
  @State private var phase = ScenePhase.active

  func body(content: Content) -> some View {
    content
      .environment(\.scenePhase, phase)
      .onReceive(NotificationCenter.default.publisher(for: UIApplication.didEnterBackgroundNotification)) { _ in phase = .background }
      .onReceive(NotificationCenter.default.publisher(for: UIApplication.willEnterForegroundNotification)) { _ in phase = .inactive }
      .onReceive(NotificationCenter.default.publisher(for: UIApplication.willResignActiveNotification)) { _ in phase = .inactive }
      .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in phase = .active }
  }
}

/// An album's likes and comments, once the album is read: who the viewer is in it decides what they may say.
struct AlbumActivity: View {
  let features: Features
  let album: RemoteId
  @State private var model: ActivityModel?

  var body: some View {
    ZStack { if let model { ActivityPage(model) } }
      .task {
        guard model == nil, let details = await features.album(album) else { return }
        let a = details.album
        model = SharingEntries.activity(
          features.sharing, album: album, member: a.role.flatMap { AlbumRelation(rawValue: $0.rawValue) }, isShared: a.isShared,
          isActivityEnabled: a.isActivityEnabled, albumName: a.name
        )
      }
  }
}

/// One selection model per grid, for as long as the grid lives: a page's view is made again and again.
@MainActor final class SelectionBars {
  private var kept: [(grid: () -> TimelineModel?, model: SelectionModel)] = []

  func model(_ grid: TimelineModel, _ actions: PhotoActions, _ flights: Flights, place: ActionPlace) -> SelectionModel {
    kept.removeAll { $0.grid() == nil }
    if let found = kept.first(where: { $0.grid() === grid }) { return found.model }
    let made = SelectionModel(grid, actions, flights, place: place)
    kept.append(({ [weak grid] in grid }, made))
    return made
  }
}

/// A page's model made once, the first time the page shows, whatever the stack around it does with the page's view.
struct Kept<Model: AnyObject, Content: View>: View {
  let make: () -> Model
  @ViewBuilder let content: (Model) -> Content
  @State private var model: Model?

  var body: some View {
    ZStack { if let model { content(model) } }
      .onAppear { if model == nil { model = make() } }
  }
}
