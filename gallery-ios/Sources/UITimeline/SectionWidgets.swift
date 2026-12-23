#if canImport(UIKit)
import CoreModel
import GalleryStrings
import SwiftUI
import UIDesign

// The Collections page's sections at the sizes that are cells of its grid (#1425): Albums, Spaces, People, Places and Memories
// small, large and extra large. Every size keeps the look of the section's default size, today's shelf: its title, on the
// page's own background, with the shelf's items. A size changes how much is shown, never how it looks. They fill their cells
// exactly and clip to them, so that on a wide screen they sit side by side. The features draw what is inside; the title and
// its frame are `SectionWidget` (UIDesign).

/// A card's contents in at most `columns` by `rows` places that fill it: `tile(i, size)` for each of the first `count`.
/// Fewer items take fewer, larger places (`TileFit`). Kept to their `aspect` (faces), a short last row is centred, and
/// `largest` is the largest an item is drawn, as a width at that shape (nil: no cap); stretched (covers), its items share the
/// whole row.
public struct WidgetTiles<Tile: View>: View {
  private let count: Int
  private let columns: Int
  private let rows: Int
  private let spacing: CGFloat
  private let aspect: Double
  private let stretch: Bool
  private let largest: Double?
  private let tile: (Int, CGSize) -> Tile

  public init(
    count: Int, columns: Int, rows: Int, spacing: CGFloat = 8, aspect: Double, stretch: Bool,
    largest: Double? = nil, @ViewBuilder tile: @escaping (Int, CGSize) -> Tile
  ) {
    self.count = count
    self.columns = columns
    self.rows = rows
    self.spacing = spacing
    self.aspect = aspect
    self.stretch = stretch
    self.largest = largest
    self.tile = tile
  }

  public var body: some View {
    GeometryReader { room in
      let lines = TileFit.rows(
        count: count, maxColumns: columns, maxRows: rows, width: room.size.width, height: room.size.height,
        gap: spacing, aspect: aspect, stretch: stretch, largest: largest)
      let across = lines.max() ?? 1
      let height = (room.size.height - CGFloat(max(lines.count - 1, 0)) * spacing) / CGFloat(max(lines.count, 1))
      VStack(spacing: spacing) {
        ForEach(Array(lines.enumerated()), id: \.offset) { line, k in
          let first = lines.prefix(line).reduce(0, +)
          let width = (room.size.width - CGFloat((stretch ? k : across) - 1) * spacing) / CGFloat(stretch ? k : across)
          HStack(spacing: spacing) {
            ForEach(first..<(first + k), id: \.self) { i in
              tile(i, CGSize(width: width, height: height)).frame(width: width, height: height)
            }
          }
          .frame(maxWidth: .infinity)
        }
      }
    }
  }
}

/// What a card or mosaic shows while its section has nothing yet: its symbol, quietly.
public struct SectionEmpty: View {
  private let symbol: String
  public init(_ symbol: String) { self.symbol = symbol }
  public var body: some View {
    Image(systemName: symbol).font(.title2.weight(.medium)).foregroundStyle(.tertiary)
      .frame(maxWidth: .infinity, maxHeight: .infinity).accessibilityHidden(true)
  }
}
#endif
