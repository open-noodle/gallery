import CoreModel
import Foundation
import GalleryStrings
import Observation

/// The overview (39.1): today's rewind, the streak, the quick wins, the trash and the year. The today card needs only the
/// calendar and the day's years; counts, covers and the trash land after it and never hold it up.
@MainActor @Observable
public final class OverviewModel {
  public enum Content: Hashable, Sendable {
    case loading, ready
    /// The server has no cleanup: the page says so.
    case unsupported
    case failed
    case offline
  }

  public private(set) var content = Content.loading
  public private(set) var calendar: CleanupCalendar?
  public private(set) var today: CalendarDay
  public private(set) var years: [CleanupYear]?
  /// The today card's photos and resume line; nil until they are here.
  public private(set) var day: CleanupDayPhotos?
  public private(set) var dayFailed = false
  public private(set) var cards: [CleanupQueue: CleanupCardState] = [:]
  public private(set) var covers: [CleanupQueue: CleanupAsset] = [:]
  public private(set) var trash: CleanupCount?
  public private(set) var emptying = false
  /// Duplicates were refused once: not asked about again.
  @ObservationIgnored private var duplicatesRefused = false
  @ObservationIgnored let feature: CleanupFeature
  @ObservationIgnored public let pictures: CleanupPictures

  init(_ feature: CleanupFeature) {
    self.feature = feature
    today = feature.ports.today()
    pictures = CleanupPictures(feature.ports.picture)
  }

  public var monthDay: Int { CoreModel.monthDay(today) }
  public var trashEnabled: Bool { feature.ports.trashEnabled() }
  public var isOnline: Bool { feature.reachable }
  var words: CleanupWords { feature.words }

  /// The cards in the web's order, those refused left out.
  public var quickWins: [CleanupQueue] { CleanupQueue.quickWins.filter { cards[$0] != .hidden } }

  /// "Could still free", once every card has answered.
  public var couldFree: Int64? { CleanupCardState.couldFree(CleanupQueue.quickWins.map { cards[$0] ?? .loading }) }

  public var todayDay: CleanupDay? { calendar?.day(monthDay) }

  /// The day the card offers: today until it is reviewed, then the next one that is not (owner's request 2026-12-05: a
  /// finished day offered again had to be opened and finished again before the next could be). Today where none is left.
  public var cardDay: Int {
    guard let calendar, calendar.day(monthDay)?.isReviewed == true, let next = calendar.nextUnreviewed(after: monthDay) else {
      return monthDay
    }
    return next
  }

  public var cardIsToday: Bool { cardDay == monthDay }

  /// Loads everything; pulled down, again.
  public func load() async {
    today = feature.ports.today()
    guard feature.reachable else {
      content = .offline
      return
    }
    if content != .ready { content = .loading }
    let support = await feature.ports.support()
    let calendar: CleanupCalendar
    switch support {
    case let .supported(found):
      // The probe's answer may be from another day: the calendar is read again on every visit.
      calendar = (try? await feature.ports.server.calendar()) ?? found
    case .unsupported:
      content = .unsupported
      return
    case .unknown, .unavailable:
      do {
        calendar = try await feature.ports.server.calendar()
      } catch {
        content = .failed
        return
      }
    }
    self.calendar = calendar
    content = .ready
    async let rest: Void = loadRest()
    await loadDay()
    await rest
  }

  /// Today's card: the years, then the busiest one's photos, or every year's when marks are saved for the date.
  public func loadDay() async {
    dayFailed = false
    let server = feature.ports.server, day = cardDay
    do {
      let years = try await server.years(day)
      self.years = years
      let marks = await savedMarks(day)
      var photos: [Int: [CleanupAsset]] = [:]
      for year in CleanupDayPhotos.yearsToLoad(years, hasMarks: marks != nil) {
        photos[year.year] = try await server.photos(day, year: year.year)
      }
      let found = CleanupDayPhotos(years, photos: photos, marks: marks)
      self.day = found
      for asset in found.collage { pictures.thumbnail(asset) }
    } catch {
      dayFailed = true
    }
  }

  private func savedMarks(_ day: Int) async -> CleanupMarks? {
    guard let user = feature.ports.user() else { return nil }
    guard let data = await feature.ports.store.load(CleanupStoreKey.rewind(user: user, monthDay: day)) else { return nil }
    let marks = CleanupMarks(saved: data)
    return marks.isEmpty ? nil : marks
  }

  private func loadRest() async {
    let figures = feature.ports.figures
    for queue in CleanupQueue.quickWins where cards[queue] == nil || cards[queue] == .failed {
      cards[queue] = queue == .duplicates && duplicatesRefused ? .hidden : .loading
    }
    await withTaskGroup(of: Void.self) { group in
      for queue in CleanupQueue.quickWins where cards[queue] != .hidden {
        group.addTask { await self.count(queue, figures) }
      }
      if trashEnabled { group.addTask { await self.loadTrash(figures) } }
    }
  }

  private func count(_ queue: CleanupQueue, _ figures: any CleanupFigures) async {
    do {
      let count = try await figures.count(queue, nil)
      cards[queue] = .loaded(count)
      // An empty queue gets no cover.
      if CleanupQueue.withCover.contains(queue), count.count > 0, let cover = try? await figures.cover(queue) {
        covers[queue] = cover
        pictures.thumbnail(cover)
      }
    } catch {
      let state = CleanupCardState(error)
      if state == .hidden, queue == .duplicates { duplicatesRefused = true }
      cards[queue] = state
    }
  }

  private func loadTrash(_ figures: any CleanupFigures) async { trash = try? await figures.trash() }

  /// For good: asked first by the screen. The trash shows empty only once the server says it is.
  public func emptyTrash() async {
    guard feature.reachable, !emptying else {
      feature.hooks.say(feature.strings(S.action_offline), nil)
      return
    }
    emptying = true
    defer { emptying = false }
    do {
      try await feature.ports.figures.emptyTrash()
      let count = trash?.count ?? 0
      trash = CleanupCount(count: 0, bytes: 0)
      feature.hooks.say(feature.strings(S.permanently_deleted_assets_count, ["count": .number(count)]), nil)
      feature.hooks.changed()
    } catch {
      feature.hooks.say(feature.strings(S.action_failed), nil)
    }
  }

  // MARK: Words

  /// "5-day streak · 61 of 366 days reviewed"
  public var progress: String? {
    calendar.map {
      "\(feature.strings(S.cleanup_streak, ["count": .text(words.number($0.streak))])) · "
        + feature.strings(S.cleanup_days_reviewed, ["count": .text(words.number($0.daysReviewed))])
    }
  }

  public func countLine(_ queue: CleanupQueue) -> String? {
    guard case let .loaded(count) = cards[queue] else { return nil }
    if count.count == 0 { return feature.strings(S.cleanup_all_clear) }
    let bytes = wholeBytes(count.bytes)
    return words.count(queue, count) + (bytes > 0 ? " · −\(words.size(bytes))" : "")
  }
}

extension CleanupDayPhotos {
  /// "5 photos from 2 years", "About 3 minutes. 2019 in Lisbon has the most." as the today card and the day sheet say it.
  func lines(_ years: [CleanupYear], _ tr: Strings) -> (count: String, estimate: String?) {
    let photos = years.reduce(0) { $0 + $1.count }
    let count = tr(S.cleanup_banner_photos_years, ["photos": .number(photos), "years": .number(years.count)])
    var parts: [String] = []
    if let minutes = rewindMinutes(photos: photos) { parts.append(tr(S.cleanup_banner_estimate, ["minutes": .number(minutes)])) }
    if let busiest = busiestYear(years) {
      let year = Argument.text("\(busiest.year)")
      parts.append(city.map { tr(S.cleanup_banner_busiest_city, ["year": year, "city": .text($0)]) }
        ?? tr(S.cleanup_banner_busiest, ["year": year]))
    }
    return (count, parts.isEmpty ? nil : parts.joined(separator: " "))
  }
}
