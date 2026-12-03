#if canImport(UIKit)
import UIKit

/// Live Text's part of the viewer (40), kept apart so the controller only calls it.
extension ViewerController {
  /// The photo in front reads its text; the others stop.
  func frontText() {
    for p in pager.pages.values { p.readsText = p === page }
    // A page that came into front by a swipe has not seen the controls yet.
    placeLiveText(shown: controls.visible && !flight.isMoving)
  }

  /// Follows the controls: no button while the photo flies, is pulled, is zoomed or under the details.
  func placeLiveText(shown: Bool) {
    guard let p = page else { return }
    let covering = [strip, stackStrip, videoControls].filter { !$0.isHidden }.map(\.frame.minY)
    let top = covering.min() ?? view.bounds.height - view.safeAreaInsets.bottom
    p.liveTextStage(controls: shown, away: controls.away, bottom: view.bounds.height - top)
  }

  /// A touch on what Live Text offers is not a tap, hold or pull of the viewer.
  func liveTextClaims(_ r: UIGestureRecognizer, _ t: UITouch) -> Bool {
    guard let p = page else { return false }
    let g: LiveTextScene.Gesture
    if r === pan {
      g = .pull
    } else if let tap = r as? UITapGestureRecognizer {
      g = tap.numberOfTapsRequired > 1 ? .doubleTap : .tap
    } else if let hold = r as? UILongPressGestureRecognizer, hold.minimumPressDuration > 0 {
      // The catcher (no delay) holds a photo that flies, where Live Text is off anyway.
      g = .hold
    } else {
      return false
    }
    return p.liveTextClaims(g, at: t.location(in: view), in: view)
  }
}
#endif
