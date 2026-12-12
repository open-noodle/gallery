import GalleryStrings
import SwiftUI

// Small parts more than one feature draws, so that a list in Search looks like the list it came from (search spec 6.12):
// lifted out of the features that had them, never copied.

/// Lines of chips that wrap, mirrored for right to left by SwiftUI. A chip wider than a line is narrowed to it.
public struct FlowLayout: Layout {
  let spacing: CGFloat

  public init(spacing: CGFloat) { self.spacing = spacing }

  public func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache _: inout ()) -> CGSize {
    let width = proposal.width ?? .infinity
    let places = places(width, subviews)
    return CGSize(width: width.isFinite ? width : places.map(\.maxX).max() ?? 0, height: places.map(\.maxY).max() ?? 0)
  }

  public func placeSubviews(in bounds: CGRect, proposal _: ProposedViewSize, subviews: Subviews, cache _: inout ()) {
    for (view, place) in zip(subviews, places(bounds.width, subviews)) {
      view.place(at: CGPoint(x: bounds.minX + place.minX, y: bounds.minY + place.minY), proposal: ProposedViewSize(place.size))
    }
  }

  private func places(_ width: CGFloat, _ subviews: Subviews) -> [CGRect] {
    var at = CGPoint.zero, line: CGFloat = 0
    return subviews.map { view in
      let wanted = view.sizeThatFits(ProposedViewSize(width: width, height: nil))
      let size = CGSize(width: min(wanted.width, width), height: wanted.height)
      if at.x > 0, at.x + size.width > width {
        at = CGPoint(x: 0, y: at.y + line + spacing)
        line = 0
      }
      defer { at.x += size.width + spacing }
      line = max(line, size.height)
      return CGRect(origin: at, size: size)
    }
  }
}

/// The skeleton a page shows while it loads, in the real layout: never a spinner on an empty screen.
public struct Skeleton: View {
  var cornerRadius: CGFloat

  public init(cornerRadius: CGFloat = Corner.large) { self.cornerRadius = cornerRadius }

  public var body: some View {
    RoundedRectangle(cornerRadius: cornerRadius).fill(.quaternary)
      .accessibilityHidden(true)
  }
}

/// A few choices side by side, such as All, Shared with me, Mine. Three words in one line have no room with the largest type,
/// so there it is a menu.
public struct FilterRow<Value: Hashable>: View {
  private let title: String
  private let selection: Binding<Value>
  private let values: [Value]
  private let label: (Value) -> String
  private let identifier: String
  @Environment(\.dynamicTypeSize) private var type

  public init(
    _ title: String, selection: Binding<Value>, values: [Value], identifier: String, label: @escaping (Value) -> String
  ) {
    self.title = title
    self.selection = selection
    self.values = values
    self.label = label
    self.identifier = identifier
  }

  public var body: some View {
    let picker = Picker(title, selection: selection) {
      ForEach(values, id: \.self) { Text(label($0)).tag($0) }
    }
    .accessibilityIdentifier(identifier)
    if type.isAccessibilitySize { picker.pickerStyle(.menu) } else { picker.pickerStyle(.segmented) }
  }
}

extension View {
  /// A symbol that only adorns words said elsewhere (its button's, its card's): hidden from VoiceOver, and named by those
  /// words, never by its own name, for whatever still reads it (the accessibility tree read "Love", "Go Down" and "Plus
  /// Rectangle On In A Rectangle").
  public func symbolSays(_ words: String) -> some View { accessibilityLabel(words).accessibilityHidden(true) }
}

/// Five stars, those up to the rating filled with the accent. Tapping a star sets it; tapping the one set takes it back. Its
/// words are the row's: each star is hidden from VoiceOver.
public struct StarRow: View {
  private let stars: Int?
  private let isEnabled: Bool
  private let font: Font
  private let set: (Int?) -> Void
  @Environment(\.strings) private var tr

  public init(_ stars: Int?, isEnabled: Bool = true, font: Font = .title2, set: @escaping (Int?) -> Void) {
    self.stars = stars
    self.isEnabled = isEnabled
    self.font = font
    self.set = set
  }

  public var body: some View {
    HStack(spacing: 6) {
      ForEach(1...5, id: \.self) { n in
        Button { set(n == stars ? nil : n) } label: {
          Image(systemName: n <= (stars ?? 0) ? "star.fill" : "star").font(font)
            .foregroundStyle(n <= (stars ?? 0) ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
        }
        .buttonStyle(.plain)
        .disabled(!isEnabled)
        // Each star by its number ("3 stars"), never by the symbol's own name, which is "Favorite".
        .symbolSays(tr(S.rating_count, ["count": .number(n)]))
      }
    }
  }
}

#if canImport(UIKit)
import UIKit

/// A tag as a chip: its name opens it where `open` is given, and an ✕ takes it away where `remove` is. Held, it copies the name.
/// Chosen (`isOn`), it is filled with the tint; compact, it fits a widget of search's Filters page (search spec 6.6).
public struct TagChip: View {
  private let text: String
  private let isOn: Bool
  private let compact: Bool
  private let open: (() -> Void)?
  private let remove: (() -> Void)?
  @Environment(\.strings) private var strings

  public init(_ text: String, isOn: Bool = false, compact: Bool = false, open: (() -> Void)? = nil, remove: (() -> Void)? = nil) {
    self.text = text
    self.isOn = isOn
    self.compact = compact
    self.open = open
    self.remove = remove
  }

  public var body: some View {
    HStack(spacing: 4) {
      Button(text) { open?() }
        .buttonStyle(.plain).lineLimit(1)
        .disabled(open == nil)
        .accessibilityHint(open == nil ? "" : strings(S.view_all))
      if let remove {
        Button(action: remove) {
          Image(systemName: "xmark").font(.caption2.weight(.bold))
        }
        .buttonStyle(.plain)
        .accessibilityLabel(strings(S.remove_tag))
      }
    }
    .font(compact ? .caption : .subheadline)
    .padding(.horizontal, compact ? 8 : 10)
    .padding(.vertical, compact ? 3 : 6)
    .background(Capsule().fill(.tint.opacity(isOn ? 1 : 0.12)))
    .overlay(Capsule().strokeBorder(.separator).opacity(isOn ? 0 : 1))
    .contextMenu { Button(strings(S.copy_to_clipboard), systemImage: "doc.on.doc") { UIPasteboard.general.string = text } }
  }
}
#endif
