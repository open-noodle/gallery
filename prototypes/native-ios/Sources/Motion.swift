import SwiftUI
import UIKit

/// Damping ratio and stiffness, the same numbers as the Android spec (section 6.2). Nothing else may name a spring.
struct Tok {
  let damping: Double, stiffness: Double
  var anim: Animation { .interpolatingSpring(mass: 1, stiffness: stiffness, damping: 2 * damping * stiffness.squareRoot()) }
}

enum Motion {
  /// A photo between its tile and the screen (D9). Today's app runs its gentle spring squeezed into 300 ms: there in 82 ms, 7.6% over.
  static var flight: Tok { [Tok(damping: 0.635, stiffness: 1100), Tok(damping: 0.64, stiffness: 700), Tok(damping: 0.82, stiffness: 380)][Proto.shared.landing.clamped(0, 2)] }
  static let shot = Tok(damping: 0.9, stiffness: 900) // the next photo of a memory; today's app takes 220 ms
  static let turn = Tok(damping: 0.8, stiffness: 560) // the next memory; today's app takes 300 ms
  static let photo = Tok(damping: 0.82, stiffness: 380)
  static let density = Tok(damping: 0.86, stiffness: 420)
  static let recoil = Tok(damping: 0.75, stiffness: 420)
  static let depth = Tok(damping: 0.9, stiffness: 260)
  static let gentle = Tok(damping: 0.635, stiffness: 300)
  static let snappy = Tok(damping: 0.69, stiffness: 600)
  static let bouncy = Tok(damping: 0.41, stiffness: 380)
  static let bloom = Tok(damping: 0.6, stiffness: 140)
  static let quick = 0.16, base = 0.24, slow = 0.4, pageFade = 0.32, wave = 0.52, send = 0.56, stagger = 0.028
}

/// Movement ends at once when reduced, short fades stay (D12). Finger tracking always stays.
enum Policy {
  static var reduced: Bool { Proto.shared.reduced || UIAccessibility.isReduceMotionEnabled }
  static func move(_ t: Tok) -> Animation? { reduced ? nil : t.anim }
  static func fade(_ s: Double = Motion.quick) -> Animation? {
    reduced ? (Proto.shared.reducedKeepsFades ? .linear(duration: Motion.quick) : nil) : .easeInOut(duration: s)
  }
}

/// A spring for code that draws itself, stepped once per frame. Keeps its speed when the target changes.
struct Spring1 {
  var tok: Tok
  var value: Double = 0, target: Double = 0, speed: Double = 0

  init(_ t: Tok, _ v: Double = 0) {
    tok = t
    value = v
    target = v
  }

  mutating func snap(_ v: Double) {
    value = v
    target = v
    speed = 0
  }

  /// True while still moving.
  mutating func step(_ dt: Double) -> Bool {
    if value == target && speed == 0 { return false }
    if Policy.reduced {
      snap(target)
      return false
    }
    var left = min(dt, 0.064)
    let c = 2 * tok.damping * tok.stiffness.squareRoot()
    while left > 0 {
      let h = min(left, 0.002)
      speed += (-tok.stiffness * (value - target) - c * speed) * h
      value += speed * h
      left -= h
    }
    if abs(value - target) < 0.0008 && abs(speed) < 0.01 { snap(target) }
    return true
  }
}

enum Haptics {
  private static let light = UIImpactFeedbackGenerator(style: .light)
  private static let soft = UIImpactFeedbackGenerator(style: .soft)
  private static let medium = UIImpactFeedbackGenerator(style: .medium)
  private static let select = UISelectionFeedbackGenerator()
  private static let note = UINotificationFeedbackGenerator()
  private static var on: Bool { Proto.shared.haptics }

  static func tick() { if on { light.impactOccurred() } }
  static func fastTick() { if on { select.selectionChanged() } }
  static func dragStart() { if on { medium.impactOccurred(intensity: 0.7) } }
  static func end() { if on { soft.impactOccurred() } }
  static func longPress() { if on { medium.impactOccurred() } }
  static func threshold() { if on { soft.impactOccurred(intensity: 0.8) } }
  static func toggle() { if on { light.impactOccurred(intensity: 0.8) } }
  static func confirm() { if on { note.notificationOccurred(.success) } }
  static func reject() { if on { note.notificationOccurred(.error) } }
}
