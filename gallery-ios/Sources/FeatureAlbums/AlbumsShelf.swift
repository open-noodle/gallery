#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

/// Albums as a shelf of the Library (20.1), where the bar shows Spaces: the cards of the album list in a row, as the list orders
/// them. Nothing where there are none (5.3: empty sections are hidden).
public struct AlbumsShelf: View {
  private let albums: AlbumsFeature
  private let all: () -> Void
  private let open: (RemoteId) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @ScaledMetric(relativeTo: .body) private var width: CGFloat = 156

  public init(_ albums: AlbumsFeature, all: @escaping () -> Void, open: @escaping (RemoteId) -> Void) {
    self.albums = albums
    self.all = all
    self.open = open
  }

  public var body: some View {
    let shown = Array(albums.list.shown.prefix(Self.most))
    VStack(alignment: .leading, spacing: 0) {
      if !shown.isEmpty {
        ShelfTitle(tr(S.albums), more: all)
        ScrollView(.horizontal, showsIndicators: false) {
          LazyHStack(alignment: .top, spacing: 12) {
            ForEach(shown) { album in AlbumCard(albums: albums, album: album, space: nil) { open(album.id) }.frame(width: width) }
          }
          .padding(.horizontal, 18)
        }
        .scrollClipDisabled()
        .accessibilityIdentifier("albums-shelf")
      } else {
        // Something to hang the reading on: modifiers of what draws nothing reach no view.
        Color.clear.frame(height: 0).accessibilityHidden(true)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .task(id: phase == .background) { if phase != .background { await albums.list.run() } }
  }

  /// More are a tap on the title away.
  static let most = 20
}
#endif
