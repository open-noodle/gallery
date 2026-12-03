import CoreAPI
import CoreModel
import Foundation
import Testing
@testable import CoreDB

/// What the locked folder reads (30): the viewer's locked photos, and only while it is open (`timeline.repository.dart` `locked`).
struct LockedQueriesTests {
  private func seed(_ w: World) async throws {
    try await w.asset("open")
    try await w.asset("older", at: "2024-01-01T12:00:00Z", visibility: "locked", thumbHash: Data([1, 2, 3]))
    try await w.asset("newer", at: "2024-06-01T12:00:00Z", visibility: "locked")
    try await w.asset("theirs", owner: "other", visibility: "locked")
    try await w.asset("trashed", visibility: "locked", deleted: true)
    try await w.asset("archived", visibility: "archive")
  }

  private func photos(_ w: World, _ open: LiveValue<Bool>) -> DatabaseLockedPhotos {
    let session = LiveValue<SessionState>(.active(w.session))
    return DatabaseLockedPhotos(w.db, DatabaseTimelines(w.db, session: session, pace: Pace(rest: 0, least: .zero)), isOpen: open)
  }

  @Test func theFolderIsTheViewersLockedPhotosNewestFirst() async throws {
    try await world { w in
      try await seed(w)
      #expect(try await w.photos(LockedTimeline(owner: w.id("viewer"))) == ["newer", "older"])
      // Nowhere else.
      #expect(try await w.timeline() == ["open"])
    }
  }

  @Test func factsOnlyWhileOpenAndMarkedSoThatNoCacheKeepsThem() async throws {
    try await world { w in
      try await seed(w)
      let open = LiveValue(false), locked = photos(w, open)
      let keys = try await ["open", "older", "newer", "theirs", "trashed"].asyncMap { RowKey(low: try await w.rowKey($0)) }
      #expect(try await locked.facts(keys, of: w.id("viewer")).isEmpty, "closed, nothing")
      open.set(true)
      let facts = try await locked.facts(keys, of: w.id("viewer"))
      #expect(Set(facts.values.compactMap { $0.ref.remote }.map(w.name)) == ["older", "newer"])
      #expect(facts.values.allSatisfy { $0.isLocked && $0.ref.device == nil })
      #expect(facts[keys[1]]?.thumbHash == [1, 2, 3])
      // And the timeline's own facts never give one.
      #expect(try await w.db.read { try $0.photoFacts(keys) }.keys.map { $0 } == [keys[0]])
    }
  }

  @Test(.timeLimit(.minutes(1))) func theListIsEmptyWhileClosedAndReadAnewAtEachOpening() async throws {
    try await world { w in
      try await seed(w)
      let open = LiveValue(false), source = photos(w, open).source()
      var states = source.states().makeAsyncIterator()
      #expect(await ready(&states)?.count == 0)
      open.set(true)
      #expect(await ready(&states) { $0.count > 0 }?.count == 2)
      open.set(false)
      #expect(await ready(&states) { $0.count == 0 } != nil)
      open.set(true)
      #expect(await ready(&states) { $0.count > 0 }?.count == 2)
    }
  }

  @Test func whatNamesThePicturesOfJustLockedPhotosIsFoundWhateverTheyAreNow() async throws {
    try await world { w in
      try await seed(w)
      let found = try await photos(w, LiveValue(false)).formerPictures(of: [w.id("older"), w.id("open"), w.id("nowhere")])
      #expect(found.compactMap { $0.ref.remote }.map(w.name) == ["older", "open"])
      #expect(found[0].thumbHash == [1, 2, 3] && !found[0].isLocked)
    }
  }

  private func ready(
    _ states: inout AsyncStream<TimelineState>.Iterator, where fits: (IndexSnapshot) -> Bool = { _ in true }
  ) async -> IndexSnapshot? {
    while let state = await states.next() { if case let .ready(snapshot) = state, fits(snapshot) { return snapshot } }
    return nil
  }
}

extension Array {
  fileprivate func asyncMap<T>(_ transform: (Element) async throws -> T) async rethrows -> [T] {
    var out: [T] = []
    for element in self { out.append(try await transform(element)) }
    return out
  }
}
