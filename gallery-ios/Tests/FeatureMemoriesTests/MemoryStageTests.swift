import CoreGraphics
import Foundation
import Testing
import UIMotion
@testable import FeatureMemories

/// The prototype's gestures and numbers, on a stopped clock.
struct MemoryStageTests {
  private let phone = CGSize(width: 400, height: 800)

  private func stage(rtl: Bool = false) -> MemoryStage {
    var stage = MemoryStage()
    stage.size = phone
    stage.isRightToLeft = rtl
    stage.grow.snap(to: 1)
    return stage
  }

  private func open(_ memory: Int = 1, photo: Int = 1, photos: Int = 3, count: Int = 3) -> MemoryStage.Open {
    MemoryStage.Open(memory: memory, count: count, photo: photo, photos: memory < count ? photos : 0)
  }

  /// A finger that lands, goes there and leaves.
  private func touch(
    _ stage: inout MemoryStage, _ to: CGSize = .zero, speed: CGSize = .zero, at x: Double = 200, tap: Bool = true, _ open: MemoryStage.Open
  ) -> MemoryStage.Outcome {
    stage.down()
    stage.drag(CGSize(width: to.width / 2, height: to.height / 2), open)
    stage.drag(to, open)
    return stage.up(to, speed: speed, at: x, isTap: tap, open)
  }

  private func settle(_ stage: inout MemoryStage, reduced: Bool = false) -> Int {
    var frames = 0
    while stage.step(1 / 120, reduced: reduced), frames < 2_000 { frames += 1 }
    return frames
  }

  // MARK: The numbers

  @Test func theNumbersAreThePrototypes() {
    #expect(MemoryShape.laneHeight == 226 && MemoryShape.card == 154 && MemoryShape.wideCard == 190 && MemoryShape.cardCorner == 26)
    #expect(MemoryShape.cardDrift == 26 && MemoryShape.drift == 1.09 && MemoryTimes.drift == 7 && MemoryTimes.tap == 0.28)
    #expect(MemoryShape.back == 0.33 && MemoryShape.photoAt == 0.22 && MemoryShape.memoryAt == 0.2 && MemoryShape.closeAt == 0.14)
    #expect(MemoryShape.speed == 500 && MemoryShape.end == 0.3 && MemoryShape.slop == 12 && MemoryShape.closeSideways == 0.6)
    #expect(MemoryShape.closeOver == 0.5 && MemoryShape.closeShrink == 0.14 && MemoryShape.closeFade == 0.6)
    #expect(MemoryShape.awayShrink == 0.1 && MemoryShape.awayCorner == 44 && MemoryShape.screenCorner == 50)
  }

  // MARK: Taps

  @Test func theFirstThirdGoesBackAndTheRestOn() {
    var s = stage()
    #expect(touch(&s, at: 100, open()) == .previous && touch(&s, at: 131, open()) == .previous)
    #expect(touch(&s, at: 133, open()) == .next && touch(&s, at: 399, open()) == .next)
    #expect(touch(&s, at: 300, tap: false, open()) == .none, "a hold, or two fingers")
    #expect(touch(&s, at: 300, open(3)) == .none, "the closing page")
  }

  @Test func rightToLeftTheThirdsAndTheSlidesAreMirrored() {
    var s = stage(rtl: true)
    #expect(touch(&s, at: 300, open()) == .previous && touch(&s, at: 100, open()) == .next)
    #expect(touch(&s, CGSize(width: 100, height: 0), open()) == .next && touch(&s, CGSize(width: -100, height: 0), open()) == .previous)
    s.down()
    s.drag(CGSize(width: 100, height: 0), open())
    #expect(abs(s.pullX.value + 100 / 420) < 1e-9)
  }

  // MARK: Across photos

  @Test func aDragOfALittleMoreThanAFifthChangesThePhoto() {
    var s = stage()
    #expect(touch(&s, CGSize(width: -89, height: 0), open()) == .next && touch(&s, CGSize(width: 89, height: 0), open()) == .previous)
    #expect(touch(&s, CGSize(width: -87, height: 0), open()) == .none && touch(&s, CGSize(width: 87, height: 0), open()) == .none)
    #expect(touch(&s, CGSize(width: -30, height: 0), speed: CGSize(width: -501, height: 0), open()) == .next)
    #expect(touch(&s, CGSize(width: 30, height: 0), speed: CGSize(width: 501, height: 0), open()) == .previous)
    #expect(touch(&s, CGSize(width: -30, height: 0), speed: CGSize(width: -499, height: 0), open()) == .none)
  }

  @Test func sidewaysStaysInItsMemory() {
    var s = stage()
    #expect(touch(&s, CGSize(width: -200, height: 0), open(photo: 2)) == .none, "the last photo")
    #expect(touch(&s, CGSize(width: -200, height: 0), open(3)) == .none, "the closing page")
  }

  @Test func beforeTheFirstPhotoTheFingerPullsAgainstSomething() {
    var s = stage()
    s.down()
    s.drag(CGSize(width: 200, height: 0), open(photo: 0))
    #expect(abs(s.pullX.value - 200 / 420 * 0.3) < 1e-9)
    s.drag(CGSize(width: -200, height: 0), open(photo: 0))
    #expect(abs(s.pullX.value + 200 / 420) < 1e-9)
    s.drag(CGSize(width: -200, height: 0), open(3))
    #expect(abs(s.pullX.value + 200 / 420 * 0.3) < 1e-9)
  }

  @Test func aPhotoSlidesOnFromWhereTheFingerLeftIt() {
    var s = stage()
    s.shot.snap(to: 1)
    #expect(touch(&s, CGSize(width: -210, height: 0), open()) == .next)
    #expect(s.offset(photo: 1) == -0.5 && s.offset(photo: 2) == 0.5)
    s.show(photo: 2)
    #expect(s.offset(photo: 2) == 0.5, "nothing jumps")
    _ = settle(&s)
    #expect(s.offset(photo: 2) == 0 && s.axis == .none)
  }

  @Test func aSlideStaysUnderTheFingerAndTheNextComesAfterAGap() {
    var s = stage()
    s.down()
    s.drag(CGSize(width: -100, height: 0), open(photo: 0))
    let step = MemoryStage.step(phone.width)
    #expect(abs(s.offset(photo: 0) * step + 100) < 1e-9)
    #expect(abs(s.offset(photo: 1) * step - (400 + MemoryShape.slideGap - 100)) < 1e-9)
  }

  @Test func byItselfTheNextIsThereAtOnceAndNothingSlides() {
    var s = stage()
    s.show(photo: 1, byItself: true)
    #expect(s.offset(photo: 1) == 0 && s.shot.isResting)
    s.show(photo: 2)
    #expect(s.offset(photo: 2) == 1, "for a finger it slides")
  }

  @Test func tapsMayComeFasterThanPhotosSlide() {
    var s = stage()
    s.show(photo: 1)
    for _ in 0..<4 { _ = s.step(1 / 120, reduced: false) }
    let place = s.shot.value, speed = s.shot.speed
    #expect(place > 0 && place < 1)
    #expect(touch(&s, at: 300, open()) == .next)
    s.show(photo: 2)
    #expect(s.shot.value == place && s.shot.speed == speed, "its place and speed are kept")
    _ = settle(&s)
    #expect(s.shot.value == 2)
  }

  // MARK: Across memories

  @Test func upAndDownChangeTheMemory() {
    var s = stage()
    #expect(touch(&s, CGSize(width: 0, height: -161), open()) == .memory(2))
    _ = settle(&s)
    #expect(touch(&s, CGSize(width: 0, height: 161), open()) == .memory(0))
    _ = settle(&s)
    #expect(touch(&s, CGSize(width: 0, height: -159), open()) == .none)
    _ = settle(&s)
    #expect(touch(&s, CGSize(width: 0, height: -40), speed: CGSize(width: 0, height: -501), open()) == .memory(2))
    _ = settle(&s)
    #expect(touch(&s, CGSize(width: 0, height: -161), open(2)) == .memory(3), "into the closing page")
    _ = settle(&s)
    #expect(touch(&s, CGSize(width: 0, height: 161), open(3)) == .memory(2), "and back out of it")
  }

  @Test func theNextMemoryComesFromWhereTheFingerLeftItAndTheOneBeforeGoes() {
    var s = stage()
    _ = touch(&s, CGSize(width: 0, height: -200), open())
    #expect(s.places(open()).map(\.offset) == [-1.25, -0.25, 0.75])
    s.turn(from: 1, to: 2)
    #expect(s.places(open(2)).map(\.memory) == [1, 2, 3] && s.places(open(2)).map(\.offset) == [-0.25, 0.75, 1.75])
    _ = settle(&s)
    #expect(s.places(open(2)).map(\.memory) == [2] && s.places(open(2)).map(\.offset) == [0])
  }

  /// The prototype shows the second memory on its way out instead.
  @Test func startingOverGoesFromTheClosingPageToTheFirst() {
    var s = stage()
    s.turn(from: 5, to: 0)
    let places = s.places(open(0, count: 5))
    #expect(places.map(\.memory) == [0, 5] && places.map(\.offset) == [-1, 0])
  }

  @Test func aMemoryOnItsWayIsCaughtWhereItIs() {
    var s = stage()
    s.turn(from: 1, to: 2)
    for _ in 0..<6 { _ = s.step(1 / 120, reduced: false) }
    let place = s.pullY.value
    #expect(place > 0.02 && place < 0.98)
    s.down()
    s.drag(CGSize(width: 0, height: 0), open(2))
    #expect(s.pullY.value == place)
    s.drag(CGSize(width: 0, height: 40), open(2))
    #expect(abs(s.pullY.value - place - 0.05) < 1e-9)
    for _ in 0..<30 { _ = s.step(1 / 120, reduced: false) }
    #expect(abs(s.pullY.value - place - 0.05) < 1e-9, "it stays under the finger")
    #expect(s.up(CGSize(width: 0, height: 40), speed: .zero, at: 200, isTap: true, open(2)) == .none)
    _ = settle(&s)
    #expect(s.pullY.value == 0 && s.axis == .none)
  }

  @Test func aDragKeepsToTheWayItBegan() {
    var s = stage()
    s.down()
    s.drag(CGSize(width: 8, height: 8), open())
    #expect(s.axis == .none && s.pullX.value == 0 && s.pullY.value == 0, "not a drag yet")
    s.drag(CGSize(width: 3, height: 13), open())
    s.drag(CGSize(width: 300, height: 20), open())
    #expect(s.axis == .memories && s.pullX.value == 0 && s.pullY.value == 0.025)
  }

  // MARK: Closing

  @Test func pullingDownFromTheFirstMemoryCloses() {
    var s = stage()
    s.down()
    s.drag(CGSize(width: 50, height: 200), open(0))
    #expect(s.closing(open(0)) == 0.5 && s.closingShift(open(0)) == CGSize(width: 30, height: 200))
    #expect(s.places(open(0)).first { $0.memory == 0 }?.offset == 0, "the memory is not turned, all of it moves")
    #expect(s.closing(open(1)) == 0, "only the first")
    #expect(s.up(CGSize(width: 50, height: 200), speed: .zero, at: 0, isTap: false, open(0)) == .leave)
    var short = stage()
    #expect(touch(&short, CGSize(width: 0, height: 111), open(0)) == .none)
    _ = settle(&short)
    #expect(touch(&short, CGSize(width: 0, height: 113), open(0)) == .leave)
    var fast = stage()
    #expect(touch(&fast, CGSize(width: 0, height: 30), speed: CGSize(width: 0, height: 501), open(0)) == .leave)
    var back = stage()
    #expect(touch(&back, CGSize(width: 0, height: 100), speed: CGSize(width: 0, height: -501), open(0)) == .none, "thrown back")
  }

  @Test func pullingUpFromTheClosingPageCloses() {
    var s = stage()
    #expect(touch(&s, CGSize(width: 0, height: -113), open(3)) == .leave)
    var first = stage()
    #expect(touch(&first, CGSize(width: 0, height: -113), open(0)) == .none && touch(&first, CGSize(width: 0, height: -170), open(0)) == .memory(1))
  }

  @Test func leavingTakesEverythingBackOnTheFlightAndNoFingerStopsIt() {
    var s = stage()
    _ = touch(&s, CGSize(width: 60, height: 200), open(0))
    s.leave()
    #expect(s.grow.target == 0 && s.pullY.target == 0 && s.sideways.target == 0 && s.pullY.token == Motion.flight)
    s.down()
    s.drag(CGSize(width: 0, height: 300), open(0))
    #expect(s.up(CGSize(width: 0, height: 300), speed: .zero, at: 0, isTap: true, open(0)) == .none)
    _ = settle(&s)
    #expect(s.grow.value == 0 && s.closingShift(open(0)) == .zero)
  }

  @Test func aFingerTheSystemTakesAwayLeavesNothingMoved() {
    var s = stage()
    s.down()
    s.drag(CGSize(width: 100, height: 0), open())
    s.cancel()
    _ = settle(&s)
    #expect(s.pullX.value == 0 && s.axis == .none)
    s.down()
    s.drag(CGSize(width: 0, height: 100), open(0))
    s.cancel()
    _ = settle(&s)
    #expect(s.pullY.value == 0 && s.axis == .none && s.closing(open(0)) == 0)
  }

  // MARK: Growing

  @Test func itGrowsOutOfItsCardAndBeyondTheScreenAndBack() {
    var s = stage()
    let card = CGRect(x: 16, y: 150, width: 154, height: 204)
    s.grow.snap(to: 0)
    #expect(s.frame(from: card) == card && s.corner == 26)
    s.open()
    var largest = 0.0, frames = 0
    while s.step(1 / 120, reduced: false) {
      largest = max(largest, s.frame(from: card).width)
      frames += 1
    }
    #expect(s.frame(from: card) == CGRect(origin: .zero, size: phone) && s.corner == 0)
    #expect(largest > 400 * 1.03 && largest < 400 * 1.06, "the energetic flight goes past")
    #expect(frames < 60, "half a second at most")
  }

  @Test func aPhotoFillsItsCardAndShowsWholeOnTheScreen() {
    // A wide photo.
    #expect(MemoryStage.picture(1.5, in: CGSize(width: 154, height: 204), screen: phone) == CGSize(width: 306, height: 204))
    #expect(abs(MemoryStage.picture(1.5, in: phone, screen: phone).height - 400 / 1.5) < 1e-9)
    // Nearly the screen's shape: filled.
    #expect(MemoryStage.picture(0.55, in: phone, screen: phone) == CGSize(width: 800 * 0.55, height: 800))
    // A tall one, whole.
    #expect(MemoryStage.picture(0.3, in: phone, screen: phone) == CGSize(width: 240, height: 800))
    // On the way, never back and forth.
    var last = 0.0
    for q in stride(from: 0.0, through: 1, by: 0.05) {
      let frame = CGSize(width: 154 + 246 * q, height: 204 + 596 * q), size = MemoryStage.picture(1.5, in: frame, screen: phone)
      let share = size.height / frame.height
      #expect(last == 0 || share <= last + 1e-9)
      last = share
    }
  }

  // MARK: Reduced motion

  @Test func noPhotoOfACollageReachesTheButtons() {
    let screen = CGSize(width: 402, height: 874), whole = MemoryStage.collage(screen)
    // The buttons are 48 high, 20 above the edge.
    #expect(whole.height <= screen.height - 48 - 20 && MemoryStage.collage(in: screen, screen: screen) == whole)
    let photos = [(3000, 4000), (4000, 3000), (3000, 4000)].enumerated().map { CollagePhoto(width: $1.0, height: $1.1, isVideo: false, at: Int64($0) * 60_000) }
    let places = CollagePlace.places(photos, shape: whole.shape).map { $0.frame(in: whole, isRightToLeft: false) }
    #expect(places.count == 3 && places.allSatisfy { $0.maxY <= whole.height } && places.contains { $0.maxY == whole.height })
    // In its card it has no foot, and on the way less of one.
    let card = CGSize(width: 154, height: 206), half = CGSize(width: 300, height: 552)
    #expect(MemoryStage.collage(in: card, screen: screen) == card)
    let foot = half.height - MemoryStage.collage(in: half, screen: screen).height
    #expect(foot > 0 && foot < screen.height - whole.height)
  }

  @Test func reducedNothingTravelsButTheFinger() {
    var s = stage()
    s.grow.snap(to: 0)
    s.open()
    #expect(settle(&s, reduced: true) == 0 && s.grow.value == 1)
    s.down()
    s.drag(CGSize(width: -200, height: 0), open())
    _ = s.step(1 / 120, reduced: true)
    #expect(abs(s.pullX.value + 200 / 420) < 1e-9, "a finger is followed")
    #expect(s.up(CGSize(width: -200, height: 0), speed: .zero, at: 0, isTap: false, open()) == .next)
    s.show(photo: 2)
    _ = s.step(1 / 120, reduced: true)
    #expect(s.pullX.value == 0 && s.shot.value == 2)
    s.turn(from: 1, to: 2)
    _ = s.step(1 / 120, reduced: true)
    #expect(s.places(open(2)).map(\.offset) == [0])
  }
}
