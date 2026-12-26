import CoreAPI
import CoreGraphics
import CoreModel
import Foundation
import GalleryStrings
import Synchronization
import Testing
import UIMotion
@testable import FeatureMemories

private final class Server: Recaps {
  let years = Mutex<Result<RecapList, AppError>>(.success(RecapList(years: [], allTimeCount: 0)))
  let one = Mutex<Result<Recap, AppError>>(.failure(.unreachable))
  let asked = Mutex<[Int?]>([])

  func list() async throws -> RecapList { try years.withLock { $0 }.get() }
  func recap(_ year: Int?) async throws -> Recap {
    asked.withLock { $0.append(year) }
    return try one.withLock { $0 }.get()
  }
}

private func shot(_ n: Int64) -> RecapPhoto { RecapPhoto(photo(n), day: CalendarDay(year: 2025, month: 7, day: 4)) }
private func recap(_ year: Int? = 2025, _ change: (inout Recap) -> Void = { _ in }) -> Recap {
  var made = Recap(year: year)
  made.pages = [.cover, .count, .poster]
  change(&made)
  return made
}

/// The same as the web's `recap.spec.ts`.
struct RecapWordsTests {
  private func words(_ locale: String = "en", _ year: Int? = 2025) -> RecapWords {
    RecapWords(StringCatalog.shared.strings(AppLocale(locale)), year: year)
  }

  /// No zone moves a day, and only a recap of more than one year says which.
  @Test func aDayIsTheDayItWas() {
    let day = CalendarDay(year: 2025, month: 1, day: 1)
    #expect(words().day(day) == "January 1" && words("en", nil).day(day) == "January 1, 2025" && words("de").day(day) == "1. Januar")
  }

  @Test func aPeriodIsAMonthOfAYearAndAYearOfAllTime() {
    #expect(words().period(7) == "July" && words().period(7, .abbreviated) == "Jul" && words("en", nil).period(2019) == "2019")
  }

  @Test func distancesAreInTheReadersUnits() {
    #expect(words("de").distance(7800).filter { !$0.isWhitespace } == "7.800km")
    #expect(words().length(seconds: 1800) == "30 minutes" && words().length(seconds: 7200) == "2 hours" && words().length(seconds: 5) == "1 minute")
  }

  @Test(arguments: [(1300, 1000, "30% more than the year before"), (900, 1000, "10% less than the year before")])
  func theYearBeforeIsCompared(_ count: Int, _ before: Int, _ text: String) {
    #expect(words().change(recap { $0.count = count; $0.previousCount = before }) == text)
  }

  @Test func nothingIsSaidOfAYearBeforeThatIsNoneOrTheSame() {
    #expect(words().change(recap { $0.count = 10 }) == nil)
    #expect(words().change(recap { $0.count = 10; $0.previousCount = 0 }) == nil)
    #expect(words().change(recap { $0.count = 1001; $0.previousCount = 1000 }) == nil)
  }

  @Test func travelsSayCountriesOnlyWhereThereAreSeveral() {
    let abroad = words("de").travels(recap { $0.countryCount = 4; $0.cityCount = 9; $0.tripCount = 3 })
    #expect(abroad.title == "4 Länder" && abroad.text == "9 Städte · 3 Reisen")
    let home = words().travels(recap { $0.countryCount = 1; $0.cityCount = 1 })
    #expect(home.title == "1 city" && home.text.isEmpty)
  }

  @Test func recordsThatAreNotThereAreLeftOut() {
    #expect(words().records(recap()).isEmpty)
    let some = words().records(recap { $0.longestStreak = 14; $0.videoSeconds = 7200 })
    #expect(some.map(\.value) == ["14 days", "2 hours"])
  }
}

struct RecapPartsTests {
  @Test func photosAreSpreadOverTheRecapAndEachIsThereOnce() {
    let year = recap { made in
      made.periods = (1...12).map { RecapPeriod($0, count: 1, photo: shot(Int64($0))) }
      made.firstPhoto = shot(1)
      made.lastPhoto = shot(20)
    }
    #expect(year.spread(4).map { $0.photo.facts.ref.row.low } == [1, 4, 7, 10])
    #expect(year.spread(50).count == 13)
    #expect(recap().spread(4).isEmpty)
  }

  @Test func everyDayOfTheYearHasADot() {
    let leap = recap(2024) { $0.days = [CalendarDay(year: 2024, month: 1, day: 1), CalendarDay(year: 2024, month: 12, day: 31)] }.dots
    #expect(leap.count == 366 && leap.first == true && leap.last == true && leap.filter { $0 }.count == 2)
    #expect(recap(2025).dots.count == 365 && recap(nil).dots.isEmpty)
  }

  private let hamburg = RecapPlace(city: "Hamburg", latitude: 53.55, longitude: 9.99), vik = RecapPlace(city: "Vík", latitude: 63.42, longitude: -19)
  private let size = CGSize(width: 400, height: 600)

  @Test func theMapHoldsEveryPlaceWithRoomAroundIt() {
    let map = RecapMap([hamburg, vik], in: size)
    for place in [hamburg, vik] { #expect(CGRect(origin: .zero, size: size).insetBy(dx: 59.9, dy: 59.9).contains(map.point(place))) }
    #expect(map.point(vik).x < map.point(hamburg).x && map.point(vik).y < map.point(hamburg).y)
  }

  @Test func onePlaceIsInTheMiddle() {
    let at = RecapMap([hamburg], in: size).point(hamburg)
    #expect(abs(at.x - 200) < 0.01 && abs(at.y - 300) < 0.01)
  }

  @Test func bothSidesOfTheDateLineLieSideBySide() {
    let fiji = RecapPlace(latitude: -17.8, longitude: 178), samoa = RecapPlace(latitude: -13.8, longitude: -171.8)
    let map = RecapMap([fiji, samoa], in: size)
    #expect(map.isPacific && map.point(fiji).x < map.point(samoa).x)
    #expect(!RecapMap([hamburg, RecapPlace(latitude: 21, longitude: -157)], in: size).isPacific)
  }

  /// The same cases as the web's.
  @Test(arguments: [("Vík", 60.0, true), ("Flåm", 300, false), ("Vík", 20, false), ("Flåm", 390, true), ("Llanfairpwllgwyngyllgogerychwyrndrobwll", 100, false)])
  func aPlaceIsNamedAwayFromTheLineHome(_ name: String, _ x: Double, _ isLeft: Bool) {
    #expect(RecapMap.isNamedOnLeft(name, at: CGPoint(x: x, y: 100), home: CGPoint(x: 200, y: 200), width: 400) == isLeft)
  }

  @Test func aPlaceIsNamedOnTheRightWithoutAHome() {
    #expect(!RecapMap.isNamedOnLeft("Vík", at: CGPoint(x: 100, y: 100), home: nil, width: 400))
  }

  /// The same cases as the web's.
  @Test func namesOnTheMapDoNotCoverEachOther() {
    let home = CGPoint(x: 200, y: 200)
    let vienna = (name: "Vienna", at: CGPoint(x: 230, y: 260)), budapest = (name: "Budapest", at: CGPoint(x: 245, y: 263))
    let cases: [([(name: String, at: CGPoint)], [RecapMap.Label?])] = [
      ([vienna, budapest], [.left, .right]),
      ([vienna, budapest, ("Linz", CGPoint(x: 215, y: 258))], [nil, .right, .left]),
      ([("Ulan Bator", CGPoint(x: 330, y: 100)), ("Saynshand", CGPoint(x: 338, y: 112))], [.left, nil]),
      ([("Lisbon", CGPoint(x: 60, y: 300)), ("Oslo", CGPoint(x: 210, y: 80))], [.left, .right]),
      ([("Bern", CGPoint(x: 190, y: 203)), ("Rome", CGPoint(x: 188, y: 300))], [.left, .left]),
    ]
    for (places, expected) in cases { #expect(RecapMap.labels(places, home: home, width: 400) == expected, "\(places.map(\.name))") }
  }

  /// One file for the web and the apps.
  @Test func theCoastsAreTheWebs() throws {
    #expect(RecapMap.coasts.count > 100)
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../..").standardized
    let ours = try Data(contentsOf: repo.appendingPathComponent("gallery-ios/Sources/FeatureMemories/Map/land.json"))
    #expect(try ours == Data(contentsOf: repo.appendingPathComponent("web/src/lib/gallery/recap/land.json")))
  }
}

@MainActor
struct RecapPlayTests {
  private func run(_ play: RecapPlay, _ seconds: Double) { for _ in 0..<Int((seconds * 20).rounded()) { play.tick(0.05) } }

  @Test func aPageHasItsTimeAndTheLastOneStays() {
    let play = RecapPlay(count: 3)
    run(play, Approved.Memory.photo - 0.2)
    #expect(play.page == 0 && play.progress > 0.9 && play.fill(0) == play.progress && play.fill(1) == 0)
    run(play, 0.4)
    #expect(play.page == 1 && play.fill(0) == 1)
    run(play, 20)
    #expect(play.page == 2 && play.isLast && !play.isRunning && play.fill(2) == 1)
  }

  @Test func whateverHoldsItHoldsIt() {
    for hold: (RecapPlay) -> Void in [{ $0.isPaused = true }, { $0.isHeld = true }, { $0.isHeard = true }, { $0.isCovered = true }] {
      let play = RecapPlay(count: 3)
      hold(play)
      run(play, 20)
      #expect(play.page == 0 && play.progress == 0)
      play.go(1)
      #expect(play.page == 1, "whoever turns the page still can")
    }
  }

  @Test func thereIsNothingBeforeTheFirstPageOrAfterTheLast() {
    let play = RecapPlay(count: 2)
    run(play, 1)
    play.go(-1)
    #expect(play.page == 0 && play.progress == 0, "it starts again")
    play.go(1)
    play.go(1)
    #expect(play.page == 1)
  }

  @Test func aStallDoesNotTakeAPageWithIt() {
    let play = RecapPlay(count: 2)
    play.tick(60)
    #expect(play.page == 0)
  }
}

@MainActor
struct RecapModelTests {
  private let server = Server()

  @Test func theShelfKeepsWhatItHadWhenTheServerIsAway() async {
    let shelf = RecapShelfModel(server), list = RecapList(years: [.init(2025, count: 3)], allTimeCount: 3)
    server.years.withLock { $0 = .success(list) }
    await shelf.load()
    server.years.withLock { $0 = .failure(.unreachable) }
    await shelf.load()
    #expect(shelf.list == list)
  }

  @Test func aRecapThatFailedIsAskedForAgain() async {
    let model = RecapModel(server, year: 2025)
    await model.load()
    #expect(model.content == .failed)
    server.one.withLock { $0 = .success(recap()) }
    await model.load()
    #expect(model.content == .recap(recap()) && server.asked.withLock { $0 } == [2025, 2025])
  }

  /// A server so new that this app knows none of its pages.
  @Test func aRecapWithoutAPageIsNone() async {
    server.one.withLock { $0 = .success(Recap(year: nil)) }
    let model = RecapModel(server, year: nil)
    await model.load()
    #expect(model.content == .failed)
  }
}
