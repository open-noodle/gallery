import Testing
@testable import UIMotion

struct MotionTests {
  /// The owner approved these on a device. A change here is a change of feel and goes to the owner.
  @Test func tokensAreThePrototypes() {
    let pinned: [(SpringToken, Double, Double)] = [
      (Motion.flight, 0.635, 1100), (Motion.shot, 0.9, 900), (Motion.turn, 0.8, 560), (Motion.photo, 0.82, 380),
      (Motion.density, 0.86, 420), (Motion.recoil, 0.75, 420), (Motion.depth, 0.9, 260), (Motion.gentle, 0.635, 300),
      (Motion.snappy, 0.69, 600), (Motion.bouncy, 0.41, 380), (Motion.bloom, 0.6, 140),
      (Motion.scrubPull, 0.58, 260), (Motion.scrubDrag, 0.62, 420), (Motion.scrubWake, 0.42, 300),
    ]
    for (token, damping, stiffness) in pinned { #expect(token.damping == damping && token.stiffness == stiffness) }
    #expect([Motion.quick, Motion.base, Motion.slow, Motion.pageFade, Motion.wave, Motion.send, Motion.stagger] == [0.16, 0.24, 0.4, 0.32, 0.52, 0.56, 0.028])
  }

  private func run(_ s: inout SpringMotion, _ seconds: Double, frame: Double = 1.0 / 120) -> [Double] {
    var out: [Double] = []
    for _ in 0..<Int((seconds / frame).rounded()) {
      _ = s.step(frame)
      out.append(s.value)
    }
    return out
  }

  @Test func aPhotoFliesAsEnergeticallyAsApproved() throws {
    var s = SpringMotion(Motion.flight)
    s.target = 1
    let path = run(&s, 0.6)
    let first = try #require(path.firstIndex { $0 >= 1 })
    #expect((0.080...0.100).contains(Double(first + 1) / 120))
    let peak = try #require(path.max())
    #expect((1.06...1.09).contains(peak))
    #expect(s.isResting)
  }

  @Test func turningAroundKeepsPlaceAndSpeed() {
    var s = SpringMotion(Motion.photo)
    s.target = 1
    _ = run(&s, 0.06)
    let place = s.value, speed = s.speed
    #expect(place > 0.05 && speed > 0)
    s.target = 0
    #expect(s.value == place && s.speed == speed)
    _ = s.step(1.0 / 120)
    #expect(s.value > place, "it carries on before it turns")
    _ = run(&s, 1)
    #expect(s.isResting && s.value == 0)
  }

  @Test func theFrameRateDoesNotChangeWhereItGoes() {
    var a = SpringMotion(Motion.flight), b = SpringMotion(Motion.flight)
    a.target = 1
    b.target = 1
    let fast = run(&a, 0.1, frame: 1.0 / 120), slow = run(&b, 0.1, frame: 1.0 / 60)
    #expect(abs(fast.last! - slow.last!) < 0.02)
  }

  @Test func aStallDoesNotThrowIt() {
    var s = SpringMotion(Motion.bouncy)
    s.target = 1
    _ = s.step(30)
    #expect(s.value < 2)
    _ = s.step(-1)
    #expect(s.value.isFinite)
  }

  @Test func reducedMovementEndsAtOnceAndFadesStayShort() {
    var s = SpringMotion(Motion.photo)
    s.target = 1
    s.speed = 4
    let moving = s.step(1.0 / 120, reduced: true)
    #expect(!moving)
    #expect(s.isResting && s.value == 1)
    let reduced = MotionPolicy(reduced: true)
    #expect(reduced.move(Motion.photo) == nil && MotionPolicy.full.move(Motion.photo) != nil)
    #expect(reduced.fade(Motion.wave) == .linear(duration: Motion.quick))
    #expect(reduced.fade(0.1) == .linear(duration: 0.1))
  }
}
