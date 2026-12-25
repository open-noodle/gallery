import CoreModel
import Testing
@testable import FeatureViewer

/// How the page of a picture and its details moves by itself, and what it remembers. Where it stops is the shared fixture's
/// (`DetailsPageFixtureTests`).
struct DetailsMotionTests {
  /// Begins at 576, its stop at 276.
  private let page = DetailsPage(window: 900, picture: 300)
  private let one = RowKey(low: 1), two = RowKey(low: 2), three = RowKey(low: 3)
  private let long = 5000.0

  private func rest(_ m: inout DetailsMotion, most: Double? = nil, reduced: Bool = false) -> [Double] {
    var way: [Double] = []
    for _ in 0..<2000 where m.isMoving {
      _ = m.step(1.0 / 120, most: most ?? long, reduced: reduced)
      way.append(m.at)
    }
    #expect(!m.isMoving, "it comes to rest")
    return way
  }

  @Test func itFollowsTheFingerAndNeverGoesAboveThePicture() {
    var m = DetailsMotion(page)
    #expect(m.at == 0 && !m.isUp && m.openness == 0)
    m.move(to: 138)
    #expect(m.at == 138 && m.isUp && !m.isOpen && m.openness == 0.5)
    m.move(to: 700)
    #expect(m.at == 700 && m.openness == 1)
    m.move(to: -40)
    #expect(m.at == 0)
  }

  @Test func letGoItGoesToItsStopOrBackToThePicture() {
    var m = DetailsMotion(page)
    m.move(to: 120)
    let opens = m.letGo(0)
    #expect(opens && m.isOpen, "known before it is there")
    let up = rest(&m)
    #expect(m.at == 276 && up.count > 10)
    m.move(to: 200)
    let closes = m.letGo(-1500)
    #expect(closes && !m.isOpen)
    let down = rest(&m)
    #expect(m.at == 0 && !m.isUp && down.allSatisfy { $0 >= 0 }, "the spring never pulls the picture down")
  }

  @Test func withTheSpeedOfTheFingerItIsThereSooner() {
    func frames(_ speed: Double) -> Int {
      var m = DetailsMotion(page)
      m.move(to: 100)
      _ = m.letGo(speed)
      return rest(&m).firstIndex { $0 > 270 } ?? .max
    }
    #expect(frames(2500) < frames(0))
  }

  @Test func thrownPastItsStopFromThePictureItRunsOutLikeAList() {
    var m = DetailsMotion(page)
    m.move(to: 300)
    let stops = m.letGo(1000)
    #expect(!stops && m.isOpen && !m.isMoving, "the list would go on by itself")
    m.run(1000)
    let way = rest(&m)
    #expect(abs(m.at - (300 + 1000 * DetailsMotion.reach)) < 8, "\(m.at)")
    #expect(zip(way, way.dropFirst()).allSatisfy { $0 <= $1 })
    // As far as the details go, and no further.
    m.move(to: 300)
    _ = m.letGo(4000)
    m.run(4000)
    _ = rest(&m, most: 640)
    #expect(m.at == 640)
  }

  @Test func aFingerCatchesItOnTheWay() {
    var m = DetailsMotion(page)
    m.go(open: true)
    for _ in 0..<8 { _ = m.step(1.0 / 120, most: long) }
    let there = m.at
    #expect(there > 0 && there < 276)
    m.hold()
    #expect(!m.isMoving && m.at == there)
    m.move(to: there + 10)
    #expect(m.at == there + 10)
  }

  @Test func inOpenDetailsItGoesToWhatIsToBeSeen() {
    var m = DetailsMotion(page)
    m.show(500)
    #expect(m.at == 0 && !m.isMoving, "closed there is nothing to see")
    m.go(open: true)
    _ = rest(&m)
    m.show(500)
    #expect(m.isMoving && m.isOpen)
    _ = rest(&m)
    #expect(m.at == 500)
    m.show(100)
    _ = rest(&m)
    #expect(m.at == 276 && m.isOpen, "never short of its stop")
  }

  @Test func reducedItIsThereAtOnce() {
    var m = DetailsMotion(page)
    m.go(open: true)
    var way = rest(&m, reduced: true)
    #expect(way == [276])
    m.go(open: false)
    way = rest(&m, reduced: true)
    #expect(way == [0] && !m.isOpen)
  }

  @Test func theNextPageIsAtItsStopAndOneThatWasLeftIsWhereItWas() {
    var m = DetailsMotion(page)
    m.go(open: true)
    _ = rest(&m)
    m.move(to: 500)
    let high = DetailsPage(window: 900, picture: 900)
    m.turn(from: one, to: two, high)
    #expect(m.at == 576 && m.isOpen && m.shape == high)
    #expect(m.place(of: one, page) == 500 && m.place(of: three, page) == 276)
    m.turn(from: two, to: one, page)
    #expect(m.at == 500)
    // A page that was scrolled back to its stop is there again.
    m.move(to: 276)
    m.turn(from: one, to: two, high)
    m.turn(from: two, to: one, page)
    #expect(m.at == 276)
  }

  @Test func closedAllPlacesAreForgotten() {
    var m = DetailsMotion(page)
    m.go(open: true)
    _ = rest(&m)
    m.move(to: 500)
    m.turn(from: one, to: two, page)
    m.go(open: false)
    _ = rest(&m)
    #expect(m.place(of: one, page) == 0)
    m.go(open: true)
    #expect(m.place(of: one, page) == 276)
    m.turn(from: two, to: three, page)
    #expect(m.at == 276)
  }

  @Test func closedAPageIsAtItsPicture() {
    var m = DetailsMotion(page)
    m.turn(from: one, to: two, page)
    #expect(m.at == 0 && !m.isOpen)
  }

  @Test func inAnotherWindowItIsAsFarIntoItsDetails() {
    var m = DetailsMotion(page)
    m.go(open: true)
    _ = rest(&m)
    m.move(to: 400)
    let wide = DetailsPage(window: 420, picture: 420)
    m.fits(wide)
    #expect(m.at == wide.stop + 124 && m.isOpen && !m.isMoving)
    m.fits(page)
    #expect(m.at == 400)
  }

  /// A sharper picture, or its shape, comes while the page moves.
  @Test func onItsWayItGoesOnToWhereTheDetailsAreNow() {
    let higher = DetailsPage(window: 900, picture: 340)
    for open in [true, false] {
      var m = DetailsMotion(page)
      m.move(to: 150)
      m.go(open: open)
      for _ in 0..<5 { _ = m.step(1.0 / 120, most: long) }
      let there = m.at
      m.fits(higher)
      #expect(m.at == there && m.isMoving, "no jump")
      let way = rest(&m)
      #expect(abs(way[0] - there) < 20)
      #expect(m.at == (open ? higher.stop : 0))
    }
  }

  /// Turned with a field on its way above the keyboard.
  @Test func onItsWayToAFieldItGoesAsFarBeyondTheNewStop() {
    var m = DetailsMotion(page)
    m.go(open: true)
    _ = rest(&m)
    m.show(396)
    _ = m.step(1.0 / 120, most: long)
    let wide = DetailsPage(window: 420, picture: 420)
    m.fits(wide)
    _ = rest(&m)
    #expect(abs(m.at - (wide.stop + 120)) < 0.01, "\(m.at)")
  }

  @Test func underAFingerItStaysWithTheFinger() {
    var m = DetailsMotion(page)
    m.move(to: 300)
    m.fits(DetailsPage(window: 900, picture: 340))
    #expect(m.at == 300 && !m.isOpen)
  }
}
