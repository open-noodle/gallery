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

/// Albums on the Collections page at a size that is cells of its grid (#1425), in the shelf's look: its title, then the first
/// albums in the list's order as the shelf draws them, cover, name and (where there is room) how many photos. Small, two;
/// large, two rows of three; extra large, four rows of three with how many photos. Fewer albums take fewer, larger places.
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

  /// How many, in how many columns and rows, at each size.
  public static func fit(_ size: WidgetSize) -> SectionFit {
    switch size {
    case .small: SectionFit(columns: 2, rows: 1)
    case .xlarge: SectionFit(columns: 3, rows: 4)
    default: SectionFit(columns: 3, rows: 2)
    }
  }

  public var body: some View {
    let fit = Self.fit(size)
    let shown = Array(albums.list.shown.prefix(fit.most))
    SectionWidget(tr(S.albums), more: all) {
      if shown.isEmpty {
        SectionEmpty("rectangle.stack")
      } else {
        WidgetTiles(count: shown.count, columns: fit.columns, rows: fit.rows, spacing: 12, aspect: fit.rows > 2 ? 0.8 : 1.3, stretch: true) { i, _ in
          let album = shown[i]
          Button { if !Fingers.several { open(album.id) } } label: {
            ShelfTile(name: album.name, line: fit.rows > 2 ? albums.line(album) : nil) {
              PhotoCover(albums.pictures.thumbs, album.cover, color: album.coverColor, .small)
            }
            .contentShape(.rect)
          }
          .buttonStyle(PressStyle())
          .accessibilityElement(children: .ignore)
          .accessibilityLabel(album.name)
          .accessibilityValue(albums.line(album))
          .accessibilityIdentifier("album")
        }
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("albums-widget")
    .task(id: phase == .background) { if phase != .background { await albums.list.run() } }
  }
}
#endif
