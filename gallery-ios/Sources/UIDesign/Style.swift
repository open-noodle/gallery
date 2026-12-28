import GalleryStrings
import SwiftUI
import UIMotion

// The app's one look: Liquid Glass. Every screen takes its buttons, corners and sheet bars from here, never from a style of its
// own, so a button on Cleanup looks like a button on Settings.

/// The three corner roundings of anything drawn as a surface: a chip or a small thumbnail, a card, a panel or a sheet's block.
public enum Corner {
  public static let small: CGFloat = 8
  public static let medium: CGFloat = 14
  public static let large: CGFloat = 22
}

/// What a button is for, which decides how it looks.
public enum ButtonKind: Sendable {
  /// The one thing the screen is for: filled with the accent.
  case main
  /// Everything else a screen offers beside it: clear glass.
  case secondary
  /// Removes something for good: filled red.
  case destructive
}

extension View {
  /// A button in the app's look: a capsule of glass, filled for the main and destructive ones. `wide` fills the width it is
  /// given, as the one button at the end of a screen does. `tint` fills a main button with a colour of its own instead of the
  /// accent.
  @ViewBuilder public func button(_ kind: ButtonKind, wide: Bool = false, small: Bool = false, tint: Color? = nil) -> some View {
    let sized = buttonBorderShape(.capsule).controlSize(small ? .small : kind == .secondary ? .regular : .large)
      .buttonSizing(wide ? .flexible : .automatic)
    switch kind {
    case .main:
      if let tint { sized.buttonStyle(.glassProminent).tint(tint) } else { sized.buttonStyle(.glassProminent).modifier(AccentFill()) }
    case .secondary: sized.buttonStyle(.glass)
    case .destructive: sized.buttonStyle(.glassProminent).tint(.red)
    }
  }

  /// A round glass button over a photo or a video, its symbol in `tint`.
  public func photoButton(tint: Color? = nil) -> some View {
    buttonStyle(.glass).buttonBorderShape(.circle).tint(tint)
  }
}

/// Fills a prominent button with the accent, its words black or white, whichever can be read on it: the system's are always
/// white, also on the light accents of the dark theme. A disabled button keeps the system's grey.
private struct AccentFill: ViewModifier {
  @Environment(\.accent) private var accent
  @Environment(\.colorScheme) private var scheme
  @Environment(\.isEnabled) private var isEnabled

  func body(content: Content) -> some View {
    content
      .foregroundStyle(isEnabled ? AnyShapeStyle(Color.on(rgb: accent.rgb(scheme))) : AnyShapeStyle(.tertiary))
      .tint(accent.color)
  }
}

/// Gives under the finger: cards, tiles and anything else that is pressed as a picture, not as a button.
public struct PressStyle: ButtonStyle {
  private let scale: CGFloat
  @Environment(\.motionPolicy) private var policy
  public init(scale: CGFloat = 0.96) { self.scale = scale }

  public func makeBody(configuration c: Configuration) -> some View {
    c.label
      .scaleEffect(c.isPressed && !policy.reduced ? scale : 1)
      .opacity(c.isPressed && policy.reduced ? 0.7 : 1)
      .animation(policy.move(c.isPressed ? Motion.snappy : Motion.bouncy), value: c.isPressed)
  }
}

/// Closes a sheet without doing anything: the system's glass ✕, at the leading end of the sheet's bar.
public struct CancelButton: ToolbarContent {
  private let action: () -> Void
  @Environment(\.strings) private var tr
  public init(action: @escaping () -> Void) { self.action = action }

  public var body: some ToolbarContent {
    ToolbarItem(placement: .cancellationAction) {
      Button(tr(S.cancel), systemImage: "xmark", role: .cancel, action: action).keyboardShortcut(.cancelAction)
    }
  }
}

/// Does what a sheet is for and closes it: the system's filled ✓ at the trailing end, or its words when they say more than ✓.
public struct ConfirmButton: ToolbarContent {
  private let title: String?
  private let isBusy: Bool
  private let isEnabled: Bool
  private let action: () -> Void
  @Environment(\.strings) private var tr

  public init(_ title: String? = nil, isEnabled: Bool = true, isBusy: Bool = false, action: @escaping () -> Void) {
    self.title = title
    self.isEnabled = isEnabled
    self.isBusy = isBusy
    self.action = action
  }

  public var body: some ToolbarContent {
    ToolbarItem(placement: .confirmationAction) {
      if isBusy {
        ProgressView()
      } else if let title {
        Button(title, role: .confirm, action: action).disabled(!isEnabled)
      } else {
        Button(tr(S.done), systemImage: "checkmark", role: .confirm, action: action).disabled(!isEnabled)
      }
    }
  }
}
