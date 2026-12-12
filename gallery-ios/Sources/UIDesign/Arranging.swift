#if canImport(UIKit)
import SwiftUI

// The pieces of the app's arranging screens, shared so that they look the same everywhere: the tab bar's settings
// (`BarScreen`), the Filters page's edit mode (search spec 6.6), a space's albums and Cleanup's hints.

/// A row that adds something to a list: a green ⊕ before what it adds, grey while the list is full.
public struct AddRow<Label: View>: View {
  private let isFull: Bool
  private let action: () -> Void
  private let label: Label

  public init(isFull: Bool = false, action: @escaping () -> Void, @ViewBuilder label: () -> Label) {
    self.isFull = isFull
    self.action = action
    self.label = label()
  }

  public var body: some View {
    Button(action: action) {
      HStack(spacing: 14) {
        Image(systemName: "plus.circle.fill").font(.title3).foregroundStyle(.white, isFull ? .gray : .green)
          .accessibilityHidden(true)
        label
      }
      .frame(maxWidth: .infinity, alignment: .leading)
      .contentShape(.rect)
    }
    .foregroundStyle(.primary)
  }
}

/// What a list holds at most, under it: red once an add was refused.
public struct LimitNote: View {
  private let text: String
  private let isRefused: Bool

  public init(_ text: String, isRefused: Bool) {
    self.text = text
    self.isRefused = isRefused
  }

  public var body: some View {
    Text(text).foregroundStyle(isRefused ? Color.red : Color.secondary)
  }
}

/// Where something will go: a dashed outline in the accent.
public struct DashedOutline: View {
  private let corner: CGFloat

  public init(corner: CGFloat) { self.corner = corner }

  public var body: some View {
    RoundedRectangle(cornerRadius: corner, style: .continuous).strokeBorder(.tint, style: StrokeStyle(lineWidth: 1.5, dash: [5, 4]))
  }
}

extension View {
  /// A short hint over the content, in a glass capsule.
  public func hintCapsule() -> some View {
    font(.footnote.weight(.semibold)).padding(10).glassEffect(.regular, in: .capsule)
  }
}
#endif
