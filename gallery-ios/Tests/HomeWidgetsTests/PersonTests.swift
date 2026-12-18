import CoreGraphics
import CoreModel
import Foundation
import Testing
@testable import HomeWidgets

/// The person widget (`specs/2026-12-15-native-widgets-design.md`, "6. Person"): what the app writes for it, its face, when it is
/// drawn again, and when a birthday falls. What each size shows is the shared cases' (`fixtures/widgets/person.json`).
@Suite(.timeLimit(.minutes(1)))
struct PersonTests {
  private let now: Int64 = 1_800_000_000_000
  private var date: Date { Date(timeIntervalSince1970: Double(now) / 1000) }
  private let mia = id(70), family = id(80), tom = id(71)
  private var spaceTom: ShelfKey { .spacePerson(space: family, person: tom) }

  private func library() -> FakeLibrary {
    let library = FakeLibrary()
    library.state.withLock { state in
      state.collections = [
        ShelfCollection(identity: "person:\(mia)", name: "Mia", family: .person),
        ShelfCollection(identity: spaceTom.name, name: "Tom", family: .person, section: "Family"),
      ]
    }
    return library
  }

  private var berlin: Calendar {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "Europe/Berlin")!
    return calendar
  }

  /// Given a person widget set to someone, when the app writes, then their facts hold the name, count, birth date and this
  /// week's count, their newest four photos that may be shown (never a locked one or a video), each opening within the person,
  /// and their face's picture; the medium widget draws them.
  @Test func aPersonWidgetsFactsAndFaceAreWritten() async throws {
    try await withFolder { folder in
      let library = library()
      let recent = [ShelfCandidate(id: id(1), visibility: .locked), ShelfCandidate(id: id(2), isImage: false)]
        + (3...8).map { ShelfCandidate(id: id($0), isOwn: $0 != 3) }
      library.setPerson(.person(mia), ShelfPerson(
        facts: ShelfFacts(name: "Mia", count: 342, birthDate: "2023-01-09", addedThisWeek: 12), recent: recent, faceVersion: 5
      ))
      try folder.wish(.person(mia), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let facts = try #require(folder.shelf()?.facts["person:\(mia)"])
      #expect(facts.name == "Mia" && facts.count == 342 && facts.birthDate == "2023-01-09" && facts.addedThisWeek == 12)
      #expect(facts.recent?.map(\.id) == (3...6).map(id))
      #expect(facts.recent?.first?.link.path == "asset?id=\(id(3))&in=person:\(mia)")
      let face = try #require(facts.face)
      #expect(FileManager.default.fileExists(atPath: folder.url.appendingPathComponent(face).path))
      #expect(library.faces == ["person:\(mia)"])
      let plan = WidgetPlanner.person(.person(mia), family: "systemMedium", shelf: folder.contents(), now: date, calendar: berlin)
      #expect(plan.message == nil && plan.face == face && plan.photos.map(\.id) == [id(3), id(4)])
      #expect(plan.link?.path == "people?id=\(mia)")
    }
  }

  /// Without a person widget placed (the library names nobody), nothing of it is written: no facts, no face fetched.
  @Test func withoutAPersonWidgetNothingIsWritten() async throws {
    try await withFolder { folder in
      let library = library()
      try folder.wish(.person(mia), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(folder.shelf()?.facts["person:\(mia)"] == nil)
      #expect(library.faces.isEmpty)
      #expect(WidgetPlanner.person(.person(mia), family: "systemSmall", shelf: folder.contents(), now: date, calendar: berlin).message == .waiting)
    }
  }

  /// Somebody of a Space: their face is asked for as the Space's person (the Space's endpoint), and a tap opens them in the Space.
  @Test func aSpacePersonsFaceIsTheSpaces() async throws {
    try await withFolder { folder in
      let library = library()
      library.setPerson(spaceTom, ShelfPerson(facts: ShelfFacts(name: "Tom", count: 41), recent: [ShelfCandidate(id: id(9), isOwn: false)]))
      try folder.wish(spaceTom.source, now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      #expect(library.faces == [spaceTom.name])
      let plan = WidgetPlanner.person(spaceTom.source, family: "systemSmall", shelf: folder.contents(), now: date, calendar: berlin)
      #expect(plan.link?.path == "people?id=\(tom)&space=\(family)" && plan.face != nil && plan.backdrop?.id == id(9))
    }
  }

  /// The face is fetched again only when it changed; one that cannot be fetched keeps the one there was.
  @Test func theFaceIsFetchedAgainOnlyWhenItChanged() async throws {
    try await withFolder { folder in
      let library = library()
      let person = ShelfPerson(facts: ShelfFacts(name: "Mia", count: 1), recent: [ShelfCandidate(id: id(3))], faceVersion: 1)
      library.setPerson(.person(mia), person)
      try folder.wish(.person(mia), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      let first = folder.shelf()?.facts["person:\(mia)"]?.face
      try await keeper.commit(keeper.prepare(library))
      #expect(library.faces.count == 1 && folder.shelf()?.facts["person:\(mia)"]?.face == first)
      var changed = person
      changed.faceVersion = 2
      library.setPerson(.person(mia), changed)
      library.state.withLock { $0.failingFaces = ["person:\(mia)"] }
      try await keeper.commit(keeper.prepare(library))
      #expect(library.faces.count == 2 && folder.shelf()?.facts["person:\(mia)"]?.face == first)
      library.state.withLock { $0.failingFaces = [] }
      try await keeper.commit(keeper.prepare(library))
      let second = try #require(folder.shelf()?.facts["person:\(mia)"]?.face)
      #expect(library.faces.count == 3 && second != first)
      #expect(FileManager.default.fileExists(atPath: folder.url.appendingPathComponent(second).path))
    }
  }

  /// A photo of them locked since is swept; a face that is not a plain file name is never read.
  @Test func aRecentPhotoThatMayNotBeShownLeaves() async throws {
    try await withFolder { folder in
      let library = library()
      library.setPerson(.person(mia), ShelfPerson(facts: ShelfFacts(name: "Mia"), recent: [ShelfCandidate(id: id(3)), ShelfCandidate(id: id(4))]))
      try folder.wish(.person(mia), now: now)
      let keeper = ShelfKeeper(folder) { [now] in now }
      try await keeper.commit(keeper.prepare(library))
      library.change(ShelfCandidate(id: id(3), visibility: .locked))
      #expect(try await keeper.sweep(library))
      #expect(folder.shelf()?.facts["person:\(mia)"]?.recent?.map(\.id) == [id(4)])
      var shelf = try #require(folder.shelf())
      shelf.facts["person:\(mia)"]?.face = "../secret.jpg"
      try folder.write(shelf)
      guard case let .ready(read) = folder.contents() else { Issue.record("not ready"); return }
      #expect(read.facts["person:\(mia)"]?.face == nil)
    }
  }

  /// A write reloads the person widget when the facts change.
  @Test func thePersonWidgetReloadsWhenItsFactsChange() {
    let base = Shelf(writtenAt: now, account: "a", collections: [ShelfCollection(identity: "person:\(mia)", name: "Mia", family: .person)])
    var changed = base
    changed.facts["person:\(mia)"] = ShelfFacts(addedThisWeek: 3)
    #expect(WidgetKinds.changed(base, changed).contains(WidgetKinds.person))
    #expect(changed.files.isEmpty)
    changed.facts["person:\(mia)"]?.face = "face.jpg"
    #expect(changed.files == ["face.jpg"])
  }

  // MARK: The birthday

  private func at(_ text: String) -> Date { try! Date.ISO8601FormatStyle(timeZone: TimeZone(identifier: "Europe/Berlin")!).parse(text) }

  /// Six days ahead is close, seven is not: a weekday then names one day only. The days are the local calendar's.
  @Test func aBirthdayIsCloseFromSixDaysAhead() throws {
    let six = try #require(PersonBirthday.next("2000-01-13", now: at("2027-01-07T00:00:00+01:00"), calendar: berlin))
    #expect(six.days == 6 && six.isClose && six.age == 27 && six.date == at("2027-01-13T00:00:00+01:00"))
    let seven = try #require(PersonBirthday.next("2000-01-13", now: at("2027-01-06T23:59:59+01:00"), calendar: berlin))
    #expect(seven.days == 7 && !seven.isClose)
  }

  /// 29 February falls on 28 February in a year that is not a leap year, and on itself in one that is.
  @Test func aLeapDayBirthdayFallsOnThe28thInOtherYears() throws {
    let plain = try #require(PersonBirthday.next("2020-02-29", now: at("2027-02-25T12:00:00+01:00"), calendar: berlin))
    #expect(plain.date == at("2027-02-28T00:00:00+01:00") && plain.days == 3 && plain.age == 7)
    let leap = try #require(PersonBirthday.next("2020-02-29", now: at("2028-02-25T12:00:00+01:00"), calendar: berlin))
    #expect(leap.date == at("2028-02-29T00:00:00+01:00") && leap.days == 4 && leap.age == 8)
  }

  /// Without a birth year there is no age; a birth today is no birthday; what is not a date is none.
  @Test func noYearNoAgeAndABirthTodayIsNone() throws {
    let noYear = try #require(PersonBirthday.next("--01-08", now: at("2027-01-06T10:00:00+01:00"), calendar: berlin))
    #expect(noYear.age == nil && noYear.days == 2)
    #expect(PersonBirthday.next("2027-01-06", now: at("2027-01-06T10:00:00+01:00"), calendar: berlin) == nil)
    #expect(PersonBirthday.next("January", now: at("2027-01-06T10:00:00+01:00"), calendar: berlin) == nil)
    #expect(PersonBirthday.next("2000-02-30", now: at("2027-01-06T10:00:00+01:00"), calendar: berlin) == nil)
  }
}
