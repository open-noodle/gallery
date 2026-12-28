import CoreAPI
import CoreModel
import FeaturePhotos
import FeatureShell
import GalleryImages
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

  private func pictures() -> GridPictures {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent("list-\(UUID().uuidString)")
    let catalog = PhotoCatalog { _ in [:] }
    let loader = ImageLoader(folder: folder, server: { _ in throw AppError.unreachable }, device: NoDevice(), preferRemote: { false })
    return GridPictures(catalog, LibraryPictures(catalog, loader, folder: folder) { false })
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
}
