import CoreModel
import Foundation
import GalleryStrings
import Observation

/// Your year, its months and the day sheet (39.6). A day is a month and a day across all years; February has its 29th.
@MainActor @Observable
public final class YearModel {
  public private(set) var calendar: CleanupCalendar?
  public private(set) var failed = false
  public private(set) var shades = CleanupShades([])
  /// Months finished since the last look: they glow once.
  public private(set) var glowing: Set<Int> = []
  /// Days finished in a rewind opened from here: they turn green with a pop on return.
  public private(set) var popping: Set<Int> = []
  public var month: Int
  public private(set) var sheet: DaySheet?
  @ObservationIgnored private var glow = CleanupGlow()
  @ObservationIgnored private var seenFinished = 0
  @ObservationIgnored let feature: CleanupFeature
  @ObservationIgnored public let pictures: CleanupPictures
  public let today: CalendarDay

  /// The sheet of one day: what the today card shows of it.
  public struct DaySheet: Hashable, Sendable {
    public let monthDay: Int
    public var years: [CleanupYear]?
    public var photos: CleanupDayPhotos?
    public var failed = false
  }

  init(_ feature: CleanupFeature) {
    self.feature = feature
    today = feature.ports.today()
    month = today.month
    pictures = CleanupPictures(feature.ports.picture)
    seenFinished = feature.finishedDays.count
  }

  var words: CleanupWords { feature.words }

  public func load() async {
    do {
      let calendar = try await feature.ports.server.calendar()
      let finished = feature.finishedDays.dropFirst(seenFinished)
      seenFinished = feature.finishedDays.count
      popping = Set(finished)
      self.calendar = calendar
      shades = CleanupShades(calendar.days.map(\.assetCount))
      glowing = glow.arrive(calendar.completeMonths)
      failed = false
    } catch {
      failed = calendar == nil
    }
  }

  public func progress(_ month: Int) -> CleanupMonth? { calendar?.progress(month: month) }

  public func days(_ month: Int) -> [Int] {
    (1...CalendarDay.lastDay(year: 2000, month: month).day).map { month * 100 + $0 }
  }

  public enum Cell: Hashable, Sendable { case none, reviewed, toReview(level: Int) }

  public func cell(_ monthDay: Int) -> Cell {
    guard let day = calendar?.day(monthDay), day.assetCount > 0 else { return .none }
    return day.isReviewed ? .reviewed : .toReview(level: shades.level(day.assetCount))
  }

  public func isToday(_ monthDay: Int) -> Bool { monthDay == CoreModel.monthDay(today) }

  /// ‹ and ›, round the year's ends.
  public func turn(_ by: Int) { month = CleanupMonth.shifted(month, by: by) }

  /// "August 2: 1 photo, reviewed"
  public func label(_ monthDay: Int) -> String {
    let count = calendar?.day(monthDay)?.assetCount ?? 0
    let reviewed = calendar?.day(monthDay)?.isReviewed ?? false
    return feature.strings(
      reviewed ? S.cleanup_calendar_day_label_reviewed : S.cleanup_calendar_day_label,
      ["date": .text(words.monthDay(monthDay, long: true)), "count": .number(count)])
  }

  /// "27 of 31 days reviewed · 4 to go"
  public func monthLine(_ month: Int) -> String? {
    progress(month).map {
      feature.strings(S.cleanup_month_progress, [
        "reviewed": .text(words.number($0.reviewed)), "total": .text(words.number($0.days)), "left": .text(words.number($0.toGo)),
      ])
    }
  }

  // MARK: The day sheet

  /// Another day swaps the sheet in place. A day without photos asks for nothing.
  public func open(_ monthDay: Int) async {
    sheet = DaySheet(monthDay: monthDay)
    guard (calendar?.day(monthDay)?.assetCount ?? 0) > 0 else {
      sheet?.years = []
      return
    }
    let server = feature.ports.server
    do {
      let years = try await server.years(monthDay)
      var marks: CleanupMarks?
      if let user = feature.ports.user(),
         let data = await feature.ports.store.load(CleanupStoreKey.rewind(user: user, monthDay: monthDay)) {
        let saved = CleanupMarks(saved: data)
        marks = saved.isEmpty ? nil : saved
      }
      var photos: [Int: [CleanupAsset]] = [:]
      for year in CleanupDayPhotos.yearsToLoad(years, hasMarks: marks != nil) {
        photos[year.year] = try await server.photos(monthDay, year: year.year)
      }
      guard sheet?.monthDay == monthDay else { return }
      let found = CleanupDayPhotos(years, photos: photos, marks: marks)
      sheet?.years = years
      sheet?.photos = found
      for asset in found.preview { pictures.thumbnail(asset) }
    } catch {
      if sheet?.monthDay == monthDay { sheet?.failed = true }
    }
  }

  public func closeSheet() { sheet = nil }
}

