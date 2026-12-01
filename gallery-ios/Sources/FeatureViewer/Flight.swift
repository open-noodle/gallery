import CoreGraphics
import Foundation
import UIMotion

/// Where the photo is between its tile and the screen: six springs that a finger can take at any moment. No views, so its
/// clock can be stopped (Android 6.10).
public struct Flight: Sendable {
  public enum Phase: Hashable, Sendable {
    /// In the pager, or not there yet.
    case resting
    case opening
    /// On its way home.
    case closing
    /// Under a finger.
    case held
  }

  public enum Arrival: Sendable { case open, home }

  public private(set) var phase = Phase.resting
  private var x = SpringMotion(Motion.flight), y = SpringMotion(Motion.flight)
  private var width = SpringMotion(Motion.flight), height = SpringMotion(Motion.flight)
  private var round = SpringMotion(Motion.flight), dim = SpringMotion(Motion.flight)
  private var grabbed = CGRect.zero
  private var grabbedCorner = 0.0, grabbedDark = 1.0

  public init() {}

  public var isFlying: Bool { phase == .opening || phase == .closing }
  public var isMoving: Bool { phase != .resting }
  public var center: CGPoint { CGPoint(x: x.value, y: y.value) }
  public var size: CGSize { CGSize(width: max(4, width.value), height: max(4, height.value)) }
  public var rect: CGRect {
    CGRect(x: x.value - size.width / 2, y: y.value - size.height / 2, width: size.width, height: size.height)
  }

  public var corner: CGFloat { CGFloat(max(0, min(round.value, Double(min(size.width, size.height)) / 2))) }
  public var dark: Double { min(max(dim.value, 0), 1) }
  /// Points per second.
  public var velocity: CGVector { CGVector(dx: x.speed, dy: y.speed) }
  public var growth: Double { width.speed }
  public var target: CGRect {
    CGRect(x: x.target - width.target / 2, y: y.target - height.target / 2, width: width.target, height: height.target)
  }

  private mutating func each(_ change: (inout SpringMotion) -> Void) {
    change(&x)
    change(&y)
    change(&width)
    change(&height)
    change(&round)
    change(&dim)
  }

  /// At rest somewhere.
  public mutating func put(_ r: CGRect, corner: Double = 0, dark: Double) {
    x.snap(to: r.midX)
    y.snap(to: r.midY)
    width.snap(to: r.width)
    height.snap(to: r.height)
    round.snap(to: corner)
    dim.snap(to: dark)
  }

  private mutating func aim(_ r: CGRect, _ corner: Double, _ dark: Double) {
    x.target = r.midX
    y.target = r.midY
    width.target = r.width
    height.target = r.height
    round.target = corner
    dim.target = dark
  }

  /// To the whole screen. Place and speed stay what they are.
  public mutating func open(to full: CGRect) {
    each { $0.token = Motion.flight }
    aim(full, 0, 1)
    phase = .opening
  }

  /// Home, into the tile. A throw goes on while the tile pulls the photo in; without one the speed stays what it is.
  public mutating func close(to cell: CGRect, corner: Double, thrown: CGVector? = nil) {
    let way = [abs(x.value - cell.midX), abs(y.value - cell.midY), abs(width.value - cell.width), abs(height.value - cell.height)]
    let token = Motion.flight.landing(in: Double(min(cell.width, cell.height)), after: way.max() ?? 0)
    each { $0.token = token }
    aim(cell, corner, 0)
    if let thrown {
      x.speed = thrown.dx
      y.speed = thrown.dy
    }
    phase = .closing
  }

  /// The target moved: the list changed, the grid scrolled, the screen turned.
  public mutating func retarget(_ r: CGRect) {
    guard isFlying else { return }
    aim(r, round.target, dim.target)
  }

  /// A finger takes it where it is.
  public mutating func hold() {
    each { $0.hold(at: $0.value) }
    grabbed = rect
    grabbedCorner = round.value
    grabbedDark = dark
    phase = .held
  }

  /// Pulled by a finger that has moved `t` since it took it; `pull` from 0 to 1 is how far towards closing.
  public mutating func pull(by t: CGPoint, _ pull: Double) {
    let k = 1 - ViewerShape.pullShrink * pull
    x.hold(at: grabbed.midX + t.x)
    y.hold(at: grabbed.midY + t.y)
    width.hold(at: grabbed.width * k)
    height.hold(at: grabbed.height * k)
    round.hold(at: max(grabbedCorner, ViewerShape.pullCorner * min(1, pull * 3)))
    dim.hold(at: grabbedDark * (1 - pull * ViewerShape.pullFade))
  }

  /// How far down of `height` is how far towards closing.
  public static func pulled(_ y: Double, of height: Double) -> Double {
    min(max(y / (max(height, 1) * ViewerShape.pullOver), 0), 1)
  }

  /// Let go without closing: back to the whole screen with the finger's speed.
  public mutating func release(to full: CGRect, thrown: CGVector) {
    for path in [\Flight.x, \Flight.y, \Flight.width, \Flight.height] { self[keyPath: path].token = Motion.recoil }
    round.token = Motion.flight
    dim.token = Motion.flight
    aim(full, 0, 1)
    x.speed = thrown.dx
    y.speed = thrown.dy
    phase = .opening
  }

  /// The screen got another size in between: the same place on it, at the same speed.
  public mutating func turn(from old: CGSize, to new: CGSize) {
    guard isMoving, old.width > 0, old.height > 0 else { return }
    func move(_ s: inout SpringMotion, _ k: Double) {
      let speed = s.speed, target = s.target
      s.hold(at: s.value * k, speed: speed)
      s.target = target
    }
    move(&x, new.width / old.width)
    move(&y, new.height / old.height)
    grabbed = CGRect(
      x: grabbed.midX * new.width / old.width - grabbed.width / 2, y: grabbed.midY * new.height / old.height - grabbed.height / 2,
      width: grabbed.width, height: grabbed.height)
  }

  /// It is not a flight any more.
  public mutating func rest() { phase = .resting }

  /// Tells when it has arrived.
  public mutating func step(_ seconds: Double) -> Arrival? {
    guard isFlying else { return nil }
    // Every spring steps, so the order must not short-circuit.
    let a = x.step(seconds), b = y.step(seconds), c = width.step(seconds), d = height.step(seconds)
    let e = round.step(seconds), f = dim.step(seconds)
    if (a || b || c || d || e || f) && !isNear { return nil }
    let to = target
    let arrival: Arrival = phase == .closing ? .home : .open
    put(to, corner: round.target, dark: dim.target)
    phase = .resting
    return arrival
  }

  private var isNear: Bool {
    func off(_ s: SpringMotion) -> Double { abs(s.value - s.target) }
    return off(x) < 0.6 && off(y) < 0.6 && off(width) < 0.8 && off(height) < 0.8
      && abs(x.speed) + abs(y.speed) + abs(width.speed) + abs(height.speed) < 40
  }

  /// Where a whole photo sits in a box.
  public static func fit(_ ratio: Double, _ box: CGRect) -> CGRect {
    guard box.width > 0, box.height > 0 else { return box }
    let ratio = ratio.isFinite && ratio > 0 ? ratio : 1
    let w = ratio > box.width / box.height ? box.width : box.height * ratio, h = w / ratio
    return CGRect(x: box.midX - w / 2, y: box.midY - h / 2, width: w, height: h)
  }
}
