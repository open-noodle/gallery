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

/// Spaces on the Collections page at a size that is cells of its grid (#1425), in the shelf's look: its title, then the first
/// spaces in the list's order as the shelf's cards, their words fewer where the cards are smaller. Small, one; large, two side
/// by side; extra large, three of the shelf's own, one under another. Fewer spaces take fewer, larger places.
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

  /// How many, in how many columns and rows, at each size, and how many words a card has.
  public static func fit(_ size: WidgetSize) -> SectionFit {
    switch size {
    case .small: SectionFit(columns: 1, rows: 1)
    case .xlarge: SectionFit(columns: 1, rows: 3)
    default: SectionFit(columns: 2, rows: 1)
    }
  }

  /// Its name and how many photos, as two to a row are in the list; at extra large, as wide as the shelf's, all of the shelf's
  /// words.
  static func density(_ size: WidgetSize) -> CardDensity { size == .xlarge ? .large : .medium }

  public var body: some View {
    let model = spaces.list, fit = Self.fit(size)
    let shown = Array(model.shown.prefix(fit.most))
    SectionWidget(tr(S.spaces), more: all) {
      if shown.isEmpty {
        SectionEmpty("person.2")
      } else {
        WidgetTiles(count: shown.count, columns: fit.columns, rows: fit.rows, spacing: 12, aspect: size == .xlarge ? 1.9 : 1.4, stretch: true) { i, _ in
          SpaceCard(
            spaces: spaces, space: shown[i], news: model.news(shown[i], tr), zoom: nil, density: Self.density(size), fills: true
          ) { open(shown[i].id) }
        }
      }
    }
    .accessibilityElement(children: .contain)
    .accessibilityIdentifier("spaces-widget")
    .task(id: phase == .background) { if phase != .background { await model.run() } }
  }
}
#endif
