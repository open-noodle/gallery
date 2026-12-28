import SwiftUI

/// How the parts of a recap page arrive.
public enum RecapMotion {
  /// A part that slides or grows into place.
  public static let arrive = Animation.spring(duration: 0.6, bounce: 0.15)
  /// A bar or a line that grows to its length.
  public static let grow = Animation.spring(duration: 0.8, bounce: 0)
  /// The slow move of a photo while its page is up.
  public static let drift = Animation.linear(duration: 6)
}
