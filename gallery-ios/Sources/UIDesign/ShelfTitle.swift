#if canImport(UIKit)
import GalleryStrings
import SwiftUI

/// Title of a shelf, as the prototype's `ShelfTitle`: bold, with a chevron to all of it where there is more.
public struct ShelfTitle: View {
  private let title: String
  private let more: (() -> Void)?
  private let action: (String, () -> Void)?
  private let isInset: Bool
  @Environment(\.strings) private var tr

  /// `more` opens all of it; `action` is a second way in, such as the map beside Places.
  /// `isInset` false: no space at its sides or above it, for a widget that stands in its place already (a section of the
  /// Collections page at a size that is cells of its grid, #1425); the same title and the same space below it.
  public init(_ title: String, action: (String, () -> Void)? = nil, isInset: Bool = true, more: (() -> Void)? = nil) {
    self.title = title
    self.more = more
    self.action = action
    self.isInset = isInset
  }

  /// Between one section of the Library and the next, and between a title and what it names: the same everywhere.
  public static let above: CGFloat = 26
  public static let below: CGFloat = 10

  public var body: some View {
    HStack(alignment: .firstTextBaseline) {
      if let more {
        Button(action: more) {
          HStack(alignment: .firstTextBaseline, spacing: 6) {
            Text(title).font(.title2.weight(.bold)).kerning(-0.3).foregroundStyle(.primary)
            Image(systemName: "chevron.forward").font(.body.weight(.semibold)).foregroundStyle(.secondary)
              .flipsForRightToLeftLayoutDirection(true)
          }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(title)
        .accessibilityHint(tr(S.view_all))
      } else {
        Text(title).font(.title2.weight(.bold)).kerning(-0.3)
      }
      Spacer()
      if let action { Button(action.0, action: action.1).font(.body.weight(.semibold)) }
    }
    .accessibilityAddTraits(.isHeader)
    .padding(.horizontal, isInset ? 18 : 0).padding(.top, isInset ? Self.above : 0).padding(.bottom, Self.below)
  }
}

/// A section at a size that is cells: the shelf's title (`ShelfTitle`, without the space a shelf brings around it, which the
/// grid gives), the title opening all of it, over the section's items.
public struct SectionWidget<Content: View>: View {
  private let title: String
  private let action: (String, () -> Void)?
  private let more: () -> Void
  private let content: Content

  public init(_ title: String, action: (String, () -> Void)? = nil, more: @escaping () -> Void, @ViewBuilder content: () -> Content) {
    self.title = title
    self.action = action
    self.more = more
    self.content = content()
  }

  public var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      ShelfTitle(title, action: action, isInset: false, more: more).lineLimit(1)
      content.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
  }
}

/// How much a section shows at a size that is cells, in at most `columns` × `rows` places: fewer items take fewer, larger
/// places (`TileFit`), so none is left empty.
public struct SectionFit: Sendable, Equatable {
  public let columns: Int
  public let rows: Int
  public var most: Int { columns * rows }

  public init(columns: Int, rows: Int) {
    self.columns = columns
    self.rows = rows
  }
}

/// A shelf's item shown larger or smaller: its cover filling what is left above its words, the shelf's corner where the cover
/// is as large as a shelf's (a smaller one gets the album list's smaller corner), and the shelf's type.
public struct ShelfTile<Cover: View>: View {
  private let name: String
  private let line: String?
  private let cover: Cover

  public init(name: String, line: String?, @ViewBuilder cover: () -> Cover) {
    self.name = name
    self.line = line
    self.cover = cover()
  }

  public var body: some View {
    GeometryReader { room in
      let words: CGFloat = line == nil ? 24 : 42
      let height = max(0, room.size.height - words)
      VStack(alignment: .leading, spacing: 1) {
        cover.frame(width: room.size.width, height: height).clipped()
          .clipShape(.rect(cornerRadius: ShelfTile.corner(width: room.size.width, height: height), style: .continuous))
        Text(name).font(.subheadline.weight(.semibold)).lineLimit(1).padding(.top, 6)
        if let line { Text(line).font(.footnote).foregroundStyle(.secondary).lineLimit(1) }
      }
    }
  }

  /// The shelf's corner for a cover at least about as large as a shelf's half, else the list's smaller one.
  public static func corner(width: CGFloat, height: CGFloat) -> CGFloat { min(width, height) >= 100 ? Corner.large : Corner.medium }
}
#endif
