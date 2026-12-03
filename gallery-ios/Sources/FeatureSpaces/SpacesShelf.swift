#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign
import UITimeline

/// Spaces as a shelf of the Library (20.1), where the bar shows Albums: the cards of the space list in a row, 290 by 190 as in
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
                .frame(width: width, height: 190)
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
#endif
