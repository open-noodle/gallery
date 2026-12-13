#if canImport(UIKit)
import GalleryStrings
import SwiftUI

/// Title of a shelf, as the prototype's `ShelfTitle`: bold, with a chevron to all of it where there is more.
public struct ShelfTitle: View {
  private let title: String
  private let more: (() -> Void)?
  private let action: (String, () -> Void)?
  @Environment(\.strings) private var tr

  /// `more` opens all of it; `action` is a second way in, such as the map beside Places.
  public init(_ title: String, action: (String, () -> Void)? = nil, more: (() -> Void)? = nil) {
    self.title = title
    self.more = more
    self.action = action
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
    .padding(.horizontal, 18).padding(.top, Self.above).padding(.bottom, Self.below)
  }
}
#endif
