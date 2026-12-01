import UIKit

/// Watches how many fingers are down, for the whole window. Two fingers rarely land or lift together, so each could pass for
/// a tap: from the moment a second one lands until a little after the last one lifts, nothing is a tap.
final class Fingers: UIGestureRecognizer {
  private static var down = 0
  private static var many = false
  private static var endedAt = 0.0

  /// More than one finger is, or just was, on the screen.
  static var several: Bool { many || CACurrentMediaTime() - endedAt < 0.3 }

  static func watch(_ w: UIWindow) {
    if w.gestureRecognizers?.contains(where: { $0 is Fingers }) == true { return }
    let f = Fingers()
    f.cancelsTouchesInView = false
    f.delaysTouchesEnded = false
    w.addGestureRecognizer(f)
  }

  private func count(_ e: UIEvent) {
    Fingers.down = (e.touches(for: self) ?? []).filter { $0.phase != .ended && $0.phase != .cancelled }.count
    if Fingers.down > 1 { Fingers.many = true }
  }

  override func touchesBegan(_ t: Set<UITouch>, with e: UIEvent) { count(e) }
  override func touchesMoved(_ t: Set<UITouch>, with e: UIEvent) {}

  override func touchesEnded(_ t: Set<UITouch>, with e: UIEvent) {
    count(e)
    if Fingers.down == 0 { state = .failed }
  }

  override func touchesCancelled(_ t: Set<UITouch>, with e: UIEvent) { touchesEnded(t, with: e) }

  override func reset() {
    super.reset()
    if Fingers.many { Fingers.endedAt = CACurrentMediaTime() }
    Fingers.many = false
    Fingers.down = 0
  }

  // It only looks on: nothing stops it, and it stops nothing.
  override func canPrevent(_ o: UIGestureRecognizer) -> Bool { false }
  override func canBePrevented(by o: UIGestureRecognizer) -> Bool { false }
}
