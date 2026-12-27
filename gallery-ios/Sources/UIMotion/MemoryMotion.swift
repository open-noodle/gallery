import Foundation
import QuartzCore

/// Times of memories that are not a token, in seconds: the prototype's.
public enum MemoryTimes {
  /// A photo drifts for this long while it is up.
  public static let drift = 7.0
  /// A finger that leaves sooner has tapped; one that stays holds the clock.
  public static let tap = 0.28
  public static let chromeAfter = 0.06
  public static let chromeOut = 0.09
  /// The marks and the close button stay this long after the last touch: as in Google Photos.
  public static let topStays = 2.0
  /// How long the clock waits for a picture or a video that does not come: as long as a photo is up.
  public static let patience = Approved.Memory.photo
}

/// Shares and sizes of memories: the prototype's.
public enum MemoryShape {
  // The lane.
  public static let laneHeight = 226.0
  /// A card, on a phone and where the lane is wider than `wideLane`.
  public static let card = 154.0, wideCard = 190.0, wideLane = 700.0
  public static let cardGap = 10.0, cardTop = 6.0, cardBelow = 22.0, edge = 16.0
  public static let cardCorner = 26.0
  /// How far a photo moves inside its card, from one side of the lane to the other, each way.
  public static let cardDrift = 26.0, cardOver = 28.0
  public static let press = 0.96

  // The viewer.
  /// How much a blurred copy of a photo covers the color beneath it, around the photo. More, and a title on a white photo is hard to read.
  public static let blur = 0.75
  public static let screenCorner = 50.0
  /// A photo drifts until it is this much larger.
  public static let drift = 1.09
  /// Further than this a finger drags, across photos or across memories.
  public static let slop = 12.0
  /// The share of the width, from where reading begins, that goes back.
  public static let back = 0.33
  /// Dragged this share of the way, or this fast in points per second.
  public static let photoAt = 0.22, memoryAt = 0.2, closeAt = 0.14, speed = 500.0
  /// Where there is no photo further on, it follows the finger this much.
  public static let end = 0.3
  /// Pulled this share of the height, it has closed as far as a pull can: this much smaller, and the backdrop this much lighter.
  public static let closeOver = 0.5, closeShrink = 0.14, closeFade = 0.6, closeSideways = 0.6
  /// A memory that is a whole screen away.
  public static let awayShrink = 0.1, awayCorner = 44.0
  /// A card that is out of sight is this share of the screen when its memory opens.
  public static let sourceless = 0.9
  /// Without a card to close into.
  public static let vanishing = 10.0
  /// A photo is nearly the screen's shape within this, and then fills it.
  public static let fills = 0.25
  /// As high as this a photo fills its frame, and the whole of it shows when the frame is the screen.
  public static let cardHeight = 230.0
  /// Between two slides, while a finger moves them: iOS 27's Photos.
  public static let slideGap = 20.0
  /// Between the photos of a collage.
  public static let seam = 2.0
  /// Below them, for the buttons and the writing: those lie on no photo of a collage.
  public static let collageFoot = 80.0
  /// The choices grow out of their button from this size.
  public static let chooserFrom = 0.3
  public static let overshoot = -0.15
}

extension LayerMotion {
  /// A photo that is up moves on slowly, and back when it is up again.
  public static func drift(from: CATransform3D, to: CATransform3D) -> CABasicAnimation {
    let a = CABasicAnimation(keyPath: "transform")
    a.fromValue = from
    a.toValue = to
    a.duration = MemoryTimes.drift
    a.timingFunction = CAMediaTimingFunction(name: .linear)
    return a
  }
}

#if canImport(UIKit)
import UIKit

extension LayerMotion {
  /// What stands over a memory comes after it has begun to grow, and is gone before it shrinks.
  @MainActor public static func chrome(_ isShown: Bool, _ change: @escaping () -> Void) {
    UIView.animate(
      withDuration: isShown ? Motion.quick : MemoryTimes.chromeOut, delay: isShown ? MemoryTimes.chromeAfter : 0,
      options: [.curveEaseOut, .beginFromCurrentState, .allowUserInteraction], animations: change
    )
  }

  /// A short fade, reduced or not.
  @MainActor public static func fade(over seconds: Double = Motion.quick, _ change: @escaping () -> Void, then done: @escaping () -> Void = {}) {
    UIView.animate(
      withDuration: seconds, delay: 0, options: [.curveEaseInOut, .beginFromCurrentState, .allowUserInteraction],
      animations: change, completion: { _ in done() }
    )
  }
}
#endif
