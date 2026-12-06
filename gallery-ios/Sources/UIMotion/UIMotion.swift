import SwiftUI

/// A spring by damping ratio and stiffness. The numbers are the prototype's, which the owner approved on a device (spec 5).
/// Nothing outside this module may name a spring, a duration or a haptic; LintTests holds the sources to it.
public struct SpringToken: Hashable, Sendable {
  public let damping: Double
  public let stiffness: Double

  /// For SwiftUI. Never where a finger can catch the motion: those are stepped (`SpringMotion`).
  public var animation: Animation {
    .interpolatingSpring(mass: 1, stiffness: stiffness, damping: 2 * damping * stiffness.squareRoot())
  }
}

public enum Motion {
  /// A photo between its tile and the screen.
  public static let flight = SpringToken(damping: 0.635, stiffness: 1100)
  /// The next photo of a memory.
  public static let shot = SpringToken(damping: 0.9, stiffness: 900)
  /// The next memory.
  public static let turn = SpringToken(damping: 0.8, stiffness: 560)
  public static let photo = SpringToken(damping: 0.82, stiffness: 380)
  public static let density = SpringToken(damping: 0.86, stiffness: 420)
  public static let recoil = SpringToken(damping: 0.75, stiffness: 420)
  public static let depth = SpringToken(damping: 0.9, stiffness: 260)
  public static let gentle = SpringToken(damping: 0.635, stiffness: 300)
  public static let snappy = SpringToken(damping: 0.69, stiffness: 600)
  public static let bouncy = SpringToken(damping: 0.41, stiffness: 380)
  public static let bloom = SpringToken(damping: 0.6, stiffness: 140)
  /// The folded tab bar opening into two bars again: Android's dock (stiffness 240, damping 21), a small overshoot.
  public static let dock = SpringToken(damping: 0.678, stiffness: 240)
  /// The scrubber's drop: out of the lens and back, behind the finger, the ribbon settling.
  public static let scrubPull = SpringToken(damping: 0.58, stiffness: 260)
  public static let scrubDrag = SpringToken(damping: 0.62, stiffness: 420)
  public static let scrubWake = SpringToken(damping: 0.42, stiffness: 300)

  // Seconds.
  public static let quick = 0.16
  public static let base = 0.24
  public static let slow = 0.4
  public static let pageFade = 0.32
  public static let wave = 0.52
  public static let send = 0.56
  public static let stagger = 0.028
  /// One run of the sync line along the top of the photos.
  public static let sweep = 1.4
  /// One pass of the light across the squares of a page still loading its photos.
  public static let shimmer = 1.6
  /// The logo swirling into its centre at the top of the timeline and the dates coming in after it, or back.
  public static let swirl = 1.1
  /// The logo coming back at the top: sooner, as somebody who goes to the top is looking for it.
  public static let swirlIn = 0.65
}

/// Decides what moves. Reduced: movement ends at once, short fades stay. Tracking a finger is not an animation and stays.
public struct MotionPolicy: Hashable, Sendable {
  public let reduced: Bool
  public init(reduced: Bool) { self.reduced = reduced }

  /// Position, size, rotation, and anything else that travels. Nil is at once.
  public func move(_ spring: SpringToken) -> Animation? { reduced ? nil : spring.animation }

  /// Opacity and color.
  public func fade(_ seconds: Double = Motion.quick) -> Animation {
    reduced ? .linear(duration: min(seconds, Motion.quick)) : .easeInOut(duration: seconds)
  }

  /// Edit mode's jiggle (search spec 6.6): back and forth for as long as it shows; none under Reduce Motion.
  public var jiggle: Animation? {
    reduced ? nil : .easeInOut(duration: Approved.Search.jiggleTime).repeatForever(autoreverses: true)
  }

  public static let full = MotionPolicy(reduced: false)
}

extension EnvironmentValues {
  /// Follows the system's Reduce Motion.
  public var motionPolicy: MotionPolicy { MotionPolicy(reduced: accessibilityReduceMotion) }
}

/// A spring for code that draws itself, stepped once per frame. Keeps its speed when the target changes, so whatever it
/// moves can be caught and turned around.
public struct SpringMotion: Sendable {
  public var token: SpringToken
  public private(set) var value: Double
  public var target: Double
  public var speed: Double = 0

  public init(_ token: SpringToken, at value: Double = 0) {
    self.token = token
    self.value = value
    target = value
  }

  public var isResting: Bool { value == target && speed == 0 }

  public mutating func snap(to place: Double) {
    value = place
    target = place
    speed = 0
  }

  /// A finger puts it somewhere; the speed is the finger's.
  public mutating func hold(at place: Double, speed: Double = 0) {
    value = place
    target = place
    self.speed = speed
  }

  /// True while still moving. A long frame is cut to 64 ms, so a stall does not throw it across the screen.
  public mutating func step(_ seconds: Double, reduced: Bool = false) -> Bool {
    if isResting { return false }
    if reduced {
      snap(to: target)
      return false
    }
    var left = min(max(seconds, 0), 0.064)
    let friction = 2 * token.damping * token.stiffness.squareRoot()
    while left > 0 {
      let h = min(left, 0.002)
      speed += (-token.stiffness * (value - target) - friction * speed) * h
      value += speed * h
      left -= h
    }
    if abs(value - target) < 0.0008 && abs(speed) < 0.01 { snap(to: target) }
    return true
  }
}

/// The effects of Android spec 6.5. Obeys the system and the app's own switch.
public enum Haptic: CaseIterable, Sendable {
  case tick, fastTick, dragStart, end, longPress, threshold, toggle, confirm, reject
}

#if canImport(UIKit)
import UIKit

extension SpringToken {
  /// For UIKit views that nothing can catch.
  @MainActor
  public func animator() -> UIViewPropertyAnimator {
    let t = UISpringTimingParameters(
      mass: 1, stiffness: stiffness, damping: 2 * damping * stiffness.squareRoot(), initialVelocity: .zero)
    return UIViewPropertyAnimator(duration: 0, timingParameters: t)
  }
}

@MainActor
public final class Haptics {
  public static let shared = Haptics()
  /// The app's switch, on by default.
  public var isOn = true
  /// For tests: told of every effect that was asked for and is on.
  @_spi(Bench) public var heard: (Haptic) -> Void = { _ in }

  private let light = UIImpactFeedbackGenerator(style: .light)
  private let soft = UIImpactFeedbackGenerator(style: .soft)
  private let medium = UIImpactFeedbackGenerator(style: .medium)
  private let selection = UISelectionFeedbackGenerator()
  private let note = UINotificationFeedbackGenerator()

  public func play(_ haptic: Haptic) {
    guard isOn else { return }
    heard(haptic)
    switch haptic {
    case .tick: light.impactOccurred()
    case .fastTick: selection.selectionChanged()
    case .dragStart: medium.impactOccurred(intensity: 0.7)
    case .end: soft.impactOccurred()
    case .longPress: medium.impactOccurred()
    case .threshold: soft.impactOccurred(intensity: 0.8)
    case .toggle: light.impactOccurred(intensity: 0.8)
    case .confirm: note.notificationOccurred(.success)
    case .reject: note.notificationOccurred(.error)
    }
  }
}
#endif
