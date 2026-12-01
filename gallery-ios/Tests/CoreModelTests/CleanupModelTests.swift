import Foundation
import Testing
@testable import CoreModel

/// library_cleanup_marks_test.dart, _prefs_test, _marks_store_test, _support_test, "next day" and the overview's figures.
struct CleanupModelTests {
  // MARK: Marks

  private func all(_ m: CleanupMarks) -> [String] { m.ids.map { "\($0):\(m[$0]!)" } }

  @Test func marksAreInOrderAndUndoTakesThemBack() {
    var m = CleanupMarks()
    m.mark("a", .keep)
    m.mark("b", .favorite)
    m.mark("c", .trash)
    #expect(all(m) == ["a:keep", "b:favorite", "c:trash"] && m.count == 3 && m.count(.trash) == 1 && m.ids(.favorite) == ["b"])
    #expect(m.undo() && all(m) == ["a:keep", "b:favorite"])
    #expect(m.undo() && m.undo() && m.isEmpty && !m.canUndo)
    let nothing = m.undo()
    #expect(!nothing && m.isEmpty)
  }

  @Test func undoingASecondMarkGivesTheFirstBack() {
    var m = CleanupMarks()
    m.mark("a", .keep)
    m.mark("b", .keep)
    m.mark("a", .trash)
    #expect(all(m) == ["a:trash", "b:keep"])
    m.undo()
    #expect(all(m) == ["a:keep", "b:keep"])
  }

  @Test func manyAreOneStep() {
    var m = CleanupMarks()
    m.mark("a", .trash)
    m.mark(["a", "b", "c"], .keep)
    #expect(m.count(.keep) == 3)
    m.undo()
    #expect(all(m) == ["a:trash"])
    m.mark([], .keep)
    m.undo()
    #expect(m.isEmpty)
  }

  @Test func aTapInTheGridGoesRound() {
    var m = CleanupMarks()
    let seen = (0..<5).map { _ -> CleanupMark? in
      m.cycle("a")
      return m["a"]
    }
    #expect(seen == [.keep, .favorite, .trash, nil, .keep])
    m.undo()
    #expect(m["a"] == nil)
    m.undo()
    #expect(m["a"] == .trash)
  }

  @Test func whatIsSettledTakesTheStepsAlong() {
    var m = CleanupMarks()
    m.mark(["a", "b", "c"], .keep)
    m.settle(["a", "c"])
    #expect(m.ids == ["b"] && !m.canUndo)
  }

  @Test func marksOfPhotosThatAreGoneGoWithTheirSteps() {
    var m = CleanupMarks()
    m.mark("a", .keep)
    m.mark(["b", "gone"], .trash)
    m.mark("gone", .keep)
    m.keep { $0 != "gone" }
    #expect(all(m) == ["a:keep", "b:trash"] && m.history.count == 2)
    m.undo()
    #expect(all(m) == ["a:keep"])
  }

  @Test func marksAreSavedWithOrderAndSteps() throws {
    var m = CleanupMarks()
    for id in ["z", "a", "m"] { m.mark(id, .keep) }
    m.mark(["a", "new"], .trash)
    m.cycle("z")
    let back = CleanupMarks(saved: try #require(m.saved))
    #expect(back == m && back.ids == ["z", "a", "m", "new"])
    #expect(CleanupMarks().saved == nil)
    m.clear()
    #expect(m.isEmpty && !m.canUndo)
  }

  @Test func damageCostsOnlyWhatIsDamaged() {
    let text = """
    {"marks": [["a", "keep"], ["b", "burn"], ["c"], 5, ["d", "trash"], [1, "keep"]],
     "history": [[["a", null], ["b"]], "x", [], [["d", "nonsense"]]]}
    """
    let m = CleanupMarks(saved: Data(text.utf8))
    #expect(all(m) == ["a:keep", "d:trash"] && m.history == [[.init(id: "a", mark: nil)], [.init(id: "d", mark: nil)]])
    for bad in ["", "[]", "{}", "{\"marks\": 3}"] { #expect(CleanupMarks(saved: Data(bad.utf8)).isEmpty) }
  }

  // MARK: Store

  @Test func filesAreByUserAndDayOrQueue() async throws {
    let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    defer { try? FileManager.default.removeItem(at: folder) }
    let store = CleanupFileStore(folder: folder)
    let keys = [
      CleanupStoreKey.rewind(user: "u1", monthDay: 815), CleanupStoreKey.rewind(user: "u2", monthDay: 815),
      CleanupStoreKey.rewind(user: "u1", monthDay: 816),
      CleanupStoreKey.queue(user: "u1", .blurry), CleanupStoreKey.queue(user: "u1", .spaceHogs),
    ]
    #expect(Set(keys).count == 5 && keys[0] == "rewind-u1-815" && keys[4] == "space_hogs-u1")
    for (n, key) in keys.enumerated() { await store.save(key, Data([UInt8(n)])) }
    for (n, key) in keys.enumerated() { #expect(await store.load(key) == Data([UInt8(n)])) }
    await store.save(keys[0], nil)
    #expect(await store.load(keys[0]) == nil)
    #expect(await store.load("../../etc/passwd") == nil)
    await store.save("../x é", Data([9]))
    #expect(try FileManager.default.contentsOfDirectory(atPath: folder.path).contains(".._x__.json"))
    let nowhere = CleanupFileStore(folder: URL(fileURLWithPath: "/dev/null/x"))
    await nowhere.save("a", Data([1]))
    #expect(await nowhere.load("a") == nil)
  }

  // MARK: Prefs

  @Test func choicesAreRemembered() {
    var p = CleanupPrefs()
    #expect(
      p.deckMode == .swipe && p.view(.blurry) == .swipe && p.filters(.spaceHogs) == CleanupFilters(.spaceHogs) && !p.overlaySeen)
    p.deckMode = .button
    p.set(.grid, .bursts)
    var blurry = CleanupFilters(.blurry), hogs = CleanupFilters(.spaceHogs)
    blurry.strictness = .strict
    blurry.reason = .dark
    blurry.hidesFaces = false
    hogs.type = .all
    hogs.minSize = 7
    p.set(blurry)
    p.set(hogs)
    p.set(CleanupFilters(.screenshots))
    p.seriesOverlaySeen = true
    #expect(CleanupPrefs(saved: p.saved) == p && p.filters(.blurry) == blurry && p.filters(.spaceHogs) == hogs)
    var other = CleanupPrefs()
    other.overlaySeen = true
    #expect(CleanupPrefs(saved: other.saved) == other)
    other.overlaySeen = false
    other.gridHintSeen = true
    #expect(CleanupPrefs(saved: other.saved) == other)
  }

  @Test(arguments: [nil, "", "nonsense", "[]", "7"]) func corruptIsDefault(saved: String?) {
    #expect(CleanupPrefs(saved: saved) == CleanupPrefs())
  }

  @Test func aDamagedChoiceIsItsDefaultAndTheRestStays() {
    let p = CleanupPrefs(saved: """
    {"deckMode": "fly", "views": {"blurry": "grid", "bursts": 4, "gone": "grid"}, "overlaySeen": 1, "gridHintSeen": true,
     "filters": {"blurry": {"strictness": "strict", "reason": "odd", "hideFaces": 1}, "space_hogs": {"minSize": -1, "type": "image"}, "bursts": {}, "x": {}}}
    """)
    #expect(p.deckMode == .swipe && p.views == [.blurry: .grid] && !p.overlaySeen && p.gridHintSeen)
    var blurry = CleanupFilters(.blurry), hogs = CleanupFilters(.spaceHogs)
    blurry.strictness = .strict
    hogs.type = .image
    #expect(p.filters(.blurry) == blurry && p.filters(.spaceHogs) == hogs)
  }

  // MARK: Support

  private struct Probe: CleanupServer {
    var answer: Result<CleanupCalendar, AppError>
    func calendar() async throws -> CleanupCalendar { try answer.get() }
    func years(_: Int) async throws -> [CleanupYear] { [] }
    func photos(_: Int, year _: Int) async throws -> [CleanupAsset] { [] }
    func page(_: CleanupQueue, after _: String?, limit _: Int, _: CleanupFilters) async throws -> CleanupPage {
      CleanupPage(items: [], groups: [], next: nil)
    }
    func commit(_: CleanupCommit) async throws -> CleanupCommitted {
      CleanupCommitted(trashed: [], favorited: 0, kept: 0, skipped: [])
    }
    func lookUp(_: [String]) async throws -> (inSpaces: Set<String>, external: Set<String>) { ([], []) }
    func duplicates() async throws -> [CleanupSeries] { [] }
    func resolve(_: [CleanupResolve]) async throws -> Set<String> { [] }
    func dismiss(_: String) async throws {}
    func stack(_: [String]) async throws {}
    func restore(_: [String]) async throws {}
  }

  @Test func theProbeDecides() async {
    let calendar = CleanupCalendar(days: [], daysReviewed: 3, streak: 2)
    #expect(await CleanupSupport.probe(.gallery, Probe(answer: .success(calendar))) == .supported(calendar))
    for error in [AppError.gone, .forbidden, .unsupported] {
      #expect(await CleanupSupport.probe(.gallery, Probe(answer: .failure(error))) == .unsupported)
    }
    for error in [AppError.offline, .unreachable, .unauthorized, .unverifiedNetwork, .validation("x"), .bug(CancellationError())]
    {
      let support = await CleanupSupport.probe(.gallery, Probe(answer: .failure(error)))
      #expect(support == .unavailable && support.asksAgain)
    }
    #expect(await CleanupSupport.probe(.stock, Probe(answer: .success(calendar))) == .unsupported)
    #expect(await CleanupSupport.probe(.unknown, Probe(answer: .success(calendar))) == .unknown)
    #expect(
      !CleanupSupport.unsupported.asksAgain && !CleanupSupport.unknown.asksAgain && !CleanupSupport.supported(calendar).asksAgain)
  }

  @Test func whatAServerIs() {
    #expect(CleanupServerKind(version: (3, 4, 2), declaredSyncTypes: ["SharedSpacesV1", "AssetsV1"]) == .gallery)
    #expect(
      CleanupServerKind(version: (5, 11, 0), declaredSyncTypes: ["AssetsV1"]) == .stock
        && CleanupServerKind(version: (0, 0, 0), declaredSyncTypes: []) == .stock)
    #expect(CleanupServerKind(version: (0, 0, 0), declaredSyncTypes: nil) == .unknown)
    #expect(
      CleanupServerKind(version: (5, 0, 0), declaredSyncTypes: nil) == .stock
        && CleanupServerKind(version: (5, 0, 1), declaredSyncTypes: nil) == .gallery)
    #expect(CleanupServerKind(version: (4, 9, 9), declaredSyncTypes: nil) == .stock)
  }

  // MARK: Calendar

  private func day(_ monthDay: Int, _ count: Int = 1, reviewed: Bool = false) -> CleanupDay {
    CleanupDay(monthDay: monthDay, assetCount: count, wasReviewed: reviewed)
  }

  @Test func theNextDayIsTheNextWithPhotosToReview() {
    let c = CleanupCalendar(
      days: [day(1224), day(101), day(816, 0), day(817, reviewed: true), day(818), day(815)], daysReviewed: 0, streak: 0)
    #expect(c.nextUnreviewed(after: 815) == 818 && c.nextUnreviewed(after: 1224) == 101 && c.nextUnreviewed(after: 818) == 1224)
    #expect(
      CleanupCalendar(days: [day(815), day(816, 0), day(817, reviewed: true)], daysReviewed: 0, streak: 0).nextUnreviewed(
        after: 815) == nil)
    #expect(monthDay(CalendarDay(year: 2024, month: 2, day: 29)) == 229)
  }

  @Test func aMonthIsCompleteWithEveryDayThatHasPhotosReviewed() {
    let days = [day(201, reviewed: true), day(202, 0, reviewed: true), day(229), day(301, reviewed: true), day(401, 0), day(231)]
    let c = CleanupCalendar(days: days, daysReviewed: 0, streak: 0)
    #expect(
      c.progress(month: 2) == CleanupMonth(reviewed: 1, days: 29, toGo: 1)
        && c.progress(month: 4) == CleanupMonth(reviewed: 0, days: 30, toGo: 0))
    #expect(
      c.completeMonths == [3] && !day(202, 0, reviewed: true).isReviewed && c.day(229)?.assetCount == 1 && c.day(230) == nil)
    #expect(CleanupMonth.shifted(12, by: 1) == 1 && CleanupMonth.shifted(1, by: -1) == 12 && CleanupMonth.shifted(6, by: 2) == 8)
  }

  @Test func aFinishedMonthGlowsOnce() {
    var glow = CleanupGlow()
    #expect(
      glow.arrive([3]) == [] && glow.arrive([3, 4]) == [4] && glow.arrive([3, 4]) == [] && glow.arrive([4]) == []
        && glow.arrive([3, 4]) == [3])
  }

  @Test func shadesAreByRank() {
    let shades = CleanupShades([0, 1, 2, 3, 4, 5, 6, 7, 800])
    #expect([0, 1, 2, 3, 4, 5, 6, 7, 800, 900, -1].map { shades.level($0) } == [0, 1, 1, 2, 2, 3, 3, 4, 4, 4, 0])
    let ten = CleanupShades(Array(1...10))
    #expect([2, 3, 4, 5, 6, 8, 9].map { ten.level($0) } == [1, 1, 2, 2, 3, 3, 4])
    #expect(CleanupShades([]).level(5) == 0 && CleanupShades([5, 5, 5]).level(5) == 4 && CleanupShades([7]).level(3) == 1)
  }

  // MARK: Overview

  @Test func minutesAreWholeAndAtLeastOne() {
    #expect([0, 7, 8, 15, 22, 23, 100].map { rewindMinutes(photos: $0) } == [nil, nil, 1, 1, 1, 2, 7])
  }

  @Test func theBusiestYearIsTheLaterOfTwo() {
    let years = [CleanupYear(year: 2022, count: 4), CleanupYear(year: 2020, count: 9), CleanupYear(year: 2021, count: 9)]
    #expect(busiestYear(years)?.year == 2021 && busiestYear(years.reversed())?.year == 2021 && busiestYear([]) == nil)
  }

  private func photo(_ id: String, _ city: String? = nil, kept: Bool = false) -> CleanupAsset {
    CleanupAsset(id: id, city: city, kept: kept)
  }

  @Test func theCityIsThatOfMostTheFirstToGetThere() {
    #expect(dominantCity(["A", "B", nil, "B", "A", "", "C"].map { photo("", $0) }) == "B")
    #expect(dominantCity([photo(""), photo("", "")]) == nil && dominantCity([]) == nil && dominantCity([photo("", "X")]) == "X")
  }

  @Test func couldFreeWaitsForEveryCard() {
    let one = CleanupCardState.loaded(CleanupCount(count: 1, bytes: 10.6)),
      two = CleanupCardState.loaded(CleanupCount(count: 2, bytes: 5))
    #expect(
      CleanupCardState.couldFree([one, .failed, two, .hidden]) == 16 && CleanupCardState.couldFree([one, .loading]) == nil
        && CleanupCardState.couldFree([]) == 0)
    #expect(
      CleanupCardState(AppError.forbidden) == .hidden && CleanupCardState(AppError.offline) == .failed
        && CleanupCardState(CancellationError()) == .failed)
    #expect(
      CleanupCount(count: 1, bytes: 1, analysedPercent: 99.9).isAnalysing
        && !CleanupCount(count: 1, bytes: 1, analysedPercent: 100).isAnalysing && !CleanupCount(count: 1, bytes: 1).isAnalysing)
    #expect(
      [wholeBytes(.nan), wholeBytes(.infinity), wholeBytes(1e300), wholeBytes(-5), wholeBytes(2.5)] == [
        0, 0, 1_000_000_000_000_000, 0, 3,
      ])
  }

  @Test func theTodayCardResumesWhereTheRewindWould() {
    let years = [CleanupYear(year: 2022, count: 2), CleanupYear(year: 2020, count: 5)]
    let photos = [2022: [photo("a"), photo("b")], 2020: (0..<5).map { photo("q\($0)", "Faro", kept: $0 == 1) }]
    var marks = CleanupMarks()
    for id in ["a", "q0", "q1", "gone"] { marks.mark(id, .trash) }
    let card = CleanupDayPhotos(years, photos: photos, marks: marks)
    #expect(
      card.collage.map(\.id) == ["q0", "q1", "q2"] && card.preview.map(\.id) == ["q0", "q1", "q2", "q3"] && card.city == "Faro")
    #expect(card.resume == .init(decided: 3, total: 7))
    #expect(
      CleanupDayPhotos(years, photos: photos, marks: nil).resume == nil
        && CleanupDayPhotos([], photos: [:], marks: nil).collage == [])
    var gone = CleanupMarks()
    gone.mark("gone", .keep)
    #expect(CleanupDayPhotos(years, photos: photos, marks: gone).resume == nil)
    #expect(
      CleanupDayPhotos.yearsToLoad(years, hasMarks: true) == years
        && CleanupDayPhotos.yearsToLoad(years, hasMarks: false) == [years[1]]
        && CleanupDayPhotos.yearsToLoad([], hasMarks: false) == [])
  }

  @Test func queues() {
    #expect(CleanupQueue.allCases.filter(\.isPaged) == [.spaceHogs, .bursts, .screenshots, .blurry])
    #expect(
      CleanupQueue.allCases.filter { !$0.commits } == [.duplicates] && CleanupQueue.allCases.filter { !$0.isCounted } == [.rewind]
    )
    #expect(CleanupQueue.allCases.filter(\.hasFilters) == [.spaceHogs, .blurry])
    #expect(
      CleanupQueue.quickWins == [.spaceHogs, .bursts, .screenshots, .duplicates, .blurry]
        && CleanupQueue.withCover == [.spaceHogs, .screenshots, .blurry])
    #expect(chunked(Array(1...5), 2) == [[1, 2], [3, 4], [5]] && chunked([Int]()) == [])
    let defaults = CleanupFilters(.blurry)
    #expect(
      defaults.strictness == .balanced && defaults.reason == .all && defaults.hidesFaces && defaults.type == .video
        && defaults.minSize == 104_857_600 && defaults.isDefault)
  }

  // MARK: Requests

  @Test func aCommitIsCutIntoThousands() {
    func ids(_ p: String, _ n: Int) -> [String] { (0..<n).map { "\(p)\($0)" } }
    let requests = CleanupCommit.requests(
      .rewind, trash: ids("t", 1100), favorite: ids("f", 1050), keep: ids("k", 2150), completeMonthDay: 815)
    #expect(
      requests.map { [$0.trash.count, $0.favorite.count, $0.keep.count] } == [
        [1000, 1000, 1000], [100, 50, 1000], [0, 0, 150],
      ])
    #expect(requests.map(\.completeMonthDay) == [nil, nil, 815] && requests.allSatisfy { $0.queue == .rewind })
    #expect(requests[1].trash.first == "t1000" && requests[2].keep.last == "k2149")
    #expect(CleanupCommit.requests(.blurry, trash: [], favorite: [], keep: [], completeMonthDay: nil) == [])
    let day = CleanupCommit.requests(.rewind, trash: [], favorite: [], keep: [], completeMonthDay: 101)
    #expect(day.count == 1 && day[0].completeMonthDay == 101 && day[0].ids == [])
  }

  @Test func whatATrashHasToAsk() {
    func asks(_ count: Int, spaces: Int = 0, external: Int = 0, on: Bool = true) -> Bool {
      CleanupTrashCheck(trashCount: count, inSpaces: spaces, external: external, trashEnabled: on).needsConfirmation
    }
    #expect(
      !asks(3) && asks(3, spaces: 1) && asks(3, external: 1) && asks(1, on: false) && !asks(0, spaces: 1, external: 1, on: false))
  }
}
