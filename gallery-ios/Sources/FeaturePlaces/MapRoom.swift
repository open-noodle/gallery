import CoreGraphics
import UIMotion

/// How high what lies over the map stands, on a phone. The bars at the bottom fold and unfold as the photos scroll, and go while
/// searching, when the keyboard comes: the page is taller or shorter for it, but the map and the sheet's top stay where they are.
struct MapRoom {
  /// The page's height inside the safe area, and what the bars and the home indicator take below it now.
  let height: CGFloat, below: CGFloat
  /// The most they took at this size of the page: the bars unfolded.
  let bars: CGFloat
  /// What is taken from the bottom of the screen with the keyboard: as `below`, while there is none.
  let keyboard: CGFloat
  let isSearching: Bool

  /// What the page gains now that the bars take less.
  private var gained: CGFloat { bars - below }
  private var rest: CGFloat { height - gained }

  /// How much of the map the sheet covers as it peeks: pulled up it lies over the map, which stays where it was.
  var peek: CGFloat { max(rest * 0.25, 148) }

  /// From the bottom of the safe area.
  func sheet(expanded: Bool) -> CGFloat { (expanded ? rest * 0.75 : peek) + gained }

  /// The search's field, which the keyboard holds up. Without a keyboard it lies over the sheet.
  var field: CGFloat { isSearching && keyboard > below ? keyboard - below + Approved.Search.listRoom : 0 }

  /// What can be pressed: over the sheet as it peeks, and over the field.
  var buttons: CGFloat { max(sheet(expanded: false), field) }
}
