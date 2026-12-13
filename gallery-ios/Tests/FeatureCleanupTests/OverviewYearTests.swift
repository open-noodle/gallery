import CoreModel
import Foundation
import GalleryStrings
import Testing
@testable import FeatureCleanup

/// The overview and Your year (`cleanup_overview_test`, `cleanup_year_test`, their e2e).
@MainActor struct OverviewYearTests {
  @Test func quickWinsInTheWebsOrderAndWords() async {
    let h = Harness()
    h.day()
    h.server.change {
      $0.queue = [photo("cover")]
      $0.counts = [
        .spaceHogs: CleanupCount(count: 3, bytes: 629_145_600), .bursts: CleanupCount(count: 7, bytes: 20_971_520),
        .duplicates: CleanupCount(count: 2, bytes: 4_194_304), .blurry: CleanupCount(count: 12, bytes: 31_457_280, analysedPercent: 68),
      ]
    }
    let model = h.feature.overview()
    await model.load()
    #expect(model.quickWins == [.spaceHogs, .bursts, .screenshots, .duplicates, .blurry])
    #expect(model.countLine(.spaceHogs) == "3 files · −600.0 MiB")
    #expect(model.countLine(.bursts) == "up to 7 · −20.0 MiB")
    #expect(model.countLine(.duplicates) == "2 groups · −4.0 MiB")
    #expect(model.countLine(.blurry) == "12 so far · −30.0 MiB")
    #expect(model.countLine(.screenshots) == "All clear")
    // Covers only where the web loads them, and not for an empty queue.
    #expect(h.server.calls.contains("cover space_hogs") && h.server.calls.contains("cover blurry"))
    #expect(!h.server.calls.contains("cover screenshots") && !h.server.calls.contains("cover bursts"))
    #expect(model.couldFree == Int64(629_145_600 + 20_971_520 + 4_194_304 + 31_457_280))
    #expect(model.progress == "1-day streak · 3 of 366 days reviewed")
  }

  @Test func theTodayCardFromTheCalendarAndTheBusiestYear() async {
    let h = Harness()
    h.day()
    let model = h.feature.overview()
    await model.load()
    #expect(model.years?.count == 2 && model.day?.collage.map(\.id) == ["a", "b", "c"])
    // Without saved marks only the busiest year's photos are asked for.
    #expect(h.server.calls.contains("photos 2022") && !h.server.calls.contains("photos 2020"))
    let lines = model.day!.lines(model.years!, english)
    #expect(lines.count == "5 photos from 2 years" && lines.estimate == "2022 has the most.")
    #expect(model.day?.resume == nil)
  }

  /// Today done, the card offers the next day not reviewed, at once: no finished day to open and finish again first.
  @Test func aReviewedTodayOffersTheNextDay() async {
    let h = Harness()
    h.day()
    var model = h.feature.overview()
    await model.load()
    #expect(model.cardDay == 815 && model.cardIsToday)
    h.server.change {
      $0.calendar = CleanupCalendar(
        days: [CleanupDay(monthDay: 815, assetCount: 5, wasReviewed: true), CleanupDay(monthDay: 1011, assetCount: 2, wasReviewed: false)],
        daysReviewed: 4, streak: 2)
    }
    model = h.feature.overview()
    await model.load()
    #expect(model.cardDay == 1011 && !model.cardIsToday)
    #expect(h.server.calls.contains("years 1011"), "the next day's photos are what the card shows")
    // Every day done: today again, to open once more.
    h.server.change {
      $0.calendar = CleanupCalendar(
        days: [CleanupDay(monthDay: 815, assetCount: 5, wasReviewed: true), CleanupDay(monthDay: 1011, assetCount: 2, wasReviewed: true)],
        daysReviewed: 5, streak: 2)
    }
    model = h.feature.overview()
    await model.load()
    #expect(model.cardDay == 815 && model.cardIsToday)
    #expect(english(S.cleanup_start_day_rewind, ["date": .text("October 11")]) == "Rewind October 11")
  }

  @Test func savedMarksMakeItResumeFromEveryYear() async {
    let h = Harness()
    h.day()
    let session = h.feature.session(.rewind(monthDay: 815))!
    await session.load()
    session.mark("a", .keep)
    session.mark("d", .trash)
    await session.settled()
    let model = h.feature.overview()
    await model.load()
    #expect(h.server.calls.filter { $0 == "photos 2020" }.count == 2)
    #expect(model.day?.resume == CleanupDayPhotos.Resume(decided: 2, total: 5))
  }

  @Test func aRefusedDuplicatesCountHidesItsCardAndIsNotAskedAgain() async {
    let h = Harness()
    h.day()
    h.server.change { $0.refusedCounts = [.duplicates: .forbidden] }
    let model = h.feature.overview()
    await model.load()
    #expect(!model.quickWins.contains(.duplicates) && model.couldFree == 0)
    await model.load()
    #expect(h.server.calls.filter { $0 == "count duplicates" }.count == 1)
  }

  @Test func withTheTrashOffNoTrashIsAsked() async {
    let h = Harness()
    h.day()
    h.trash.value = false
    let model = h.feature.overview()
    await model.load()
    #expect(model.trash == nil && !h.server.calls.contains("trash"))
  }

  @Test func offlineAsksNothingAndSaysSo() async {
    let h = Harness()
    h.online.value = false
    let model = h.feature.overview()
    await model.load()
    #expect(model.content == .offline && h.server.calls.isEmpty)
  }

  /// The trash shows empty only once the server says so; a refusal leaves it as it was.
  @Test func emptyingTheTrashWaitsForTheServer() async {
    let h = Harness()
    h.day()
    let model = h.feature.overview()
    await model.load()
    h.server.change { $0.refuseEmpty = true }
    await model.emptyTrash()
    #expect(model.trash?.count == 2 && h.lastSaid == english(S.action_failed))
    h.server.change { $0.refuseEmpty = false }
    await model.emptyTrash()
    #expect(model.trash?.count == 0 && h.lastSaid == "Permanently deleted 2 assets" && h.changed == 1)
  }

  @Test func anEmptyDateHasNoRewind() async {
    let h = Harness()
    let model = h.feature.overview()
    await model.load()
    #expect(model.years == [] && model.day?.collage == [])
  }

  @Test func aFailedCalendarIsAnErrorWithRetry() async {
    let h = Harness()
    h.server.change { $0.refuseCalendar = .unreachable }
    let year = h.feature.year()
    await year.load()
    #expect(year.failed)
    h.server.change { $0.refuseCalendar = nil }
    await year.load()
    #expect(!year.failed && year.calendar != nil)
  }

  // MARK: Your year

  @Test func monthsDaysAndTheirWords() async {
    let h = Harness()
    h.day()
    let year = h.feature.year()
    await year.load()
    #expect(year.month == 8 && year.days(2).count == 29 && year.days(8).first == 801)
    #expect(year.monthLine(8) == "0 of 31 days reviewed · 1 to go")
    #expect(year.label(815) == "August 15: 5 photos")
    #expect(year.cell(815) == .toReview(level: 4) && year.cell(816) == .none && year.isToday(815))
    year.turn(5)
    #expect(year.month == 1)
    year.turn(-1)
    #expect(year.month == 12)
  }

  @Test func aDayWithoutPhotosAsksForNothing() async {
    let h = Harness()
    h.day()
    let year = h.feature.year()
    await year.load()
    let before = h.server.calls.count
    await year.open(816)
    #expect(year.sheet?.years == [] && h.server.calls.count == before)
    await year.open(815)
    #expect(year.sheet?.monthDay == 815 && year.sheet?.photos?.preview.count == 3)
  }

  /// A day finished in its rewind is green on return, and a month finished since the last look glows once.
  @Test func aFinishedDayPopsAndItsMonthGlowsOnce() async {
    let h = Harness()
    h.day()
    h.server.change { $0.calendar = CleanupCalendar(days: [CleanupDay(monthDay: 815, assetCount: 5, wasReviewed: false)], daysReviewed: 0, streak: 0) }
    let year = h.feature.year()
    await year.load()
    #expect(year.glowing.isEmpty)
    let session = h.feature.session(.rewind(monthDay: 815))!
    await session.load()
    _ = await session.apply(.keepTheRestAndFinish)
    h.server.change { $0.calendar = CleanupCalendar(days: [CleanupDay(monthDay: 815, assetCount: 5, wasReviewed: true)], daysReviewed: 1, streak: 1) }
    await year.load()
    #expect(year.popping == [815] && year.glowing == [8] && year.cell(815) == .reviewed)
    #expect(year.label(815) == "August 15: 5 photos, reviewed")
    await year.load()
    #expect(year.popping.isEmpty && year.glowing.isEmpty)
  }

  @Test func aMonthCompleteAtTheFirstLookDoesNotGlow() async {
    let h = Harness()
    h.server.change { $0.calendar = CleanupCalendar(days: [CleanupDay(monthDay: 815, assetCount: 5, wasReviewed: true)], daysReviewed: 1, streak: 0) }
    let year = h.feature.year()
    await year.load()
    #expect(year.glowing.isEmpty)
  }
}
