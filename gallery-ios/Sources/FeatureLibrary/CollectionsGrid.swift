#if canImport(UIKit)
import CoreAPI
import CoreModel
import GalleryImages
import SwiftUI
import UIDesign
import UIMotion
import UITimeline
import UIWidgetGrid

/// The Collections page's widgets on the shared grid (#1425), as `libraryLayout` arranges them. A section draws the view the
/// app registered for its size; the untouched page is every section at its default size, a band that wraps today's shelf
/// and is as tall as it measures itself, one under the other with nothing between: today's page. No editing yet.
public struct CollectionsGrid: View {
  private let model: LibraryModel
  private let views: CollectionsViews
  private let thumbs: Thumbs
  private let open: (Route) -> Void
  @State private var width: CGFloat = 0
  @Environment(\.dynamicTypeSize) private var typeSize

  public init(_ model: LibraryModel, views: CollectionsViews, thumbs: Thumbs, open: @escaping (Route) -> Void) {
    self.model = model
    self.views = views
    self.thumbs = thumbs
    self.open = open
  }

  public var body: some View {
    let context = model.layoutContext
    let shown = model.layout.isShown(context)
    // As the Filters page: four columns on a phone, two at accessibility sizes, more on a wider screen. Only cells use them.
    let columns = GridColumns.columns(
      width: max(0, width - 2 * Self.inset), gap: Approved.Search.gap, isLargeText: typeSize.isAccessibilitySize)
    let entries = model.layout.grid.inPackedOrder(columns: columns, shown).drawn(shown)
    let packed = CollectionsLayout.pack(entries, columns: columns)
    // No gap above a band: a shelf brings its own space above its title, as in today's stack. A card brings none: a shelf's
    // space stands above a row of them, and they stand in from the sides as the shelves' contents do.
    WidgetGrid(
      columns: columns, cell: Approved.Search.cell, gap: Approved.Search.gap, bandGap: 0, lead: ShelfTitle.above,
      inset: Self.inset, packed: packed
    ) {
      ForEach(entries, id: \.id) { entry in
        // Always one view, even where the shelf draws nothing: the grid pairs its views with the packed entries in order.
        VStack(alignment: .leading, spacing: 0) { widget(entry) }
          .accessibilityElement(children: .contain)
          .accessibilityIdentifier("collections-\(entry.id.rawValue)")
      }
    }
    .onGeometryChange(for: CGFloat.self, of: { $0.size.width }) { width = $0 }
  }

  /// How far cells stand in from each side: the shelves' margin.
  static let inset: CGFloat = 18

  /// The registered view of a section at its size, else its default size's; a pin's cover tile.
  private func widget(_ entry: GridEntry<CollectionsWidgetID>) -> AnyView {
    switch entry.id {
    case let .section(section):
      let draw = views.view(section, entry.size) ?? views.view(section, CollectionsCatalogue.widget(section).defaultSize)
      return draw?() ?? AnyView(EmptyView())
    case let .pin(text):
      return AnyView(PinTile(model: model, thumbs: thumbs, text: text, open: open))
    }
  }
}

/// A pin with a widget of its own: its cover with its name over it, opening its page. A stand-in until the pin widgets of
/// every size are built (slice 5).
struct PinTile: View {
  let model: LibraryModel
  let thumbs: Thumbs
  let text: String
  let open: (Route) -> Void

  var body: some View {
    let route = Pins.read([text]).first
    let face = route.flatMap(model.face)
    Button { if let route { open(route) } } label: {
      Captioned(thumbs: thumbs, cover: face?.cover, color: face?.color ?? 0, title: face?.label ?? "")
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
        .contentShape(.rect(cornerRadius: Corner.large))
    }
    .buttonStyle(PressStyle())
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(face?.label ?? "")
    .accessibilityAddTraits(.isButton)
  }
}
#endif
