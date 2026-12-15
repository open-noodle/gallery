#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

/// Albums as a shelf of the Library, where the bar shows Spaces: the cards of the album list in a row, as the list orders
/// them. Nothing where there are none (empty sections are hidden).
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

/// Albums on the Collections page at a size that is cells of its grid (#1425): small, the first four covers as a mosaic;
/// large, a card of the first six with their names. Both in the album list's order, as the shelf (the default size) is.
public struct AlbumsWidget: View {
  private let albums: AlbumsFeature
  private let size: WidgetSize
  private let all: () -> Void
  private let open: (RemoteId) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  public init(_ albums: AlbumsFeature, size: WidgetSize, all: @escaping () -> Void, open: @escaping (RemoteId) -> Void) {
    self.albums = albums
    self.size = size
    self.all = all
    self.open = open
  }

  public var body: some View {
    let shown = Array(albums.list.shown.prefix(size == .small ? 4 : 6))
    Group {
      if size == .small {
        CoverMosaic(tr(S.albums), count: shown.count, more: all) { i in
          cover(shown[i]) { PhotoCover(albums.pictures.thumbs, shown[i].cover, color: shown[i].coverColor) }
        }
      } else {
        SectionCard(tr(S.albums), symbol: "rectangle.stack", more: all) {
          if shown.isEmpty {
            SectionEmpty("rectangle.stack")
          } else {
            WidgetTiles(count: shown.count, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) { i, _ in
              cover(shown[i]) {
                Captioned(thumbs: albums.pictures.thumbs, cover: shown[i].cover, color: shown[i].coverColor, title: shown[i].name)
              }
              .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
            }
          }
        }
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("albums-widget")
    .task(id: phase == .background) { if phase != .background { await albums.list.run() } }
  }

  private func cover(_ album: Album, @ViewBuilder _ label: () -> some View) -> some View {
    Button { if !Fingers.several { open(album.id) } } label: { label().contentShape(.rect) }
      .buttonStyle(PressStyle())
      .accessibilityLabel(album.name)
      .accessibilityValue(albums.line(album))
      .accessibilityIdentifier("album")
  }
}
#endif
