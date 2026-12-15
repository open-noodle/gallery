import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// The Birthdays widget (`specs/2026-12-15-native-widgets-design.md`, "7. Birthdays"): what the app writes for it, the faces, the
/// sweep of a Space left, and when it is drawn again. What each size shows is the shared cases' (`fixtures/widgets/birthdays.json`).
@Suite(.timeLimit(.minutes(1)))
struct BirthdaysTests {
  /// 2026-12-15 10:00 in Berlin.
  private let now: Int64 = 1_797_325_200_000
  private var date: Date { Date(timeIntervalSince1970: Double(now) / 1000) }
  private let family = id(80), climbing = id(81), left = id(89)

  private var berlin: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "Europe/Berlin")!
    return calendar
  }

  private func person(_ n: Int, _ name: String, _ birth: String, space: RemoteId? = nil, favorite: Bool = false, pet: Bool = false)
    -> ShelfBirthdayPerson
  {
    let identity = space.map { WidgetSource.spacePerson(space: $0, person: id(n)).identity } ?? WidgetSource.person(id(n)).identity
    return ShelfBirthdayPerson(
      birthday: ShelfBirthday(
        identity: identity, name: name, birthDate: birth, spaceName: space == nil ? nil : "Family", isPet: pet ? true : nil,
        isFavorite: favorite ? true : nil
      ),
      faceVersion: Int64(n)
    )
  }

  private func library() -> FakeLibrary {
    let library = FakeLibrary()
    library.state.withLock { state in
      state.collections = [
        ShelfCollection(identity: "space:\(family)", name: "Family", family: .space),
        ShelfCollection(identity: "space:\(climbing)", name: "Climbing crew", family: .space),
      ]
    }
    return library
  }

  /// Given a Birthdays widget set to everyone, when the app writes, then the list holds those with a birth date, soonest first
  /// by the local day (today before tomorrow before a year away), each with their face; the widget then draws today's.
  @Test func everyonesBirthdaysAreWrittenSoonestFirstWithTheirFaces() async throws {
    try await withFolder { folder in
      let library = library()
      library.state.withLock { state in
        state.birthdays["birthdays"] = [
          person(1, "Ana", "1988-12-22"), person(2, "Mia", "2022-12-15", space: family), person(3, "Tom", "1991-12-16", favorite: true),
          person(4, "Eve", "1979-12-14"), person(5, "Rex", "2018-12-28", pet: true), person(6, "Odd", "not a date"),
        ]
      }
      try folder.wish(.birthdays(nil), now: now)
      let keeper = ShelfKeeper(folder, calendar: berlin) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let list = try #require(folder.shelf()?.birthdays["birthdays"])
      #expect(list.map(\.name) == ["Mia", "Tom", "Ana", "Rex", "Eve"])
      #expect(list.allSatisfy { $0.face.map { FileManager.default.fileExists(atPath: folder.url.appendingPathComponent($0).path) } == true })
      #expect(list[0].spaceName == "Family" && list[1].isFavorite == true && list[3].isPet == true)
      let plan = WidgetPlanner.birthdays(.birthdays(nil), family: "systemSmall", shelf: folder.contents(), now: date, calendar: berlin)
      #expect(plan.rows.map(\.name) == ["Mia"] && plan.rows.first?.face == list[0].face)
      #expect(plan.rows.first?.link.path == "people?id=\(id(2))&space=\(family)")
    }
  }

  /// Without a Birthdays widget placed (the library names nobody), nothing is written and no face fetched.
  @Test func withoutABirthdaysWidgetNothingIsWritten() async throws {
    try await withFolder { folder in
      let library = library()
      try folder.wish(.birthdays(nil), now: now)
      let keeper = ShelfKeeper(folder, calendar: berlin) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.birthdays.isEmpty == true)
      #expect(library.faces.isEmpty)
    }
  }

  /// Favourites read everyone's list; one Space has its own, asked for only while that Space is still the viewer's.
  @Test func favoritesReadEveryonesListAndASpaceHasItsOwn() async throws {
    try await withFolder { folder in
      let library = library()
      library.state.withLock { state in
        state.birthdays["birthdays"] = [person(3, "Tom", "1991-12-16", favorite: true)]
        state.birthdays["birthdays:space:\(family)"] = [person(2, "Mia", "2022-12-15", space: family)]
        state.birthdays["birthdays:space:\(left)"] = [person(9, "Gone", "2022-12-15", space: left)]
      }
      try folder.wish(.birthdays(.favorites), now: now)
      try folder.wish(.birthdays(.space(family)), now: now - 1)
      try folder.wish(.birthdays(.space(left)), now: now - 2)
      let keeper = ShelfKeeper(folder, calendar: berlin) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let shelf = try #require(folder.shelf())
      #expect(Set(shelf.birthdays.keys) == ["birthdays", "birthdays:space:\(family)"])
      #expect(!library.state.withLock { $0.birthdaysAsked }.contains("birthdays:space:\(left)"))
      let plan = WidgetPlanner.birthdays(.birthdays(.favorites), family: "systemSmall", shelf: .ready(shelf), now: date, calendar: berlin)
      #expect(plan.rows.map(\.name) == ["Tom"])
    }
  }

  /// A list the server did not answer for stays as it was, faces and all; one placed widget's fetch failing loses nothing.
  @Test func aFailedFetchKeepsTheList() async throws {
    try await withFolder { folder in
      let library = library()
      library.state.withLock { $0.birthdays["birthdays"] = [person(2, "Mia", "2022-12-15", space: family)] }
      try folder.wish(.birthdays(nil), now: now)
      let keeper = ShelfKeeper(folder, calendar: berlin) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let before = try #require(folder.shelf()?.birthdays["birthdays"])
      library.state.withLock { $0.failingBirthdays = ["birthdays"] }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.birthdays["birthdays"] == before)
      #expect(before.first?.face.map(folder.has) == true)
    }
  }

  /// A list holds at most `birthdays` people, the soonest, and faces for the first `birthdayFaces` only.
  @Test func aListAndItsFacesAreBounded() async throws {
    try await withFolder { folder in
      let library = library()
      var bounds = ShelfBounds()
      bounds.birthdays = 5
      bounds.birthdayFaces = 2
      library.state.withLock { state in
        state.birthdays["birthdays"] = (1...9).map { person($0, "P\($0)", String(format: "2000-12-%02d", 15 + $0)) }.reversed()
      }
      try folder.wish(.birthdays(nil), now: now)
      let keeper = ShelfKeeper(folder, bounds: bounds, calendar: berlin) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let list = try #require(folder.shelf()?.birthdays["birthdays"])
      #expect(list.map(\.name) == ["P1", "P2", "P3", "P4", "P5"])
      #expect(list.map { $0.face != nil } == [true, true, false, false, false])
      #expect(library.faces.count == 2)
    }
  }

  /// Leaving a Space takes its list off at once, and its people off everyone's: the widget says the Space is not found.
  @Test func aSpaceLeftIsSweptFromTheLists() async throws {
    try await withFolder { folder in
      let library = library()
      library.state.withLock { state in
        state.birthdays["birthdays"] = [person(2, "Mia", "2022-12-15", space: family), person(3, "Tom", "1991-12-16")]
        state.birthdays["birthdays:space:\(family)"] = [person(2, "Mia", "2022-12-15", space: family)]
      }
      try folder.wish(.birthdays(nil), now: now)
      try folder.wish(.birthdays(.space(family)), now: now - 1)
      let keeper = ShelfKeeper(folder, calendar: berlin) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      library.state.withLock { $0.collections = [ShelfCollection(identity: "space:\(climbing)", name: "Climbing crew", family: .space)] }
      #expect(try await keeper.sweep(library))
      let shelf = try #require(folder.shelf())
      #expect(shelf.birthdays["birthdays:space:\(family)"] == nil)
      #expect(shelf.birthdays["birthdays"]?.map(\.name) == ["Tom"])
      let plan = WidgetPlanner.birthdays(.birthdays(.space(family)), family: "systemSmall", shelf: .ready(shelf), now: date, calendar: berlin)
      #expect(plan.message == .spaceMissing)
    }
  }

  /// A birthdays source is wished for like a collection, so that the app knows which lists placed widgets read.
  @Test func birthdaysSourcesAreWishedFor() throws {
    let url = FileManager.default.temporaryDirectory.appendingPathComponent("shelf-\(UUID().uuidString)")
    defer { try? FileManager.default.removeItem(at: url) }
    let folder = ShelfFolder(url)
    try folder.wish(.birthdays(nil), now: now)
    try folder.wish(.birthdays(.space(family)), now: now)
    #expect(Set(folder.wishes().keys) == [.birthdays(nil), .birthdays(.space(family))])
  }

  /// The Birthdays widget is drawn again when its lists or the Spaces change, not for a photo of a set.
  @Test func theBirthdaysWidgetReloadsWhenItsListsChange() {
    let before = Shelf(writtenAt: 1, account: "a")
    var after = before
    after.birthdays["birthdays"] = [ShelfBirthday(identity: "person:\(id(1))", name: "Mia", birthDate: "2022-12-15")]
    #expect(WidgetKinds.changed(before, after).contains(WidgetKinds.birthdays))
    var photos = before
    photos[.all] = ShelfSet([ShelfPhoto(id: id(1), file: "1.jpg", link: .photo(id(1)))])
    #expect(!WidgetKinds.changed(before, photos).contains(WidgetKinds.birthdays))
  }

  /// Each local midnight starts another day: the next entry is there, across a change to summer time too.
  @Test func theNextEntryIsAtLocalMidnightAcrossSummerTime() throws {
    var shelf = Shelf(writtenAt: 1, account: "a")
    shelf.birthdays["birthdays"] = [ShelfBirthday(identity: "person:\(id(1))", name: "Mia", birthDate: "2022-03-30")]
    // 2027-03-28 is the day Berlin moves its clocks forward: 23 hours long.
    let at = try Date.ISO8601FormatStyle(timeZone: TimeZone(identifier: "Europe/Berlin")!).parse("2027-03-28T10:00:00+02:00")
    let plan = WidgetPlanner.birthdays(.birthdays(nil), family: "systemSmall", shelf: .ready(shelf), now: at, calendar: berlin)
    let midnight = try Date.ISO8601FormatStyle(timeZone: TimeZone(identifier: "Europe/Berlin")!).parse("2027-03-29T00:00:00+02:00")
    #expect(plan.next == midnight && plan.reload == .after(midnight))
    #expect(plan.header?.key == "widget_birthdays_title" && plan.quiet)
    let then = WidgetPlanner.birthdays(.birthdays(nil), family: "systemSmall", shelf: .ready(shelf), now: midnight, calendar: berlin)
    #expect(then.header?.key == "widget_birthdays_tomorrow" && then.relevance == nil)
  }
}
