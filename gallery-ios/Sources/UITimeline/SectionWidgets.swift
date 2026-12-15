#if canImport(UIKit)
import GalleryStrings
import SwiftUI
import UIDesign

// The Collections page's sections at the sizes that are cells of its grid (#1425): Albums, Spaces, People, Places and Memories
// small and large. Their default size is today's shelf; these are cards of their cells, which they fill exactly and clip to,
// so that on a wide screen they sit side by side. The features draw what is inside.

/// A section as a card: its name over its contents, the name opening all of it, as a shelf's title does.
public struct SectionCard<Content: View>: View {
  private let title: String
  private let symbol: String
  private let more: () -> Void
  private let content: Content

  public init(_ title: String, symbol: String, more: @escaping () -> Void, @ViewBuilder content: () -> Content) {
    self.title = title
    self.symbol = symbol
    self.more = more
    self.content = content()
  }

  public var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      SectionCardTitle(title, symbol: symbol, more: more)
      content.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
    }
    .padding(EdgeInsets(top: 10, leading: 12, bottom: 12, trailing: 12))
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: Corner.large, style: .continuous))
    .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
  }
}

/// A card's name with its symbol, and the chevron to all of it.
struct SectionCardTitle: View {
  let title: String
  let symbol: String
  let more: () -> Void
  @Environment(\.strings) private var tr

  init(_ title: String, symbol: String, more: @escaping () -> Void) {
    self.title = title
    self.symbol = symbol
    self.more = more
  }

  var body: some View {
    Button(action: more) {
      HStack(alignment: .firstTextBaseline, spacing: 5) {
        Image(systemName: symbol).font(.footnote.weight(.semibold)).foregroundStyle(.tint)
        Text(title).font(.subheadline.weight(.bold)).foregroundStyle(.primary).lineLimit(1)
        Image(systemName: "chevron.forward").font(.caption.weight(.semibold)).foregroundStyle(.secondary)
          .flipsForRightToLeftLayoutDirection(true)
        Spacer(minLength: 0)
      }
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(title)
    .accessibilityHint(tr(S.view_all))
    .accessibilityAddTraits([.isHeader, .isButton])
  }
}

/// A section as a mosaic of its first covers, two by two, edge to edge, with its name over them: each cover opens what it
/// is, the name opens all of it. Fewer than four leave their places empty.
public struct CoverMosaic<Tile: View>: View {
  private let title: String
  private let more: () -> Void
  private let count: Int
  private let tile: (Int) -> Tile

  /// `tile(i)` for each of the first `count` (at most four).
  public init(_ title: String, count: Int, more: @escaping () -> Void, @ViewBuilder tile: @escaping (Int) -> Tile) {
    self.title = title
    self.count = min(count, 4)
    self.more = more
    self.tile = tile
  }

  public var body: some View {
    Grid(horizontalSpacing: 2, verticalSpacing: 2) {
      ForEach(0..<2, id: \.self) { row in
        GridRow {
          ForEach(0..<2, id: \.self) { column in
            let i = row * 2 + column
            if i < count {
              tile(i).frame(maxWidth: .infinity, maxHeight: .infinity).clipped()
            } else {
              Rectangle().fill(.quaternary).frame(maxWidth: .infinity, maxHeight: .infinity).accessibilityHidden(true)
            }
          }
        }
      }
    }
    .overlay {
      LinearGradient(stops: [.init(color: .clear, location: 0.45), .init(color: .black.opacity(0.55), location: 1)], startPoint: .top, endPoint: .bottom)
        .allowsHitTesting(false)
    }
    .overlay(alignment: .bottomLeading) {
      Button(action: more) {
        HStack(alignment: .firstTextBaseline, spacing: 5) {
          Text(title).font(.subheadline.weight(.bold)).kerning(-0.2).lineLimit(1)
          Image(systemName: "chevron.forward").font(.caption.weight(.bold)).flipsForRightToLeftLayoutDirection(true)
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 12).padding(.top, 8).padding(.bottom, 10)
        .contentShape(.rect)
      }
      .buttonStyle(.plain)
      .accessibilityElement(children: .ignore)
      .accessibilityLabel(title)
      .accessibilityHint(tr(S.view_all))
      .accessibilityAddTraits([.isHeader, .isButton])
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .background(Color(.secondarySystemGroupedBackground))
    .clipShape(.rect(cornerRadius: Corner.large, style: .continuous))
  }

  @Environment(\.strings) private var tr
}

/// A card's contents in `columns` by `rows` equal places that fill it: `tile(i)` for each of the first `count`, the rest left
/// empty, so a section with few items keeps the same places.
public struct WidgetTiles<Tile: View>: View {
  private let count: Int
  private let columns: Int
  private let rows: Int
  private let spacing: CGFloat
  private let tile: (Int) -> Tile

  public init(count: Int, columns: Int, rows: Int, spacing: CGFloat = 8, @ViewBuilder tile: @escaping (Int) -> Tile) {
    self.count = count
    self.columns = columns
    self.rows = rows
    self.spacing = spacing
    self.tile = tile
  }

  public var body: some View {
    Grid(horizontalSpacing: spacing, verticalSpacing: spacing) {
      ForEach(0..<rows, id: \.self) { row in
        GridRow {
          ForEach(0..<columns, id: \.self) { column in
            let i = row * columns + column
            if i < count {
              tile(i).frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
              Color.clear.frame(maxWidth: .infinity, maxHeight: .infinity).accessibilityHidden(true)
            }
          }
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
