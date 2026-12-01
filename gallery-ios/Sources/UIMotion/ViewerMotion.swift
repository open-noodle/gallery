import Foundation

/// Times of the viewer that are not a token, in seconds: the prototype's.
public enum ViewerTimes {
  /// Controls come a little after the photo started to grow.
  public static let chromeAfter = 0.1
  /// They come back when the details have nearly left.
  public static let chromeBack = 0.2
  /// The photos beside the open one load when it has had its turn.
  public static let neighbors = 0.1
  /// Controls over a video that plays leave by themselves (Flutter's).
  public static let controls = 5.0
  /// A video that is swept past is not started (Flutter's).
  public static let settle = 0.2
  /// How often a scrub asks the player, and how long without progress is waiting (Flutter's).
  public static let seek = 0.15
  public static let stalled = 1.0
  public static let hearts = 0.78
}

/// Shares and sizes of the viewer's gestures: the prototype's.
public enum ViewerShape {
  /// Pulled down by `pullOver` of the height, the photo is this much smaller and the backdrop this much lighter.
  public static let pullShrink = 0.32, pullFade = 0.85, pullOver = 0.5
  public static let pullCorner = 14.0
  /// Pulled up by this share of the height, the details are there.
  public static let detailsOver = 0.45
  /// Between two photos.
  public static let gap = 16.0
  /// What has no tile to fly to shrinks to this (Android 6.3).
  public static let sourceless = 0.9
  /// A swipe from the leading edge closes across this share of the width.
  public static let edgeAt = 0.3
}

extension SpringToken {
  /// How far past its end it goes, as a share of the way.
  public var overshoot: Double {
    damping >= 1 ? 0 : exp(-Double.pi * damping / (1 - damping * damping).squareRoot())
  }

  /// The same spring, kept from going further past a tile than a quarter of its side. A tile that is large beside the way
  /// there is reached as ever.
  public func landing(in side: Double, after way: Double) -> SpringToken {
    let allowed = max(side, 0) * 0.25
    guard way > 0, overshoot * way > allowed else { return self }
    let share = log(max(allowed / way, 0.0001))
    let needed = -share / (Double.pi * Double.pi + share * share).squareRoot()
    return SpringToken(damping: min(1, max(damping, needed)), stiffness: stiffness)
  }
}

#if canImport(UIKit)
import UIKit

extension SpringToken {
  /// For views that nothing can catch while it runs.
  @MainActor public func animator(_ change: @escaping () -> Void) -> UIViewPropertyAnimator {
    let timing = UISpringTimingParameters(
      mass: 1, stiffness: stiffness, damping: 2 * damping * stiffness.squareRoot(), initialVelocity: .zero)
    let animator = UIViewPropertyAnimator(duration: 0, timingParameters: timing)
    animator.addAnimations(change)
    return animator
  }
}

extension LayerMotion {
  /// A copy of a photo lifts, arcs into a button and is gone: the prototype's.
  public static func send(from a: CGPoint, to b: CGPoint, after delay: Double = 0) -> CAAnimationGroup {
    let path = CGMutablePath()
    path.move(to: a)
    path.addQuadCurve(to: b, control: CGPoint(x: a.x + (b.x - a.x) * 0.15, y: min(a.y, b.y) - 70 + (b.y - a.y) * 0.3))
    let move = CAKeyframeAnimation(keyPath: "position")
    move.path = path
    func keys(_ key: String, _ values: [Double], _ times: [NSNumber]) -> CAKeyframeAnimation {
      let a = CAKeyframeAnimation(keyPath: key)
      a.values = values
      a.keyTimes = times
      return a
    }
    let all = CAAnimationGroup()
    all.animations = [move, keys("transform.scale", [1, 1.06, 0.12], [0, 0.18, 1]), keys("opacity", [1, 1, 0], [0, 0.82, 1])]
    all.duration = Motion.send
    all.beginTime = CACurrentMediaTime() + delay
    all.fillMode = .both
    all.isRemovedOnCompletion = false
    all.timingFunction = CAMediaTimingFunction(controlPoints: 0.4, 0, 0.6, 1)
    return all
  }

  /// A heart that leaves: out, turned, smaller, gone.
  public static func heart(to: CGPoint, turn: CGFloat) -> CAAnimationGroup {
    func basic(_ key: String, _ value: Any) -> CABasicAnimation {
      let a = CABasicAnimation(keyPath: key)
      a.toValue = value
      return a
    }
    let all = CAAnimationGroup()
    all.animations = [
      basic("position", to), basic("transform.scale", 0.4), basic("transform.rotation.z", turn), basic("opacity", 0)
    ]
    all.duration = ViewerTimes.hearts
    all.timingFunction = CAMediaTimingFunction(name: .easeOut)
    all.fillMode = .forwards
    all.isRemovedOnCompletion = false
    return all
  }
}
#endif
