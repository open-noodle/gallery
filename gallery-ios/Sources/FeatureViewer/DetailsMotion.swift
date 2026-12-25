import CoreModel
import Foundation
import UIMotion

/// How far the page in front is scrolled, in points: 0 the picture alone. The picture is drawn that much further up, and the list of
/// its details, which lies over the whole page, is scrolled as far: this one number places both. What moves it is a finger, the
/// list itself, or this: a spring to one of its stops, or on like any list when a finger on the picture threw it past them.
struct DetailsMotion {
  private(set) var shape: DetailsPage
  private(set) var at = 0.0
  /// The details of every picture one swipes to: all of them are open, or none is. Known as soon as a page is let go.
  private(set) var isOpen = false
  /// How far beyond their stop pages were left, while the details are open.
  private var places: [RowKey: Double] = [:]
  private var spring: SpringMotion?
  /// Points a second.
  private var running: Double?

  /// `UIScrollView.DecelerationRate.normal`, what is left of a speed after a millisecond, as a list runs out.
  static let rate = 0.998
  /// How far a speed of 1 a second still goes.
  static let reach = rate / (1 - rate) / 1000

  init(_ shape: DetailsPage) { self.shape = shape }

  /// 0 the picture alone, 1 at the stop or further.
  var openness: Double { min(1, max(0, at / shape.stop)) }
  /// It goes by itself, and `step` says where.
  var isMoving: Bool { spring != nil || running != nil }
  /// Something of the details is seen.
  var isUp: Bool { at > 0 || isOpen }

  /// A finger is on it: it stands still.
  mutating func hold() {
    spring = nil
    running = nil
  }

  /// The finger on the picture is here now, or the list scrolled itself here.
  mutating func move(to y: Double) {
    hold()
    at = max(0, y)
  }

  /// Let go with `speed`, above 0 further into the details. True where it goes to a stop, which the spring does; false where it goes on
  /// like any list: the list by itself, a finger's on the picture with `run`.
  mutating func letGo(_ speed: Double) -> Bool {
    hold()
    guard let to = shape.rest(at: at, speed: speed, end: at + speed * Self.reach) else {
      open(true)
      return false
    }
    go(to: to, speed)
    return true
  }

  mutating func run(_ speed: Double) { running = speed }

  /// A button, Back, or a touch that was taken away.
  mutating func go(open on: Bool) { go(to: on ? shape.stop : 0, 0) }

  /// To another place in the open details, such as one where a field is above the keyboard.
  mutating func show(_ y: Double) {
    if isOpen { go(to: max(y, shape.stop), 0) }
  }

  private mutating func go(to y: Double, _ speed: Double) {
    open(y > 0)
    running = nil
    // In parts of the way to the stop, so that it is there within a fraction of a point.
    var s = SpringMotion(Motion.photo, at: at / shape.stop)
    s.speed = speed / shape.stop
    s.target = y / shape.stop
    spring = s
  }

  private mutating func open(_ on: Bool) {
    isOpen = on
    if !on { places = [:] }
  }

  /// One frame of what it does by itself, no further than `most`. True while it still moves.
  mutating func step(_ seconds: Double, most: Double, reduced: Bool = false) -> Bool {
    if var s = spring {
      let more = s.step(seconds, reduced: reduced)
      // Swung past the picture it would pull it down.
      at = max(0, s.value * shape.stop)
      spring = more && !s.isResting ? s : nil
      return spring != nil
    }
    guard let speed = running else { return false }
    let left = speed * pow(Self.rate, seconds * 1000), to = at + (speed - left) * Self.reach
    at = min(max(to, shape.stop), max(most, shape.stop))
    running = abs(left) > 10 && at == to ? left : nil
    return running != nil
  }

  /// The window or the picture's shape is another: it stays as far into its details as it was. On its way it goes on, to where they are
  /// now; under a finger that has not opened them it stays with the finger.
  mutating func fits(_ new: DetailsPage) {
    guard new != shape else { return }
    let old = shape
    shape = new
    if let s = spring {
      var t = SpringMotion(Motion.photo, at: at / new.stop)
      t.speed = s.speed * old.stop / new.stop
      // To its stop, or as far beyond it as a field was.
      t.target = isOpen ? 1 + max(0, s.target - 1) * old.stop / new.stop : 0
      spring = t
    } else if isOpen, old.isOpen(at) {
      at = new.stop + max(0, at - old.stop)
    }
  }

  /// Where the page of `key` stands: at its stop, or where it was left.
  func place(of key: RowKey, _ shape: DetailsPage) -> Double { isOpen ? shape.stop + (places[key] ?? 0) : 0 }

  /// Another page comes to the front.
  mutating func turn(from old: RowKey, to key: RowKey, _ new: DetailsPage) {
    if isOpen { places[old] = max(0, at - shape.stop) }
    hold()
    shape = new
    at = place(of: key, new)
  }
}
