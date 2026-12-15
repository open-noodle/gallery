#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

/// Spaces as a shelf of the Library, where the bar shows Albums: the cards of the space list in a row, 290 by 190 as in
/// the prototype. Nothing where there are none.
public struct SpacesShelf: View {
  private let spaces: SpacesFeature
  private let all: () -> Void
  private let open: (RemoteId) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase
  @ScaledMetric(relativeTo: .body) private var width: CGFloat = 290

  public init(_ spaces: SpacesFeature, all: @escaping () -> Void, open: @escaping (RemoteId) -> Void) {
    self.spaces = spaces
    self.all = all
    self.open = open
  }

  public var body: some View {
    let model = spaces.list
    let shown = Array(model.shown.prefix(Self.most))
    VStack(alignment: .leading, spacing: 0) {
      if !shown.isEmpty {
        ShelfTitle(tr(S.spaces), more: all)
        ScrollView(.horizontal, showsIndicators: false) {
          LazyHStack(alignment: .top, spacing: 12) {
            ForEach(shown) { space in
              SpaceCard(spaces: spaces, space: space, news: model.news(space, tr), zoom: nil) { open(space.id) }
                .frame(width: width)
            }
          }
          .padding(.horizontal, 18)
        }
        .scrollClipDisabled()
        .accessibilityIdentifier("spaces-shelf")
      } else {
        // Something to hang the reading on: modifiers of what draws nothing reach no view.
        Color.clear.frame(height: 0).accessibilityHidden(true)
      }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .task(id: phase == .background) { if phase != .background { await model.run() } }
  }

  static let most = 20
}

/// Spaces on the Collections page at a size that is cells of its grid (#1425): small, the first four as a mosaic; large, a
/// card of the first six with their names. Both in the space list's order, as the shelf (the default size) is.
public struct SpacesWidget: View {
  private let spaces: SpacesFeature
  private let size: WidgetSize
  private let all: () -> Void
  private let open: (RemoteId) -> Void
  @Environment(\.strings) private var tr
  @Environment(\.scenePhase) private var phase

  public init(_ spaces: SpacesFeature, size: WidgetSize, all: @escaping () -> Void, open: @escaping (RemoteId) -> Void) {
    self.spaces = spaces
    self.size = size
    self.all = all
    self.open = open
  }

  public var body: some View {
    let model = spaces.list
    let shown = Array(model.shown.prefix(size == .small ? 4 : 6))
    Group {
      if size == .small {
        CoverMosaic(tr(S.spaces), count: shown.count, more: all) { i in
          cover(shown[i]) { SpaceBackdrop(thumbs: spaces.pictures.thumbs, space: shown[i], small: true) }
        }
      } else {
        SectionCard(tr(S.spaces), symbol: "person.2", more: all) {
          if shown.isEmpty {
            SectionEmpty("person.2")
          } else {
            WidgetTiles(count: shown.count, columns: 3, rows: 2, aspect: 4.0 / 3, stretch: true) { i, _ in
              cover(shown[i]) {
                SpaceBackdrop(thumbs: spaces.pictures.thumbs, space: shown[i], small: true)
                  .overlay(alignment: .bottomLeading) {
                    Text(shown[i].name).font(.subheadline.weight(.bold)).kerning(-0.2).lineLimit(2).minimumScaleFactor(0.8)
                      .foregroundStyle(.white).padding(.horizontal, 10).padding(.bottom, 8)
                  }
              }
              .clipShape(.rect(cornerRadius: Corner.medium, style: .continuous))
            }
          }
        }
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("spaces-widget")
    .task(id: phase == .background) { if phase != .background { await model.run() } }
  }

  private func cover(_ space: Space, @ViewBuilder _ label: () -> some View) -> some View {
    Button { if !Fingers.several { open(space.id) } } label: { label().contentShape(.rect) }
      .buttonStyle(PressStyle())
      .accessibilityLabel([space.name, spaces.line(space)].joined(separator: ", "))
      .accessibilityIdentifier("space")
  }
}
#endif
