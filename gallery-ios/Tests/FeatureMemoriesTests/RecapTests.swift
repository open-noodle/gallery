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

  /// The pages wait for the choice and the music does not; whatever stops the pages otherwise stops it too.
  @Test func theMusicIsHeardWhileItIsChosen() {
    let play = RecapPlay(count: 3)
    #expect(!play.isSilent)
    play.isPaused = true
    #expect(play.isSilent)
    play.isChoosing = true
    #expect(!play.isSilent)
    run(play, 20)
    #expect(play.page == 0)
    play.isCovered = true
    #expect(play.isSilent)
  }

  @Test func musicSaysHowLongAPageStays() {
    let play = RecapPlay(count: 4)
    play.stay = { 3 }
    run(play, Approved.Memory.photo + 0.1)
    #expect(play.page == 1, "the first began without it")
    run(play, 2.8)
    #expect(play.page == 1)
    run(play, 0.2)
    #expect(play.page == 2)
  }

  @Test func aStallDoesNotTakeAPageWithIt() {
    let play = RecapPlay(count: 2)
    play.tick(60)
    #expect(play.page == 0)
  }
}

/// The same cases as the web's `recap-music.spec.ts`.
struct RecapMusicTests {
  @Test func theFilesAreTheWebs() throws {
    let repo = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../..").standardized
    let ours = repo.appendingPathComponent("gallery-ios/Sources/FeatureMemories/Music"), webs = repo.appendingPathComponent("web/src/lib/gallery/recap/music")
    let names = try FileManager.default.contentsOfDirectory(atPath: webs.path).sorted()
    #expect(try FileManager.default.contentsOfDirectory(atPath: ours.path).sorted() == names)
    for name in names { #expect(try Data(contentsOf: ours.appendingPathComponent(name)) == Data(contentsOf: webs.appendingPathComponent(name)), "\(name)") }
    #expect(names == (RecapTrack.all.map { "\($0.id).mp3" } + ["tracks.json"]).sorted())
  }

  /// A loop whose end does not lead into its start is heard as a jump.
  @Test(arguments: RecapTrack.all) func aLoopLeadsIntoItself(_ track: RecapTrack) throws {
    let beats = Double(track.samples) / 44_100 * track.bpm / 60
    #expect(abs(beats - beats.rounded()) < 0.02 && Int(beats.rounded()) % (4 * track.beats) == 0, "whole bars")
    let loop = try track.loop()
    #expect(loop.count == 44 + track.samples * 2)
    let bytes = [UInt8](loop.dropFirst(44))
    let sound = stride(from: 0, to: bytes.count, by: 2).map { Int(Int16(bitPattern: UInt16(bytes[$0]) | UInt16(bytes[$0 + 1]) << 8)) }
    let steps = zip(sound, sound.dropFirst()).map { abs($1 - $0) }
    let loudest = sound.map(abs).max() ?? 0, steepest = steps.max() ?? 0
    #expect(loudest > 1600)
    #expect(abs(sound[0] - sound[sound.count - 1]) <= steepest)
  }

  @Test(arguments: RecapTrack.all) func aPageEndsOnABeat(_ track: RecapTrack) {
    let step = Double(track.beats) * 60 / track.bpm
    for position in [0, 1.3, 17] {
      let seconds = track.fitting(position, 5)
      #expect(abs(seconds - 5) <= step / 2 + 1e-9)
      let beats = (position + seconds) / step
      #expect(abs(beats - beats.rounded()) < 0.01)
    }
  }

  @Test func everyTrackHasAName() {
    let words = StringCatalog.shared.strings(AppLocale("de"))
    for track in RecapTrack.all { #expect(track.words(words).name != track.id && !track.words(words).mood.isEmpty) }
    for set in RecapTrack.Set.allCases { #expect(!set.words(words).name.isEmpty && RecapTrack.all.contains { $0.set == set }) }
  }

  @MainActor @Test func theChoiceIsKeptAndNothingIsHeardUntilThen() throws {
    let name = "recap-music-tests", defaults = try #require(UserDefaults(suiteName: name))
    defaults.removePersistentDomain(forName: name)
    defer { defaults.removePersistentDomain(forName: name) }
    #expect(RecapMusic(defaults, othersPlay: true).chosen == nil, "another app's music goes on")
    let music = RecapMusic(defaults, othersPlay: false)
    #expect(music.chosen?.id == "finish" && music.stay(5) == 5)
    music.choose(.loop(RecapTrack.all[1]))
    #expect(RecapMusic(defaults).chosen == .loop(RecapTrack.all[1]))
    #expect(RecapMusic(defaults, othersPlay: true).chosen == .loop(RecapTrack.all[1]), "what was chosen plays")
    music.choose(nil)
    #expect(RecapMusic(defaults, othersPlay: false).chosen == nil, "so does nothing")
    defaults.set("gone", forKey: "recap.music")
    #expect(RecapMusic(defaults).chosen == nil)
  }

  @MainActor @Test func aSongOfOnesOwnIsCopiedAndTakesThePlaceOfTheOneBefore() async throws {
    let name = "recap-song-tests", defaults = try #require(UserDefaults(suiteName: name)), files = FileManager.default
    defaults.removePersistentDomain(forName: name)
    let folder = files.temporaryDirectory.appendingPathComponent("recap-song-\(UUID().uuidString)")
    defer {
      defaults.removePersistentDomain(forName: name)
      try? files.removeItem(at: folder)
    }
    let kept = folder.appendingPathComponent("kept"), notes = folder.appendingPathComponent("notes.mp3")
    try files.createDirectory(at: folder, withIntermediateDirectories: true)
    try Data("no music at all".utf8).write(to: notes)
    let music = RecapMusic(defaults, folder: kept, othersPlay: true)

    await music.add(notes)
    #expect(music.hasFailed && music.own == nil && music.chosen == nil)
    #expect(try files.contentsOfDirectory(atPath: kept.path).isEmpty)

    await music.add(try #require(RecapTrack.file("neon", "mp3")))
    let first = try #require(music.own)
    #expect(!music.hasFailed && first.name == "neon" && music.chosen == .own(first) && music.stay(5) == 5)
    await music.add(try #require(RecapTrack.file("stars", "mp3")))
    let second = try #require(music.own)
    #expect(try files.contentsOfDirectory(atPath: kept.path) == [second.file])
    #expect(RecapMusic(defaults, folder: kept).chosen == .own(second))

    try files.removeItem(at: kept)
    #expect(RecapMusic(defaults, folder: kept).chosen == nil, "a song that is gone is no song")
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
