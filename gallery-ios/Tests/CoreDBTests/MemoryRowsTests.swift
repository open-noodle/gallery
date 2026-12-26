import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// `memory_repository_test.dart`, and what the native app asks beyond it.
struct MemoryRowsTests {
  private let today = CalendarDay(year: 2026, month: 5, day: 10)

  private func memory(
    _ world: World, _ name: String, _ photos: String..., type: String = "onThisDay", data: String = #"{"year":2020}"#, at: String = "2020-05-10",
    show: String? = nil, hide: String? = nil, seen: String? = nil, saved: Bool = false, owner: String = "viewer", deleted: Bool = false
  ) async throws {
    func date(_ text: String) -> Int64 { millis(text + "T00:00:00Z") }
    try await world.upsert(
      .memory, world.id(name), 0, deleted ? 1 : nil, world.id(owner), type, data, saved, date(at), seen.map(date), show.map(date), hide.map(date)
    )
    for photo in photos { try await world.upsert(.memoryAsset, world.id(name), world.id(photo)) }
  }

  private func names(_ world: World, _ memories: [Memory]) -> [String] {
    memories.map { memory in
      world.name(memory.id) + ": " + memory.photos.map { photo in photo.id.map { world.name($0) } ?? "?" }.joined(separator: " ")
    }
  }

  private func lane(_ world: World) async throws -> [String] {
    names(world, try await DatabaseMemories(world.db).lane(of: world.session.account, on: today))
  }

  @Test func showsWhatIsForTheDayAndNothingElse() async throws {
    try await world { world in
      try await world.asset("a")
      let cases: [(String, show: String?, hide: String?)] = [
        ("always", nil, nil), ("covering", "2026-05-09", "2026-05-12"), ("first day", "2026-05-10", "2026-05-12"),
        ("last day", "2026-05-01", "2026-05-10"), ("no end", "2026-05-01", nil), ("over", "2026-05-01", "2026-05-09"),
        ("no beginning and over", nil, "2026-05-09"), ("to come", "2026-05-11", "2026-05-12"),
      ]
      for (name, show, hide) in cases { try await memory(world, name, "a", show: show, hide: hide) }
      #expect(Set(try await lane(world)) == ["always: a", "covering: a", "first day: a", "last day: a", "no end: a"])
    }
  }

  @Test func theNewestDayIsFirstAndPhotosAreInTheOrderTheyWereTaken() async throws {
    try await world { world in
      try await world.asset("late", at: "2020-05-10T20:00:00Z")
      try await world.asset("early", at: "2020-05-10T08:00:00Z")
      try await memory(world, "old", "late", "early", at: "2019-05-10")
      try await memory(world, "new", "late", at: "2021-05-10")
      #expect(try await lane(world) == ["new: late", "old: early late"])
    }
  }

  @Test func onlyOfTheViewerAndOnlyPhotosThatTheTimelineShows() async throws {
    try await world { world in
      try await world.asset("shown")
      try await world.asset("locked", visibility: "locked")
      try await world.asset("archived", visibility: "archive")
      try await world.asset("hidden", visibility: "hidden")
      try await world.asset("trashed", deleted: true)
      try await memory(world, "some", "shown", "locked", "archived", "hidden", "trashed", "not here")
      try await memory(world, "none", "locked", "archived", "hidden", "trashed", "not here")
      try await memory(world, "empty")
      try await memory(world, "another's", "shown", owner: "someone")
      try await memory(world, "deleted", "shown", deleted: true)
      #expect(try await lane(world) == ["some: shown"])
      let known = try await DatabaseMemories(world.db).known(["shown", "locked", "archived", "hidden", "trashed", "not here"].map(world.id))
      #expect(known.shown.keys.map(world.name) == ["shown"])
      #expect(Set(known.gone.map(world.name)) == ["locked", "archived", "hidden", "trashed"], "what is not here may be somebody else's")
    }
  }

  @Test func aMemoryIsReadAsItWasStored() async throws {
    try await world { world in
      try await world.asset("a", local: "2020-05-10T23:30:00Z", type: "video", duration: 4_200)
      try await memory(world, "day", "a")
      try await memory(world, "rule", "a", type: "rule", data: #"{"title":"Trip"}"#, saved: true)
      try await memory(world, "birthday", "a", type: "birthday", data: #"{"personName":"Katie"}"#)
      try await memory(world, "later", "a", type: "unknown")
      let found = try await DatabaseMemories(world.db).lane(of: world.session.account, on: today)
      let byName = Dictionary(uniqueKeysWithValues: found.map { (world.name($0.id), $0) })
      #expect(byName.mapValues(\.kind) == ["day": .onThisDay, "rule": .rule, "birthday": .birthday, "later": .rule])
      let rule = try #require(byName["rule"])
      #expect(rule.isSaved && String(decoding: rule.data, as: UTF8.self) == #"{"title":"Trip"}"#)
      #expect(rule.day == CalendarDay(year: 2020, month: 5, day: 10))
      let photo = rule.cover
      #expect(photo.isHere && photo.facts.kind == .video && photo.facts.milliseconds == 4_200 && photo.facts.owner == world.id("viewer"))
      #expect(photo.day(in: world.zone) == CalendarDay(year: 2020, month: 5, day: 10))
    }
  }

  @Test func aYearRecapSaysWhetherItWasOpenedAndSinceWhenItIsThere() async throws {
    try await world { world in
      try await world.asset("a")
      let data = #"{"ruleId":"year_recap","context":{"year":2025}}"#
      try await memory(world, "new", "a", type: "rule", data: data, show: "2026-05-04")
      try await memory(world, "opened", "a", type: "rule", data: data, show: "2026-05-04", seen: "2026-05-05")
      let found = try await DatabaseMemories(world.db).lane(of: world.session.account, on: today)
      #expect(found.count == 2 && found.allSatisfy { $0.recapYear == 2025 })
      #expect(found.filter { $0.isNewRecap(on: today) }.map { world.name($0.id) } == ["new"])
      #expect(found.allSatisfy { !$0.isNewRecap(on: today.adding(1)) })
    }
  }

  @Test func theListHasAllThatWereShownAndTheSavedOnesAlone() async throws {
    try await world { world in
      try await world.asset("a")
      try await memory(world, "over", "a", at: "2020-01-01", show: "2026-01-01", hide: "2026-01-02", saved: true)
      try await memory(world, "now", "a", at: "2021-05-10")
      try await memory(world, "to come", "a", show: "2026-05-11", saved: true)
      let memories = DatabaseMemories(world.db), account = world.session.account
      #expect(names(world, try await memories.all(of: account, by: today, saved: false)) == ["now: a", "over: a"])
      #expect(names(world, try await memories.all(of: account, by: today, saved: true)) == ["over: a"])
    }
  }

  @Test func oneByItsIdWhateverItsDay() async throws {
    try await world { world in
      try await world.asset("a")
      try await memory(world, "over", "a", hide: "2020-01-01")
      try await memory(world, "another's", "a", owner: "someone")
      let memories = DatabaseMemories(world.db), account = world.session.account
      #expect(try await memories.one(of: account, world.id("over"))?.id == world.id("over"))
      #expect(try await memories.one(of: account, world.id("another's")) == nil)
      #expect(try await memories.one(of: account, world.id("nothing")) == nil)
    }
  }

  @Test func aSpaceThatHasThePhotoInItselfThroughALibraryOrThroughAnAlbum() async throws {
    try await world { world in
      for space in ["direct", "library", "album", "stranger"] { try await world.space(space) }
      for space in ["direct", "library", "album"] { try await world.member(space) }
      try await world.asset("a", owner: "friend")
      try await world.asset("b", owner: "friend", library: "books")
      try await world.asset("c", owner: "friend")
      try await world.asset("d", owner: "friend")
      try await world.inSpace("direct", "a")
      try await world.inSpace("stranger", "d")
      try await world.linkLibrary("library", "books")
      try await world.linkAlbum("album", "trip")
      try await world.inAlbum("trip", "a", "c")
      let memories = DatabaseMemories(world.db)
      func space(_ photo: String) async throws -> String? {
        try await memories.space(with: world.id(photo), for: world.id("viewer")).map(world.name)
      }
      #expect(try await space("a") == "direct")
      #expect(try await space("b") == "library")
      #expect(try await space("c") == "album")
      #expect(try await space("d") == nil, "not a member")
    }
  }

  @Test func changesAreToldApart() async throws {
    try await world { world in
      let memories = DatabaseMemories(world.db)
      let (seen, put) = AsyncStream.makeStream(of: String.self)
      let tasks = [
        Task { for await _ in memories.memoryChanges() { put.yield("memory") } },
        Task { for await _ in memories.photoChanges() { put.yield("photo") } },
      ]
      defer { tasks.forEach { $0.cancel() } }
      // Both listen once they have read which tables they are about.
      try await Task.sleep(for: .milliseconds(300))
      var told = seen.makeAsyncIterator()
      try await world.asset("a")
      #expect(await told.next() == "photo")
      try await memory(world, "m", "a")
      #expect(await told.next() == "memory")
    }
  }
}
