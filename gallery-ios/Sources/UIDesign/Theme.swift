import SwiftUI

/// One of the accent colors, as it is in light and in dark.
public struct Accent: Hashable, Sendable {
  public let light: UInt32
  public let dark: UInt32

  public init(light: UInt32, dark: UInt32) {
    self.light = light
    self.dark = dark
  }

  /// By the name the settings have for it. Their order is the Flutter app's, and their colors what it makes of them.
  public static let all: KeyValuePairs<String, Accent> = [
    "indigo": Accent(light: 0x4150AF, dark: 0xACCBFA), "deepPurple": Accent(light: 0x6D5097, dark: 0xD8BAFE),
    "pink": Accent(light: 0x983E6E, dark: 0xFEAFD5), "red": Accent(light: 0x9A4434, dark: 0xFEB5A4),
    "orange": Accent(light: 0xBF3F00, dark: 0xFFB696), "yellow": Accent(light: 0x7C5811, dark: 0xEFBF76),
    "lime": Accent(light: 0x5C6311, dark: 0xC8CC77), "green": Accent(light: 0x266B31, dark: 0x91D794),
    "cyan": Accent(light: 0x016876, dark: 0x00DAF5), "slateGray": Accent(light: 0x5F5D6A, dark: 0xC7C5D4),
  ]

  public static let standard = Accent(light: 0x4150AF, dark: 0xACCBFA)
  public static func named(_ name: String) -> Accent { all.first { $0.key == name }?.value ?? standard }

  public func rgb(_ scheme: ColorScheme) -> UInt32 { scheme == .dark ? dark : light }

  /// Follows the theme of where it is drawn.
  public var color: Color {
    #if canImport(UIKit)
      Color(uiColor: UIColor { UIColor(Color(rgb: $0.userInterfaceStyle == .dark ? dark : light)) })
    #else
      Color(rgb: light)
    #endif
  }
}

extension Color {
  public init(rgb: UInt32) {
    self.init(.sRGB, red: Double(rgb >> 16 & 255) / 255, green: Double(rgb >> 8 & 255) / 255, blue: Double(rgb & 255) / 255)
  }

  /// Black or white, whichever can be read on it.
  public static func on(rgb: UInt32) -> Color {
    let light = 0.299 * Double(rgb >> 16 & 255) + 0.587 * Double(rgb >> 8 & 255) + 0.114 * Double(rgb & 255)
    return light > 150 ? .black : .white
  }
}

extension EnvironmentValues {
  @Entry public var accent = Accent.standard
  /// Pages behind lists and forms take a little of the accent color.
  @Entry public var isColorful = false
}

private struct PageColor: ViewModifier {
  @Environment(\.isColorful) private var isColorful

  func body(content: Content) -> some View {
    if isColorful {
      content.scrollContentBackground(.hidden).background { PageTint().ignoresSafeArea() }
    } else {
      content
    }
  }
}

/// The little of the accent a page takes when the user chose colour, laid over whatever the page is drawn on; nothing
/// otherwise.
public struct PageTint: View {
  @Environment(\.accent) private var accent
  @Environment(\.isColorful) private var isColorful
  @Environment(\.colorScheme) private var scheme

  public init() {}

  public var body: some View {
    if isColorful { Color(rgb: accent.rgb(scheme)).opacity(Self.strength(scheme)) }
  }

  public static func strength(_ scheme: ColorScheme) -> Double { scheme == .dark ? 0.16 : 0.1 }
}

#if canImport(UIKit)
  extension Accent {
    /// The page's own colour with the tint laid over it, as one opaque colour that follows light and dark: for what UIKit
    /// paints itself.
    public var paper: UIColor {
      UIColor { t in
        let dark = t.userInterfaceStyle == .dark
        let c = dark ? self.dark : self.light, k = CGFloat(PageTint.strength(dark ? .dark : .light))
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        UIColor.systemBackground.resolvedColor(with: t).getRed(&r, green: &g, blue: &b, alpha: &a)
        func mix(_ base: CGFloat, _ part: UInt32) -> CGFloat { base * (1 - k) + CGFloat(part & 255) / 255 * k }
        return UIColor(red: mix(r, c >> 16), green: mix(g, c >> 8), blue: mix(b, c), alpha: 1)
      }
    }
  }
#endif

extension View {
  /// The background of a list or a form, as the user chose it.
  public func pageColor() -> some View { modifier(PageColor()) }
}
