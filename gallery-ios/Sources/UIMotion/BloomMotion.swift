import SwiftUI

/// The sign-in intro, "Bloom": the owner's web prototype of 2026-12-03, as the Android app has it
/// (`specs/2026-12-03-android-sign-in-intro-design.md`, `feature/connect/Bloom.kt`). Seconds from the page appearing. Everything
/// is a function of that one clock, so a frame of it can be drawn, and tested, at any time.
public enum BloomMotion {
  public static let petalsAt = 0.15
  public static let petalStagger = 0.09
  public static let petalTakes = 1.5
  public static let turnTakes = 2.1
  public static let ringAt = 1.4
  public static let ringTakes = 1.6
  public static let lightAt = 1.5
  public static let lightStagger = 0.08
  public static let lightTakes = 2.6
  public static let riseAt = 2.3
  public static let riseTakes = 1.2
  public static let nameAt = 2.9
  /// The letters arrive over at most this, 55 ms apart for a short name.
  public static let lettersSpread = 0.715
  public static let letterStagger = 0.055
  public static let letterTakes = 1.0
  /// The form rises at once, not after the logo: it answers a touch from the first moment (the prototype had it at 3.3 s and
  /// left Next out of reach for four seconds).
  public static let formAt = 0.15
  public static let formStagger = 0.11
  public static let formTakes = 0.9
  public static let versionAt = 0.65
  public static let spinAt = 3.6
  /// One turn of the small logo, for as long as the page is open.
  public static let spinTakes = 60.0
  public static let driftAt = 4.1
  /// A colour's drift one way: this, and 1.7 s more for each following colour.
  public static let driftTakes = 14.0
  public static let driftStep = 1.7
  /// The main button's sheen: it crosses in the first part of every period.
  public static let sheenAt = 3.6
  public static let sheenPeriod = 5.0
  public static let sheenCrossing = 0.18
  /// A page shown again after a session ended starts here: the logo is in place, the name and the form arrive.
  public static let shortAt = 2.7
  public static let end = 4.7
  /// The pace of the clock once the intro is over and only the drift, the turning and the sheen move.
  public static let ambientFrame = 1.0 / 30

  /// Arrivals: an expo-out, `cubic-bezier(.16,1,.3,1)`.
  public static let arrive = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.16, y: 1), endControlPoint: UnitPoint(x: 0.3, y: 1))
  /// The rise: `cubic-bezier(.65,0,.35,1)`.
  public static let rise = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.65, y: 0), endControlPoint: UnitPoint(x: 0.35, y: 1))
  /// The ring: `cubic-bezier(.22,.61,.36,1)`.
  public static let soft = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.22, y: 0.61), endControlPoint: UnitPoint(x: 0.36, y: 1))
  /// The drift there and back: CSS `ease-in-out`.
  public static let sway = UnitCurve.bezier(startControlPoint: UnitPoint(x: 0.42, y: 0), endControlPoint: UnitPoint(x: 0.58, y: 1))

  /// 0 to 1 over `takes` from `from`, on `curve`.
  public static func progress(_ t: Double, from: Double, takes: Double, _ curve: UnitCurve = arrive) -> Double {
    curve.value(at: min(max((t - from) / takes, 0), 1))
  }

  /// Where the `index`th petal is on its way in.
  public static func petal(_ index: Int, at t: Double) -> Double { progress(t, from: petalsAt + Double(index) * petalStagger, takes: petalTakes) }

  /// The whole logo's turn to rest, 0 to 1.
  public static func turn(at t: Double) -> Double { progress(t, from: petalsAt, takes: turnTakes) }

  /// The logo's rise to its place above the name, 0 to 1.
  public static func rising(at t: Double) -> Double { progress(t, from: riseAt, takes: riseTakes, rise) }

  /// The small logo's own slow turn, in degrees; none under reduced motion.
  public static func spin(at t: Double, reduced: Bool) -> Double {
    guard !reduced, t > spinAt else { return 0 }
    let turns = (t - spinAt) / spinTakes
    return 360 * (turns - turns.rounded(.down))
  }

  /// The `index`th letter of `count`.
  public static func letter(_ index: Int, of count: Int, at t: Double) -> Double {
    let stagger = min(letterStagger, lettersSpread / Double(max(count - 1, 1)))
    return progress(t, from: nameAt + Double(index) * stagger, takes: letterTakes)
  }

  /// The `index`th part of the form rising into place.
  public static func form(_ index: Int, at t: Double) -> Double { progress(t, from: formAt + Double(index) * formStagger, takes: formTakes) }

  /// The version's faint line, linear.
  public static func version(at t: Double) -> Double { min(max((t - versionAt) / formTakes, 0), 1) }

  /// The ring's opacity, size and turn: up to 55% at 40% of its time, then out, growing from 30% to 160%.
  public static func ring(at t: Double) -> (opacity: Double, scale: Double, degrees: Double)? {
    guard t > ringAt, t < ringAt + ringTakes else { return nil }
    let p = progress(t, from: ringAt, takes: ringTakes, soft)
    if p < 0.4 { return (0.55 * p / 0.4, 0.3 + 0.7 * p / 0.4, 180 * p) }
    let q = (p - 0.4) / 0.6
    return (0.55 * (1 - q), 1 + 0.6 * q, 180 * p)
  }

  /// The `index`th colour of five: how far it has come out (0 to 1), and where it is, in points from where the colours gather.
  public static func light(_ index: Int, at t: Double, ambient: Double, reduced: Bool) -> (progress: Double, x: Double, y: Double) {
    let p = progress(t, from: lightAt + Double(index) * lightStagger, takes: lightTakes)
    let a = Double(index) / 5 * 2 * .pi
    let from = (cos(a) * 40, sin(a) * 40)
    let rest = (cos(a) * 150, sin(a) * 230)
    let far = (cos(a + 1.4) * 170, sin(a + 1.4) * 250)
    var x = from.0 + (rest.0 - from.0) * p
    var y = from.1 + (rest.1 - from.1) * p
    if p >= 1, !reduced {
      let drift = max(ambient - driftAt - Double(index) * lightStagger, 0) / (driftTakes + driftStep * Double(index))
      let swing = drift - (drift / 2).rounded(.down) * 2
      let way = sway.value(at: swing > 1 ? 2 - swing : swing)
      x += (far.0 - x) * way
      y += (far.1 - y) * way
    }
    return (p, x, y)
  }

  /// Where the sheen is across the button, -1.2 to 1.2 widths, or nil between crossings.
  public static func sheen(at t: Double) -> Double? {
    guard t >= sheenAt else { return nil }
    let into = (t - sheenAt).truncatingRemainder(dividingBy: sheenPeriod) / sheenPeriod
    guard into < sheenCrossing else { return nil }
    return -1.2 + 2.4 * into / sheenCrossing
  }
}
