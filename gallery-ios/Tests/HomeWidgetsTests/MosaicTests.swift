import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// Album or Space mosaic (`specs/2026-12-15-native-widgets-design.md`, "5. Album or Space mosaic"): what the app writes for it,
/// when it is drawn again, and how its day is named. What each size shows is the shared cases' (`fixtures/widgets/mosaic.json`).
@Suite(.timeLimit(.minutes(1)))
struct MosaicTests {
  private let now: Int64 = 1_800_000_000_000
  private var date: Date { Date(timeIntervalSince1970: Double(now) / 1000) }
  private let album = id(50), space = id(60)

  private func library() -> FakeLibrary {
    let library = FakeLibrary()
    library.state.withLock { state in
      state.collections = [
        ShelfCollection(identity: "album:\(album)", name: "Lisbon 2024", family: .album),
        ShelfCollection(identity: "space:\(space)", name: "Wedding 2026", family: .space),
      ]
      state.facts["album:\(album)"] = ShelfFacts(name: "Lisbon 2024", count: 214)
    }
    return library
  }

  /// Given a mosaic set to an album, when the app writes, then the album's facts hold its name, count and nine newest photos by
  /// upload, in that order, each opening within the album, with their pictures on the shelf.
  @Test func anAlbumsNewestNineAreWrittenInOrder() async throws {
    try await withFolder { folder in
      let library = library()
      library.setNewest(.album(album), (1...12).map { ShelfCandidate(id: id(100 + $0), visibility: $0 == 2 ? .archive : .timeline) })
      try folder.wish(.album(album), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let facts = try #require(folder.shelf()?.facts["album:\(album)"])
      #expect(facts.name == "Lisbon 2024" && facts.count == 214)
      #expect(facts.newest?.map(\.id) == (1...9).map { id(100 + $0) })
      #expect(facts.newest?.first?.link.path == "asset?id=\(id(101))&in=album:\(album)")
      #expect(facts.newest?.allSatisfy { folder.picture($0).map { FileManager.default.fileExists(atPath: $0.path) } == true } == true)
      let plan = WidgetPlanner.mosaic(.album(album), family: "systemMedium", shelf: folder.contents(), now: date)
      #expect(plan.message == nil && plan.cells.map(\.photo.id) == (1...5).map { id(100 + $0) })
    }
  }

  /// Without a mosaic placed (the library names no newest), nothing of it is written: no list, no pictures.
  @Test func withoutAMosaicNoNewestIsWritten() async throws {
    try await withFolder { folder in
      let library = library()
      try folder.wish(.album(album), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.facts["album:\(album)"]?.newest == nil)
      #expect(library.fetched.isEmpty)
      #expect(WidgetPlanner.mosaic(.album(album), family: "systemSmall", shelf: folder.contents(), now: date).message == .waiting)
    }
  }

  /// Given a mosaic set to a Space, the Space's pulse facts (who added last, its recent photos) stay and its newest are added:
  /// the large mosaic shows the recent first, then the newest, never one twice, and names who added last.
  @Test func aSpaceKeepsItsPulseFactsAndAddsItsNewest() async throws {
    try await withFolder { folder in
      let library = library()
      let recent = (1...4).map { ShelfCandidate(id: id(200 + $0), isOwn: false) }
      library.state.withLock { state in
        let facts = ShelfFacts(
          name: "Wedding 2026", color: "purple", count: 612, newCount: 41, lastContributor: ShelfContributor(id: id(90), name: "Ana"),
          lastActivityAt: now - 86_400_000
        )
        state.pulse = [ShelfPulseSpace(space: space, facts: facts, recent: recent)]
        for photo in recent {
          state.now[photo.id] = photo
          state.members["space:\(space)", default: []].insert(photo.id)
        }
      }
      library.setNewest(.space(space), [ShelfCandidate(id: id(202), isOwn: false)] + (1...8).map { ShelfCandidate(id: id(300 + $0)) })
      try folder.wish(.space(space), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let facts = try #require(folder.shelf()?.facts["space:\(space)"])
      #expect(facts.lastContributor?.name == "Ana" && facts.recent?.count == 4 && facts.newest?.count == 9)
      let plan = WidgetPlanner.mosaic(.space(space), family: "systemLarge", shelf: folder.contents(), now: date)
      #expect(plan.cells.map(\.photo.id) == [201, 202, 203, 204, 301, 302, 303, 304, 305].map(id))
      #expect(plan.detail == WidgetSaying("widget_mosaic_added_by", ["name": .text("Ana"), "day": .day(now - 86_400_000)]))
      #expect(plan.count == 612 && plan.link == .space(space))
    }
  }

  /// A newest photo that may not be shown (locked) is never written, and a sweep takes off one hidden since.
  @Test func aPhotoThatMayNotBeShownLeavesTheMosaic() async throws {
    try await withFolder { folder in
      let library = library()
      library.setNewest(.album(album), [ShelfCandidate(id: id(1), visibility: .locked), ShelfCandidate(id: id(2)), ShelfCandidate(id: id(3))])
      try folder.wish(.album(album), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.facts["album:\(album)"]?.newest?.map(\.id) == [id(2), id(3)])
      library.change(ShelfCandidate(id: id(2), visibility: .hidden))
      #expect(try await keeper.sweep(library))
      #expect(folder.shelf()?.facts["album:\(album)"]?.newest?.map(\.id) == [id(3)])
    }
  }

  /// A write reloads the mosaic when the facts or the collections change; a photo set alone does not.
  @Test func mosaicReloadsWhenItsFactsChange() {
    let base = Shelf(writtenAt: now, account: "a", collections: [ShelfCollection(album: ShelfAlbum(id: album, name: "Lisbon"))])
    var newest = base
    newest.facts["album:\(album)"] = ShelfFacts(newest: [ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))])
    #expect(WidgetKinds.changed(base, newest).contains(WidgetKinds.mosaic))
    var photos = base
    photos[.album(album)] = ShelfSet([ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))])
    #expect(!WidgetKinds.changed(base, photos).contains(WidgetKinds.mosaic))
  }

  // MARK: The day

  private var berlin: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "Europe/Berlin")!
    return calendar
  }

  private func at(_ text: String) -> Date {
    let style = Date.ISO8601FormatStyle(timeZone: TimeZone(identifier: "Europe/Berlin")!)
    return try! style.parse(text)
  }

  private func millis(_ date: Date) -> Int64 { Int64(date.timeIntervalSince1970 * 1000) }

  /// The day is the local calendar's, not 24 hours: a second before midnight is yesterday, midnight itself today.
  @Test func theDayTurnsAtLocalMidnight() {
    let now = at("2027-01-15T00:00:01+01:00")
    #expect(WidgetDay.name(millis(at("2027-01-14T23:59:59+01:00")), now: now, calendar: berlin) == .yesterday)
    #expect(WidgetDay.name(millis(at("2027-01-15T00:00:00+01:00")), now: now, calendar: berlin) == .today)
  }

  /// Within the week, the weekday; a week ago or more, the date; a time ahead of the clock (another device's) is today.
  @Test func aDayWithinTheWeekIsItsWeekdayThenTheDate() {
    let now = at("2027-01-15T12:00:00+01:00")
    let tuesday = at("2027-01-12T09:00:00+01:00"), lastFriday = at("2027-01-08T23:00:00+01:00"), saturday = at("2027-01-09T00:30:00+01:00")
    #expect(WidgetDay.name(millis(tuesday), now: now, calendar: berlin) == .weekday(tuesday))
    #expect(WidgetDay.name(millis(saturday), now: now, calendar: berlin) == .weekday(saturday))
    #expect(WidgetDay.name(millis(lastFriday), now: now, calendar: berlin) == .date(lastFriday))
    #expect(WidgetDay.name(millis(now) + 60_000, now: now, calendar: berlin) == .today)
  }
}
