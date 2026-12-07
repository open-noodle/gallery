import Foundation
import Testing
@testable import CoreModel

/// People (22): Android's `PeopleTest` case for case, and Flutter's thumbnail, filter and face recognition rules.
struct PeopleTests {
  static func id(_ word: String) -> RemoteId {
    var h: UInt64 = 1469598103934665603
    for b in word.utf8 { h = (h ^ UInt64(b)) &* 1099511628211 }
    return RemoteId(high: h, low: UInt64(word.utf8.count))
  }

  static func person(
    _ name: String, _ key: String? = nil, photos: Int? = nil, pet: Bool = false, space: RemoteId? = nil, favorite: Bool = false
  ) -> Person {
    Person(PersonRef(id(key ?? name), space: space), name: name, photos: photos, isFavorite: favorite, isPet: pet)
  }

  // MARK: ages and days

  @Test func anAgeIsInMonthsThenAYearAndMonthsThenYears() {
    let born = BirthDay(year: 2020, month: 3, day: 15)
    func at(_ y: Int, _ m: Int, _ d: Int) -> PersonAge? { ageAt(born, on: BirthDay(year: y, month: m, day: d)) }
    #expect(at(2020, 3, 15) == .months(0))
    #expect(at(2020, 4, 14) == .months(0))
    #expect(at(2020, 4, 15) == .months(1))
    #expect(at(2021, 3, 14) == .months(11))
    #expect(at(2021, 3, 15) == .years(1))
    #expect(at(2021, 4, 15) == .yearAndMonths(1))
    #expect(at(2022, 3, 14) == .yearAndMonths(11))
    #expect(at(2022, 3, 15) == .years(2))
    #expect(at(2056, 3, 14) == .years(35))
    #expect(at(2020, 3, 14) == nil, "not born yet")
  }

  @Test func aDayIsTheServersWhateverTheZone() {
    #expect(BirthDay(wire: "1990-04-21")?.wire == "1990-04-21")
    #expect(BirthDay(wire: "1990-04-21T00:00:00.000Z") == BirthDay(year: 1990, month: 4, day: 21))
    #expect(BirthDay(wire: "21.04.1990") == nil)
    #expect(BirthDay(wire: "1990-13-01") == nil)
    // What the sync stores: midnight UTC.
    #expect(BirthDay(utcMillis: 640_656_000_000) == BirthDay(year: 1990, month: 4, day: 21))
    #expect(BirthDay(year: 7, month: 1, day: 2).wire == "0007-01-02", "digits by hand, padded")
  }

  // MARK: finding and naming

  @Test func aNameIsFoundWhateverItsAccentsAndCaseAndAnEmptySearchIsNone() {
    let people = [Self.person("Zoë"), Self.person("Łukasz"), Self.person("Ann")]
    #expect(peopleMatching(people, "zoe").map(\.name) == ["Zoë"])
    #expect(peopleMatching(people, "LUK").map(\.name) == ["Łukasz"])
    #expect(peopleMatching(people, "  ").count == 3)
    #expect(peopleMatching(people, "x").isEmpty)
  }

  @Test func aFilterNamesTheProfileAndATokenIsReadBack() {
    let own = PersonRef(Self.id("a")), spaced = PersonRef(Self.id("a"), space: Self.id("s"))
    #expect(own.filterId == "person:\(Self.id("a"))")
    #expect(spaced.filterId == "space-person:\(Self.id("a"))")
    #expect(personRef(filterId: spaced.filterId, space: Self.id("s")) == spaced)
    #expect(personRef(filterId: own.filterId) == own)
    #expect(personRef(filterId: Self.id("a").description) == own, "a bare id is the owner's")
    // person_thumbnail_url_test: a space token without its space falls back to the owner endpoint.
    #expect(personRef(filterId: spaced.filterId, space: nil) == own)
    #expect(personRef(filterId: "person:nonsense") == nil)
  }

  /// `person_thumbnail_url_test`: a space's person to the membership-gated endpoint, everybody else to the owner's.
  @Test func aFaceIsAskedOfItsProfilesEndpoint() {
    let a = Self.id("a"), s = Self.id("s")
    #expect(PersonRef(a).thumbnailPath == ["people", a.description, "thumbnail"])
    #expect(PersonRef(a, space: s).thumbnailPath == ["shared-spaces", s.description, "people", a.description, "thumbnail"])
  }

  /// The rule that decides where an edit goes. Breaking it (`.own(id)` for both) fails here and in `PeopleCallsTests`.
  @Test func aSpacesPersonIsNeverWrittenToTheOwnerEndpoint() {
    let a = Self.id("a"), s = Self.id("s")
    #expect(PersonRef(a).write == .own(a))
    #expect(PersonRef(a, space: s).write == .space(s, a))
  }

  /// `space_face_recognition_test`: only an explicit off hides a space's people.
  @Test func aSpaceShowsItsPeopleUnlessRecognitionIsTurnedOff() {
    #expect(spacePeopleVisible(faceRecognition: true))
    #expect(!spacePeopleVisible(faceRecognition: false))
    #expect(spacePeopleVisible(faceRecognition: nil))
  }

  @Test func aFiltersWordIsTheServers() {
    #expect(PeopleFilter.all.wire == nil)
    #expect(PeopleFilter.people.wire == "person")
    #expect(PeopleFilter.pets.wire == "pet")
  }

  // MARK: which list is shown

  private let offline = AppError.unreachable

  private func list(
    _ value: [Person]? = nil, error: AppError? = nil, own: [Person]? = nil, filter: PeopleFilter = .all,
    everybody: [Person]? = nil, space: RemoteId? = nil, refreshing: Bool = false, edits: [PersonRef: PersonEdit] = [:],
    readAt: Int64 = 100
  ) -> PeopleList {
    peopleList(
      space: space, query: PeopleQuery(filter: filter),
      server: ServerSaid(value, readAt: value.map { _ in readAt }, isRefreshing: refreshing, error: error),
      everybody: ServerSaid(everybody, readAt: everybody.map { _ in 50 }), own: own, edits: edits)
  }

  @Test func whatTheServerSaidCountsHoweverOldWhetherOrNotItCanBeAsked() {
    for error in [nil, offline] {
      for filter in PeopleFilter.allCases {
        for space in [nil, Self.id("space")] {
          let shown = list(
            [Self.person("Ben", photos: 1), Self.person("Ann", photos: 2)], error: error, own: [Self.person("Own")], filter: filter,
            space: space)
          #expect(shown.people.map(\.name) == ["Ann", "Ben"])
          #expect(shown.origin == .server && shown.readAt == 100 && (shown.error == nil) == (error == nil))
          #expect(!shown.isMissing)
        }
      }
    }
    #expect(list([], error: offline, own: [Self.person("Own")]).origin == .server, "also that there is nobody")
  }

  @Test func beforeItEverAnsweredTheViewersOwnAreShown() {
    for error in [nil, offline] {
      let shown = list(error: error, own: [Self.person("B", photos: 1), Self.person("A", photos: 3)])
      #expect(shown.people.map(\.name) == ["A", "B"])
      #expect(shown.origin == .device && shown.readAt == nil)
    }
    #expect(list(own: [], refreshing: true).origin == .nowhere, "an empty page is not shown before it answers")
    #expect(list(error: offline, own: []).origin == .device, "and is the truth when it does not")
  }

  @Test func underAFilterTheViewersOwnShowOnlyWhenTheServerCannotBeAsked() {
    for filter in [PeopleFilter.people, .pets] {
      let own = [Self.person("Own")]
      #expect(list(own: own, filter: filter, refreshing: true).origin == .nowhere)
      #expect(list(error: offline, own: own, filter: filter).people.map(\.name) == ["Own"])
      let known = [Self.person("Rex", pet: true), Self.person("Ann")]
      let shown = list(error: offline, own: own, filter: filter, everybody: known)
      #expect(shown.people.map(\.name) == (filter == .pets ? ["Rex"] : ["Ann"]))
      #expect(shown.origin == .server && shown.readAt == 50, "as old as that list")
      let none = known.filter { $0.isPet != (filter == .pets) }
      #expect(list(error: offline, own: own, filter: filter, everybody: none).people.map(\.name) == ["Own"], "no pets is not nobody")
    }
  }

  @Test func aSpaceWhosePeopleAreNotSyncedHereHasNoListButTheServersAndIsMissingWithoutIt() {
    for filter in PeopleFilter.allCases {
      let shown = list(error: offline, own: nil, filter: filter, space: Self.id("s"))
      #expect(shown.origin == .nowhere && shown.isMissing)
      #expect(!list(error: offline, space: Self.id("s"), refreshing: true).isMissing, "not while it is asked")
      #expect(!list(space: Self.id("s")).isMissing)
    }
  }

  /// Gallery 1379 (row 22.5): as the viewer's own do.
  @Test func aSpacesPeopleSyncedHereShowBeforeTheServerAnswers() {
    let space = Self.id("space")
    let synced = [Self.person("B", photos: 1, space: space), Self.person("A", photos: 3, space: space)]
    for error in [nil, offline] {
      let shown = list(error: error, own: synced, space: space)
      #expect(shown.people.map(\.name) == ["A", "B"])
      #expect(shown.origin == .device && shown.readAt == nil)
    }
    #expect(list(own: [], space: space, refreshing: true).origin == .nowhere, "an empty page is not shown before it answers")
    #expect(list(error: offline, own: [], space: space).origin == .device, "and is the truth when it does not")
    #expect(list([Self.person("Ann", space: space)], own: synced, space: space).people.map(\.name) == ["Ann"], "what the server said counts")
  }

  /// The copy of the server's last answer is older than what was synced since; the server's new answer is newer than both.
  @Test func aSpacesPeopleSyncedHereShowOverTheCopyOfTheServersLastAnswerButNotOverANewOne() {
    let space = Self.id("space")
    let synced = [Self.person("Synced", space: space)]
    func kept(own: [Person]?, error: AppError? = nil, filter: PeopleFilter = .all) -> PeopleList {
      peopleList(
        space: space, query: PeopleQuery(filter: filter),
        server: ServerSaid([Self.person("Kept", space: space)], readAt: 10, isRefreshing: error == nil, error: error, isKept: true),
        everybody: nil, own: own)
    }
    for error in [nil, offline] {
      #expect(kept(own: synced, error: error).people.map(\.name) == ["Synced"])
      #expect(kept(own: synced, error: error).origin == .device)
      #expect(kept(own: nil, error: error).people.map(\.name) == ["Kept"], "not synced here: the copy, as before")
    }
    #expect(kept(own: []).people.map(\.name) == ["Kept"], "an empty page is not shown before the server answers")
    #expect(kept(own: [], error: offline).people.isEmpty, "and is the truth when it cannot")
    for filter in [PeopleFilter.people, .pets] {
      #expect(kept(own: synced, filter: filter).people.map(\.name) == ["Kept"], "under a filter the server's last word counts")
    }
    let fresh = peopleList(
      space: space, query: PeopleQuery(), server: ServerSaid([Self.person("New", space: space)], readAt: 20), everybody: nil, own: synced)
    #expect(fresh.people.map(\.name) == ["New"] && fresh.origin == .server)
    #expect(list([Self.person("Mine")], own: [Self.person("Own")]).people.map(\.name) == ["Mine"])
  }

  @Test func underAFilterASpacesSyncedPeopleAreShownOnlyWhenTheServerCannotBeAskedAndAreToldApartByKind() {
    let space = Self.id("space")
    let synced = [Self.person("Ann", space: space), Self.person("Rex", pet: true, space: space)]
    for filter in [PeopleFilter.people, .pets] {
      #expect(list(own: synced, filter: filter, space: space, refreshing: true).origin == .nowhere)
      let shown = list(error: offline, own: synced, filter: filter, space: space)
      #expect(shown.people.map(\.name) == (filter == .pets ? ["Rex"] : ["Ann"]))
      #expect(shown.origin == .device)
      let known = [Self.person("Bella", space: space), Self.person("Tom", pet: true, space: space)]
      let told = list(error: offline, own: synced, filter: filter, everybody: known, space: space)
      #expect(told.people.map(\.name) == (filter == .pets ? ["Tom"] : ["Bella"]), "the space's own list, as known, first")
    }
  }

  @Test func whatTheServerConfirmedShowsUntilAListIsReadAfterIt() {
    let space = Self.id("space")
    let people = [Self.person("Ann", space: space), Self.person("Ann of mine", "Ann")]
    let ref = PersonRef(Self.id("Ann"), space: space)
    let edit = [ref: PersonEdit(at: 120, name: "Anna").then(PersonEdit(at: 130, birthDate: BirthDay(year: 1990, month: 1, day: 2)))]
    let before = list(people, edits: edit, readAt: 100)
    #expect(Set(before.people.map(\.name)) == ["Anna", "Ann of mine"])
    #expect(before.people.first { $0.name == "Anna" }?.birthDate == BirthDay(year: 1990, month: 1, day: 2))
    #expect(before.people.first { $0.name == "Ann of mine" }?.birthDate == nil, "the same id in another profile is another")
    #expect(Set(list(people, edits: edit, readAt: 131).people.map(\.name)) == ["Ann", "Ann of mine"])
  }

  /// `people_service_test`: favorites are a tier before the sort, never a choice.
  @Test func favoritesComeFirstWhateverTheSort() {
    let people = [Self.person("Zed", photos: 1, favorite: true), Self.person("Amy", photos: 9)]
    for sort in PeopleSort.allCases {
      let shown = peopleList(
        space: nil, query: PeopleQuery(sort: sort), server: ServerSaid(people, readAt: 1), everybody: nil, own: nil)
      #expect(shown.people.map(\.name) == ["Zed", "Amy"])
    }
  }
}
