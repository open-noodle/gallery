import CoreGraphics

/// Where the words on a page's cover stand (an album's, a space's): always below the navigation bar's buttons, at every text
/// size, and faded out before they reach them as the page scrolls up. They slid under the back button ("‹ mily") and, at
/// accessibility text sizes, stood behind the buttons at rest.
public enum HeroLayout {
  /// Below the bar's bottom edge the words fade in over this much; above it nothing of them shows.
  public static let fade: CGFloat = 28
  /// From the cover's bottom edge to the words.
  public static let inset: CGFloat = 20

  /// The cover's height: `base`, or taller where words this tall would reach the bar, but never more than `most`.
  public static func height(base: CGFloat, words: CGFloat, bar: CGFloat, most: CGFloat) -> CGFloat {
    max(base, min(most, bar + fade + words + inset))
  }

  /// From the cover's top, where the words begin to show, with the page scrolled up by `scrolled`: the bar's bottom edge,
  /// which moves down the cover as the cover goes up under it.
  public static func cut(bar: CGFloat, scrolled: CGFloat) -> CGFloat { bar + max(0, scrolled) }
}
