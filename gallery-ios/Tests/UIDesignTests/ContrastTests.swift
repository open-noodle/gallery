import SwiftUI
import Testing
import UIDesign

struct ContrastTests {
  /// WCAG's relative luminance.
  private func luminance(_ color: Color) -> Double {
    let c = color.resolve(in: EnvironmentValues())
    return 0.2126 * Double(c.linearRed) + 0.7152 * Double(c.linearGreen) + 0.0722 * Double(c.linearBlue)
  }

  private func contrast(_ a: Color, _ b: Color) -> Double {
    let (x, y) = (luminance(a), luminance(b))
    return (max(x, y) + 0.05) / (min(x, y) + 0.05)
  }

  @Test func wordsOnEveryAccentCanBeReadInLightAndInDark() {
    for (name, accent) in Accent.all {
      for scheme in [ColorScheme.light, .dark] {
        let rgb = accent.rgb(scheme)
        // 4.5 : 1 is WCAG AA for text.
        #expect(contrast(Color.on(rgb: rgb), Color(rgb: rgb)) >= 4.5, "\(name), \(scheme)")
      }
    }
  }
}
