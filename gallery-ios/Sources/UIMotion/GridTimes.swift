import Foundation
import QuartzCore

/// Times of the grid that are not a token, in seconds: the prototype's.
public enum GridTimes {
  /// After a pinch of cards, taps wait this long: its fingers do not lift at once, and the last one opened a card.
  public static let tapsAfterPinch = Duration.milliseconds(350)
  /// Dates leave when a pinch starts; they come back on `Motion.base`.
  public static let datesOut = 0.1
  /// The dissolve between two densities is never faster than this.
  public static let zoomFade = 0.24
  public static let zoomFadeReduced = 0.02
  /// Let go, the pinched photo eases from under the fingers into its column in this long.
  public static let align = 0.32
  /// How long a dissolve waits for the incoming density's pictures, under the fingers and after them.
  public static let zoomWait = 0.45
  public static let zoomWaitSettled = 0.5
  public static let zoomCheck = 0.03
  /// Still for this long is at rest; then, what is on screen is looked at again after `restRetry`.
  public static let rest = 0.12
  public static let restRetry = 0.2
  /// Dense pages keep the old picture this long before the new one takes over.
  public static let denseKeep = 0.45
  /// A finger selects after, and presses a tile in after.
  public static let hold = 0.38
  public static let press = 0.07
  /// Nothing is a tap until this long after the last of several fingers.
  public static let twoFingers = 0.3
  /// The scrubber: hides after, rolls its text at most every, in.
  public static let scrubHide = 1.2
  public static let rollEvery = 0.1
  public static let roll = 0.14
  public static let tint = 0.2
  /// The rolling title: after this much rest, never twice within, and in a long scroll every.
  public static let titleRest = 0.32
  public static let titleApart = 1.0
  public static let titleLong = 1.4
  public static let monthEvery = 0.12
  /// The mark of a finished upload.
  public static let uploaded = 1.4
  /// The system's tab bar looks folded after 0.4 s, but its row of Years, Months and All is not done for about a second:
  /// opened before, the bar jumps open and the row stays over it: 0.6 s of that after 0.5 s, 0.3 s after 0.75 s, after 1 s
  /// only the row's own move up, as when the system opens the bar (iOS 27.0 simulator, 15 fps recordings).
  public static let barFold = 1.0
}

extension SpringToken {
  /// For layers that nothing can catch. Runs until it has settled.
  public func layer(_ key: String, from: Any, to: Any? = nil, additive: Bool = false) -> CASpringAnimation {
    let a = CASpringAnimation(keyPath: key)
    a.mass = 1
    a.stiffness = stiffness
    a.damping = 2 * damping * stiffness.squareRoot()
    a.fromValue = from
    if let to { a.toValue = to }
    a.isAdditive = additive
    a.duration = a.settlingDuration
    return a
  }
}

public enum LayerMotion {
  public static func fade(_ key: String = "opacity", from: Any, _ seconds: Double) -> CABasicAnimation {
    let a = CABasicAnimation(keyPath: key)
    a.fromValue = from
    a.duration = seconds
    return a
  }

  /// New contents dissolve over the old.
  public static func dissolve(_ seconds: Double) -> CATransition {
    let a = CATransition()
    a.type = .fade
    a.duration = seconds
    return a
  }

  /// Text that rolls on, upwards or downwards.
  public static func roll(down: Bool) -> CATransition {
    let a = CATransition()
    a.type = .push
    a.subtype = down ? .fromTop : .fromBottom
    a.duration = GridTimes.roll
    a.timingFunction = CAMediaTimingFunction(name: .easeOut)
    return a
  }

  /// The mark of a finished upload: stays, then goes.
  public static func goodbye() -> CAKeyframeAnimation {
    let a = CAKeyframeAnimation(keyPath: "opacity")
    a.values = [1, 1, 0]
    a.keyTimes = [0, 0.7, 1]
    a.duration = GridTimes.uploaded
    return a
  }

  public static func wave(_ key: String, from: Any, to: Any) -> CABasicAnimation {
    let a = CABasicAnimation(keyPath: key)
    a.fromValue = from
    a.toValue = to
    a.duration = Motion.wave
    a.timingFunction = CAMediaTimingFunction(name: .easeInEaseOut)
    return a
  }
}

#if canImport(UIKit)
import UIKit

extension MotionPolicy {
  /// What the system asks for now.
  @MainActor public static var system: MotionPolicy { MotionPolicy(reduced: UIAccessibility.isReduceMotionEnabled) }
}

extension Haptics {
  /// Whatever is animating takes the color over.
  public static func tint(_ change: @escaping () -> Void) {
    UIView.animate(withDuration: GridTimes.tint, delay: 0, options: [.beginFromCurrentState], animations: change)
  }
}
#endif
