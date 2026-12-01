import CoreGraphics
import Foundation
import Testing
import UIMotion
@testable import FeatureViewer

/// The photo between its tile and the screen, on a clock that stands still between steps (Android 6.10, spec 5 and 6).
struct FlightTests {
  static let screen = CGRect(x: 0, y: 0, width: 400, height: 800)
  static let full = CGRect(x: 0, y: 250, width: 400, height: 300)
  static let cell = CGRect(x: 20, y: 600, width: 130, height: 130)
  static let frame = 1.0 / 120

  static func opening() -> Flight {
    var f = Flight()
    f.put(cell, corner: 8, dark: 0)
    f.open(to: full)
    return f
  }

  /// Runs it to its end. Frames, and what each of them saw.
  @discardableResult
  static func run(_ f: inout Flight, most: Int = 400, each: (Flight) -> Void = { _ in }) -> (frames: Int, Flight.Arrival?) {
    for n in 1...most {
      let arrival = f.step(frame)
      each(f)
      if let arrival { return (n, arrival) }
    }
    return (most, nil)
  }

  private func close(_ a: CGRect, _ b: CGRect, _ d: Double = 0.01) -> Bool {
    abs(a.midX - b.midX) < d && abs(a.midY - b.midY) < d && abs(a.width - b.width) < d && abs(a.height - b.height) < d
  }

  @Test func itStartsInItsTileAndEndsOnTheWholeScreen() {
    var f = Self.opening()
    #expect(close(f.rect, Self.cell) && f.corner == 8 && f.dark == 0 && f.phase == .opening)
    let (frames, arrival) = Self.run(&f)
    #expect(arrival == .open && close(f.rect, Self.full) && f.corner == 0 && f.dark == 1 && f.phase == .resting)
    #expect((20...90).contains(frames), "\(frames) frames")
  }

  /// The approved feel: a spring of 1100 and 0.635, there in under a tenth of a second and over by 7.5%.
  @Test func inTheMiddleItIsEnergetic() {
    var f = Self.opening()
    for _ in 0..<12 { _ = f.step(Self.frame) }
    #expect(f.rect.width > 360, "there in a tenth of a second")
    var widest = 0.0
    Self.run(&f) { widest = max(widest, $0.rect.width) }
    #expect((415...425).contains(widest), "over by 7.5% of 270, \(widest)")
  }

  @Test func theOvershootIsTheSprings() {
    #expect(abs(Motion.flight.overshoot - 0.0755) < 0.001)
    #expect(Motion.flight.landing(in: 0, after: 1e9).overshoot < 0.001, "a tile without a side")
  }

  // MARK: landing

  @Test func aLargeTileIsReachedAsEver() {
    #expect(Motion.flight.landing(in: 130, after: 400) == Motion.flight)
    #expect(Motion.flight.landing(in: 130, after: 0) == Motion.flight)
  }

  @Test(arguments: [22.0, 36, 60, 100])
  func itIsKeptFromGoingFarPastATinyTile(_ side: Double) {
    let cell = CGRect(x: 10, y: 700, width: side, height: side)
    var f = Flight()
    f.put(Self.full, dark: 1)
    f.close(to: cell, corner: 2)
    var past = 0.0, smallest = 999.0
    let (frames, arrival) = Self.run(&f) {
      past = max(past, abs(min(0, $0.center.x - cell.midX)), max(0, $0.center.y - cell.midY))
      smallest = min(smallest, $0.rect.width)
    }
    #expect(arrival == .home && close(f.rect, cell) && f.dark == 0)
    #expect(past <= side * 0.27, "\(past) of \(side)")
    #expect(smallest >= side * 0.7, "\(smallest) of \(side)")
    #expect(frames < 90)
  }

  @Test func withoutTheRuleATinyTileWouldBeOvershot() {
    let past = Motion.flight.overshoot * 400
    #expect(past > 22, "more than the tile")
    #expect(Motion.flight.landing(in: 22, after: 400).overshoot * 400 < 5.6)
    #expect(Motion.flight.landing(in: 22, after: 400).stiffness == Motion.flight.stiffness)
  }

  // MARK: interruptions

  @Test func turnedAroundItKeepsPlaceAndSpeed() {
    var f = Self.opening()
    for _ in 0..<6 { _ = f.step(Self.frame) }
    let rect = f.rect, v = f.velocity, g = f.growth
    #expect(abs(v.dy) > 100 && g > 100)
    f.close(to: Self.cell, corner: 8)
    #expect(close(f.rect, rect) && f.velocity == v && f.growth == g, "nothing jumps")
    #expect(Self.run(&f).1 == .home && close(f.rect, Self.cell))
  }

  @Test func aFingerTakesItWhereItIsAndTheFingersSpeedTakesOver() {
    var f = Self.opening()
    for _ in 0..<6 { _ = f.step(Self.frame) }
    let rect = f.rect, dark = f.dark
    f.hold()
    #expect(close(f.rect, rect) && f.dark == dark && f.velocity == .zero && f.phase == .held)
    #expect(f.step(Self.frame) == nil && close(f.rect, rect), "it stays in the hand")
    let corner = f.corner
    f.pull(by: CGPoint(x: 10, y: 20), 0)
    #expect(f.dark == dark && f.corner == corner && dark < 1 && corner > 0, "nor does the backdrop jump")
    #expect(abs(f.rect.midX - rect.midX - 10) < 0.01 && abs(f.rect.midY - rect.midY - 20) < 0.01 && abs(f.rect.width - rect.width) < 0.01)
    f.release(to: Self.full, thrown: CGVector(dx: 50, dy: -60))
    #expect(f.velocity == CGVector(dx: 50, dy: -60) && f.phase == .opening)
    #expect(Self.run(&f).1 == .open && close(f.rect, Self.full) && f.dark == 1)
  }

  @Test func caughtOnTheWayHomeItComesBack() {
    var f = Flight()
    f.put(Self.full, dark: 1)
    f.close(to: Self.cell, corner: 8)
    for _ in 0..<5 { _ = f.step(Self.frame) }
    f.hold()
    f.release(to: Self.full, thrown: .zero)
    #expect(Self.run(&f).1 == .open && close(f.rect, Self.full) && f.corner == 0)
  }

  @Test func theThrowGoesOnWhileTheTilePullsItHome() {
    let cell = CGRect(x: 100, y: 100, width: 130, height: 130)
    func flown(_ thrown: CGVector?) -> Flight {
      var f = Flight()
      f.put(Self.full, dark: 1)
      f.hold()
      f.pull(by: CGPoint(x: 0, y: 100), 0.25)
      f.close(to: cell, corner: 8, thrown: thrown)
      _ = f.step(Self.frame)
      return f
    }
    let still = flown(nil)
    var thrown = flown(CGVector(dx: 300, dy: 3000))
    #expect(thrown.center.y > still.center.y + 10 && thrown.center.x > still.center.x + 1)
    #expect(Self.run(&thrown).1 == .home && close(thrown.rect, cell))
  }

  @Test func pulledDownHalfTheHeightItIsSmallerAndTheBackdropLighter() {
    var f = Flight()
    f.put(Self.full, dark: 1)
    f.hold()
    let pull = Flight.pulled(200, of: 800)
    #expect(pull == 0.5)
    f.pull(by: CGPoint(x: 0, y: 200), pull)
    #expect(abs(f.rect.width - 400 * (1 - 0.32 * 0.5)) < 0.01 && abs(f.dark - (1 - 0.85 * 0.5)) < 0.001 && f.corner == 14)
    #expect(Flight.pulled(-50, of: 800) == 0 && Flight.pulled(9999, of: 800) == 1 && Flight.pulled(1, of: 0) == 1)
  }

  // MARK: what changes meanwhile

  @Test func itsTileMovesAndItFollows() {
    var f = Flight()
    f.put(Self.full, dark: 1)
    f.close(to: Self.cell, corner: 8)
    for _ in 0..<5 { _ = f.step(Self.frame) }
    let rect = f.rect, v = f.velocity
    let moved = Self.cell.offsetBy(dx: 0, dy: -300)
    f.retarget(moved)
    #expect(close(f.rect, rect) && f.velocity == v)
    #expect(Self.run(&f).1 == .home && close(f.rect, moved))
  }

  @Test func theScreenTurnsAndItGoesOnFromTheSamePlaceOfIt() {
    var f = Self.opening()
    for _ in 0..<4 { _ = f.step(Self.frame) }
    let c = f.center, v = f.velocity, w = f.rect.width
    f.turn(from: CGSize(width: 400, height: 800), to: CGSize(width: 800, height: 400))
    #expect(abs(f.center.x - c.x * 2) < 0.01 && abs(f.center.y - c.y / 2) < 0.01 && f.velocity == v && f.rect.width == w)
    let wide = CGRect(x: 133, y: 0, width: 533, height: 400)
    f.retarget(wide)
    #expect(Self.run(&f).1 == .open && close(f.rect, wide))
  }

  @Test func atRestNothingMovesIt() {
    var f = Flight()
    f.put(Self.full, dark: 1)
    f.retarget(Self.cell)
    f.turn(from: CGSize(width: 400, height: 800), to: CGSize(width: 800, height: 400))
    #expect(f.step(1) == nil && close(f.rect, Self.full))
  }

  @Test func aLongFrameDoesNotThrowItOffTheScreen() {
    var f = Self.opening()
    _ = f.step(5)
    #expect(f.rect.width < 500 && f.rect.midY > 0 && f.rect.midY < 800)
  }

  @Test func itNeverLosesItsBodyOrItsCornersGrowPastIt() {
    var f = Flight()
    f.put(Self.full, dark: 1)
    f.close(to: CGRect(x: 0, y: 0, width: 8, height: 8), corner: 40)
    Self.run(&f) {
      #expect($0.rect.width >= 4 && $0.rect.height >= 4 && $0.corner <= min($0.rect.width, $0.rect.height) / 2 && $0.dark >= 0)
    }
  }

  @Test func aPhotoFitsItsBox() {
    let b = CGRect(x: 0, y: 0, width: 400, height: 800)
    #expect(Flight.fit(2, b) == CGRect(x: 0, y: 300, width: 400, height: 200))
    #expect(Flight.fit(0.25, b) == CGRect(x: 100, y: 0, width: 200, height: 800))
    #expect(Flight.fit(.nan, b) == Flight.fit(1, b) && Flight.fit(0, b) == Flight.fit(1, b) && Flight.fit(1, .zero) == .zero)
  }
}
