import CoreGraphics
import CoreModel

/// Where a card goes when it is let go, and what that means (`cleanup_deck.dart`, Android motion table).
public enum DeckThrow: Hashable, Sendable {
  /// Keep, or a series' button.
  case forward
  /// Trash, or skip a series.
  case back
  /// Favorite, or stack a burst.
  case up
}

public enum DeckRules {
  /// Of the card's width.
  public static let sideways = 0.28
  /// Of the card's height, upwards.
  public static let upwards = 0.16
  /// Points per second in the direction that leads: a short flick decides on speed alone.
  public static let speed = 800.0
  /// Previews decoded ahead of the top card, and thumbhashes.
  public static let previewsAhead = 3
  public static let hashesAhead = 10
  /// Radians of tilt per card width dragged.
  public static let tilt = 0.18

  /// What a drag that ends here decides; nil springs back. Down never decides. In right to left, forward is to the left, as
  /// every gesture mirrors (4.8).
  public static func decide(
    _ translation: CGSize, velocity: CGSize, card: CGSize, rightToLeft: Bool = false
  ) -> DeckThrow? {
    let x = rightToLeft ? -translation.width : translation.width, vx = rightToLeft ? -velocity.width : velocity.width
    let up = -translation.height, vUp = -velocity.height
    if abs(x) >= up {
      if abs(x) >= card.width * sideways || (abs(vx) >= speed && abs(vx) >= vUp) {
        // A fling against the drag goes where the finger went last.
        let direction = abs(vx) >= speed ? vx : x
        return direction > 0 ? .forward : direction < 0 ? .back : nil
      }
    } else if up >= card.height * upwards || vUp >= speed {
      return .up
    }
    return nil
  }

  /// How far the stamp shows, 0 to 1, and for which way: full at the threshold.
  public static func stamp(_ translation: CGSize, card: CGSize, rightToLeft: Bool = false) -> (DeckThrow, Double)? {
    let x = rightToLeft ? -translation.width : translation.width, up = -translation.height
    guard card.width > 0, card.height > 0 else { return nil }
    if abs(x) >= up, x != 0 {
      return (x > 0 ? .forward : .back, min(abs(x) / (card.width * sideways), 1))
    }
    if up > 0 { return (.up, min(up / (card.height * upwards), 1)) }
    return nil
  }

  /// A photo's mark for a throw.
  public static func mark(_ direction: DeckThrow) -> CleanupMark {
    switch direction {
    case .forward: .keep
    case .back: .trash
    case .up: .favorite
    }
  }

  public static func direction(_ mark: CleanupMark) -> DeckThrow {
    switch mark {
    case .keep: .forward
    case .trash: .back
    case .favorite: .up
    }
  }

  /// The ids whose previews and thumbhashes are wanted now, from the top card on (39.8).
  public static func window(_ undecided: [String]) -> (previews: [String], hashes: [String]) {
    (Array(undecided.prefix(previewsAhead + 1)), Array(undecided.prefix(hashesAhead + 1)))
  }
}

/// What a card's picture is: never blank, never waiting (39.8).
public enum CardFace: Hashable, Sendable {
  /// The preview has been decoded, or could not be: what there is shows.
  case preview
  /// Its thumbhash, with the thumbnail over it once there, until the preview lands.
  case placeholder
}
