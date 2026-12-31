import CoreAPI
import CoreModel
import FeaturePhotos
import FeaturePlaces
import FeatureShell
import GalleryImages
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline
import XCTest

/// The photos of a page that opens in any tab, as a person's or a place's do.
@MainActor final class ListPhotosGridTests: XCTestCase {
  private struct Unread: TimelineSource {
    let scope = TimelineScope.main(.both)

    func states() -> AsyncStream<TimelineState> { AsyncStream { $0.finish() } }
    func refresh() {}
  }

  private struct NoDevice: DevicePictures {
    func picture(_: DevicePicture, side _: Int, isSquare _: Bool, network _: Bool, progress _: @escaping @Sendable (Double) -> Void) async throws -> CGImage {
      throw ImageError.missing
    }
  }

  private struct NoPlaces: PlacesLibrary, LocationServer {
    func places(of _: RemoteId) -> AsyncThrowingStream<[Place], any Error> { AsyncThrowingStream { $0.finish() } }
    func markers(of _: RemoteId, _: MapOptions, now _: @escaping @Sendable () -> Int64) -> AsyncThrowingStream<[MapMarker], any Error> {
      AsyncThrowingStream { $0.finish() }
    }
    func location(of _: RemoteId) async throws -> Coordinate? { nil }
    func setLocation(_: [RemoteId], _: Coordinate) async throws {}
  }

  private func pictures() -> GridPictures {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("list-\(UUID().uuidString)")
    let catalog = PhotoCatalog { _ in [:] }
    let loader = ImageLoader(folder: folder, server: { _ in throw AppError.unreachable }, device: NoDevice(), preferRemote: { false })
    return GridPictures(catalog, LibraryPictures(catalog, loader, folder: folder) { false })
  }

  func testOnlyAListWithASelectionBarAllowsSelection() async throws {
    let scene: UIWindowScene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let images: GridPictures = pictures()
    let bar: (TimelineModel) -> AnyView = { _ in AnyView(EmptyView()) }
    let tab: String = ShellPlace.library.rawValue
    for enabled: Bool in [false, true] {
      let stage: GridStage = GridStage()
      let window: UIWindow = UIWindow(windowScene: scene)
      let page: ListPhotosGrid = ListPhotosGrid({ Unread() }, images, place: nil, selectionBar: enabled ? bar : nil) { _, _, _, _ in }
      window.rootViewController = UIHostingController(rootView: page.environment(stage).environment(\.shellPlace, tab))
      window.isHidden = false
      defer { window.isHidden = true }
      for _ in 0..<300 where stage.grid(of: tab)?.view?.window == nil { try await Task.sleep(for: .milliseconds(10)) }
      XCTAssertEqual(stage.grid(of: tab)?.selectable, enabled)
    }
  }

  /// Given such a page in each tab, then its grid is known in that tab and in no other: the shell's search asks the tab it is in
  /// for the grid to put its results in. It was known in Collections whatever tab it was in, so a search elsewhere changed nothing.
  func testItsGridIsKnownInTheTabItIsIn() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let pictures = pictures()
    for place in ShellPlace.allCases {
      let stage = GridStage(), window = UIWindow(windowScene: scene)
      window.rootViewController = UIHostingController(
        rootView: ListPhotosGrid({ Unread() }, pictures, place: nil) { _, _, _, _ in }.environment(stage).environment(\.shellPlace, place.rawValue)
      )
      window.isHidden = false
      defer { window.isHidden = true }
      for _ in 0..<300 where stage.grid(of: place.rawValue) == nil { try await Task.sleep(for: .seconds(0.01)) }
      XCTAssertNotNil(stage.grid(of: place.rawValue), "\(place)")
      for other in ShellPlace.allCases where other != place { XCTAssertNil(stage.grid(of: other.rawValue), "\(place), asked in \(other)") }
    }
  }
  /// Given a place's page, then its photos start below the bar. They reached under it, so the first row was hidden: all of a
  /// search that finds one row.
  func testAPlacesPhotosStartBelowTheBar() async throws {
    let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
    let pictures = pictures(), stage = GridStage(), window = UIWindow(windowScene: scene), tab = ShellPlace.library.rawValue
    let services = PlacesServices(library: NoPlaces(), server: NoPlaces(), strings: StringCatalog.shared.strings(.english), toasts: Toasts())
    let page = NavigationStack {
      PlacePage(PlacesModel(services), city: "Kyoto") { ListPhotosGrid({ Unread() }, pictures, place: nil) { _, _, _, _ in } }
    }
    window.rootViewController = UIHostingController(rootView: page.environment(stage).environment(\.shellPlace, tab))
    window.isHidden = false
    defer { window.isHidden = true }
    func bar(_ view: UIView) -> UINavigationBar? { view as? UINavigationBar ?? view.subviews.lazy.compactMap(bar).first }
    for _ in 0..<300 where stage.grid(of: tab)?.view?.window == nil || bar(window) == nil { try await Task.sleep(for: .seconds(0.01)) }
    window.layoutIfNeeded()
    let grid = try XCTUnwrap(stage.grid(of: tab)?.view), top = try XCTUnwrap(bar(window))
    XCTAssertGreaterThan(top.bounds.height, 0)
    XCTAssertGreaterThanOrEqual(grid.convert(grid.bounds, to: nil).minY, top.convert(top.bounds, to: nil).maxY)
  }
}
