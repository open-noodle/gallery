#if canImport(UIKit)
import CoreModel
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

/// A section as a mosaic of its first covers, edge to edge, with its name over them: each cover opens what it is, the name
/// opens all of it. Four make two by two; fewer share the whole of it (`TileFit`), so none is left an empty place.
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
    Group {
      if count == 0 {
        Rectangle().fill(.quaternary).accessibilityHidden(true)
      } else {
        WidgetTiles(count: count, columns: 2, rows: 2, spacing: 2, aspect: 4.0 / 3, stretch: true) { i, _ in
          tile(i).clipped()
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

/// A card's contents in at most `columns` by `rows` places that fill it: `tile(i, size)` for each of the first `count`.
/// Fewer items take fewer, larger places (`TileFit`). Kept to their `aspect` (faces), a short last row is centred; stretched
/// (covers), its items share the whole row.
public struct WidgetTiles<Tile: View>: View {
  private let count: Int
  private let columns: Int
  private let rows: Int
  private let spacing: CGFloat
  private let aspect: Double
  private let stretch: Bool
  private let tile: (Int, CGSize) -> Tile

  public init(
    count: Int, columns: Int, rows: Int, spacing: CGFloat = 8, aspect: Double, stretch: Bool,
    @ViewBuilder tile: @escaping (Int, CGSize) -> Tile
  ) {
    self.count = count
    self.columns = columns
    self.rows = rows
    self.spacing = spacing
    self.aspect = aspect
    self.stretch = stretch
    self.tile = tile
  }

  public var body: some View {
    GeometryReader { room in
      let lines = TileFit.rows(
        count: count, maxColumns: columns, maxRows: rows, width: room.size.width, height: room.size.height,
        gap: spacing, aspect: aspect, stretch: stretch)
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
