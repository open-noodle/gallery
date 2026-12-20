import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB

/// A clock that stands until it is moved, and adds what a build is said to take.
private final class HandClock: Sendable {
  private struct State {
    var now = Duration.zero
    /// Each look at the clock costs this much, so a build, which looks twice, takes it once.
    var step = Duration.zero
    var waiting: [Int: (until: Duration, caller: CheckedContinuation<Void, Never>)] = [:]
    var next = 0
  }

  private let state = Mutex(State())

  var pace: Pace {
    Pace(now: { self.look() }, sleep: { try await self.sleep($0) })
  }

  var sleepers: Int { state.withLock { $0.waiting.count } }

  func step(_ by: Duration) { state.withLock { $0.step = by } }

  private func look() -> Duration {
    state.withLock { state in
      defer { state.now += state.step }
      return state.now
    }
  }

  func advance(_ by: Duration) {
    let due = state.withLock { state in
      state.now += by
      let due = state.waiting.filter { $0.value.until <= state.now }
      for id in due.keys { state.waiting[id] = nil }
      return due.values.map(\.caller)
    }
    due.forEach { $0.resume() }
  }

  private func sleep(_ time: Duration) async throws {
    let id = state.withLock { state in
      state.next += 1
      return state.next
    }
    await withTaskCancellationHandler {
      await withCheckedContinuation { caller in
        let isOver = state.withLock { state in
          if Task.isCancelled { return true }
          state.waiting[id] = (state.now + time, caller)
          return false
        }
        if isOver { caller.resume() }
      }
    } onCancel: {
      state.withLock { $0.waiting.removeValue(forKey: id) }?.caller.resume()
    }
    try Task.checkCancellation()
  }

  /// Until somebody sleeps: the feed saw the change and waits for its time.
  func slept() async throws { for _ in 0..<5_000 where sleepers == 0 { try await Task.sleep(for: .milliseconds(1)) } }
}

struct IndexFeedTests {
  private func feed(_ w: World, _ clock: HandClock) -> IndexFeed { IndexFeed(w.db, MainTimeline(account: w.session.account), clock.pace) }

  @Test func theFirstSnapshotIsReadAtOnceAndTheNextWhenSomethingChanged() async throws {
    try await world { w in
      let feed = IndexFeed(w.db, MainTimeline(account: w.session.account), Pace(rest: 0, least: .zero))
      try await w.asset("a")
      #expect(try await w.names(feed.next()) == ["a"])
      async let next = within(.seconds(5)) { try await feed.next() }
      try await w.asset("b")
      #expect(try await w.names(next) == ["b", "a"])
      #expect(await feed.builds == 2)
    }
  }

  @Test func whatCommitsChangedWhileTheLastBuildRestsIsOneBuild() async throws {
    try await world { w in
      let clock = HandClock(), feed = feed(w, clock)
      _ = try await feed.next()
      async let next = within(.seconds(5)) { try await feed.next() }
      for name in ["a", "b", "c"] { try await w.asset(name) }
      try await clock.slept()
      #expect(await feed.builds == 1)
      clock.advance(.milliseconds(201))
      #expect(try await next.count == 3)
      #expect(await feed.builds == 2)
    }
  }

  @Test func theNextBuildWaitsFiveTimesWhatTheLastOneTook() async throws {
    try await world { w in
      let clock = HandClock(), feed = feed(w, clock)
      clock.step(.seconds(1))
      _ = try await feed.next()
      clock.step(.zero)
      try await w.asset("a")
      async let next = within(.seconds(5)) { try await feed.next() }
      try await clock.slept()
      // It took 1 s and ended at 1 s, so the next begins at 6 s; the clock stands at 2 s.
      clock.advance(.milliseconds(3_900))
      try await Task.sleep(for: .milliseconds(50))
      #expect(await feed.builds == 1)
      clock.advance(.milliseconds(200))
      #expect(try await next.count == 1)
    }
  }

  @Test func whatTheUserAskedForDoesNotWait() async throws {
    try await world { w in
      let clock = HandClock(), feed = feed(w, clock)
      _ = try await feed.next()
      try await w.asset("a")
      async let next = within(.seconds(5)) { try await feed.next() }
      try await clock.slept()
      feed.refresh()
      #expect(try await next.count == 1)
    }
  }

  @Test func aFavoriteIsAPatchThatSharesThePlaces() async throws {
    try await world { w in
      let feed = IndexFeed(w.db, MainTimeline(account: w.session.account), Pace(rest: 0, least: .zero))
      try await w.asset("a", at: "2024-01-02T12:00:00Z")
      try await w.asset("b")
      let before = try await feed.next()
      try await w.asset("b", favorite: true)
      let after = try await within(.seconds(5)) { try await feed.next() }
      #expect(after.tile(1).contains(.favorite) && !after.tile(0).contains(.favorite))
      #expect(after.keysLow == before.keysLow && after.sectionStarts == before.sectionStarts)
      let (builds, patches) = (await feed.builds, await feed.patches)
      #expect(builds == 1 && patches == 1)
    }
  }

  @Test func aPatchIsExactlyWhatABuildWouldShow() async throws {
    try await world { w in
      try await w.selectRecents()
      let feed = IndexFeed(w.db, MainTimeline(account: w.session.account), Pace(rest: 0, least: .zero))
      try await w.space("space", color: "red")
      try await w.member("space")
      for name in ["a", "b", "c"] { try await w.asset(name) }
      try await w.inSpace("space", "b")
      try await w.photo("b on the phone", checksum: "bytes of b")
      _ = try await feed.next()
      try await w.asset("b", favorite: true)
      let patched = try await within(.seconds(5)) { try await feed.next() }
      #expect(await feed.patches == 1)
      #expect(patched.shows(try await w.snapshot()))
    }
  }

  @Test func aCommitThatShowsNothingElseIsNotToldAgain() async throws {
    try await world { w in
      let feed = IndexFeed(w.db, MainTimeline(account: w.session.account), Pace(rest: 0, least: .zero))
      try await w.asset("a")
      _ = try await feed.next()
      let next = Task { try await feed.next() }
      // Of somebody the viewer does not see.
      try await w.asset("theirs", owner: "peer")
      for _ in 0..<5_000 where await feed.builds < 2 { try await Task.sleep(for: .milliseconds(1)) }
      #expect(await feed.builds == 2)
      try await w.asset("b")
      #expect(try await next.value.count == 2)
    }
  }

  @Test(.timeLimit(.minutes(1))) func whoStopsWaitingIsAnsweredOnce() async throws {
    try await world { w in
      let clock = HandClock(), feed = feed(w, clock)
      _ = try await feed.next()
      for i in 0..<40 {
        let waiting = Task { try await feed.next() }
        if i % 2 == 0 { await Task.yield() }
        waiting.cancel()
        await #expect(throws: CancellationError.self) { try await waiting.value }
      }
      try await w.asset("a")
      let resting = Task { try await feed.next() }
      try await clock.slept()
      resting.cancel()
      await #expect(throws: CancellationError.self) { try await resting.value }
    }
  }
}

struct DatabaseTimelinesTests {
  private struct Rig {
    let timelines: DatabaseTimelines
    let session: LiveValue<SessionState>
  }

  private func rig(_ w: World) -> Rig {
    let session = LiveValue<SessionState>(.active(w.session))
    return Rig(timelines: DatabaseTimelines(w.db, session: session, pace: Pace(rest: 0, least: .zero)), session: session)
  }

  private func next(
    _ states: inout AsyncStream<TimelineState>.Iterator, where fits: (IndexSnapshot) -> Bool = { _ in true }
  ) async -> IndexSnapshot? {
    while let state = await states.next() { if case let .ready(snapshot) = state, fits(snapshot) { return snapshot } }
    return nil
  }

  @Test(.timeLimit(.minutes(1))) func anotherAccountNeverSeesTheSnapshotOfTheOneBefore() async throws {
    try await world { w in
      let rig = rig(w), source = rig.timelines.open(.main(.both))
      try await w.asset("mine")
      var states = source.states().makeAsyncIterator()
      #expect(await next(&states) { $0.count == 1 } != nil)
      try await w.asset("theirs", owner: "other")
      rig.session.set(.signedOut)
      rig.session.set(.active(Session(account: AccountKey(userId: w.id("other"), local: "there"), generation: 2)))
      guard case .loading? = await states.next() else {
        Issue.record("something was shown before it was read")
        return
      }
      let other = try #require(await next(&states))
      #expect(try await w.names(other) == ["theirs"])
    }
  }

  @Test(.timeLimit(.minutes(1))) func whoReadsAgainGetsWhatWasShownLastAndGoesOn() async throws {
    try await world { w in
      let source = rig(w).timelines.open(.main(.both))
      try await w.asset("a")
      var first = source.states().makeAsyncIterator()
      _ = await next(&first) { $0.count == 1 }
      var second = source.states().makeAsyncIterator()
      guard case let .ready(kept)? = await second.next() else {
        Issue.record("read again from nothing")
        return
      }
      #expect(kept.count == 1)
      try await w.asset("b")
      #expect(await next(&second) { $0.count == 2 } != nil)
    }
  }

  @Test(.timeLimit(.minutes(1))) func theViewMattersOnceASpaceIsOnTheTimeline() async throws {
    try await world { w in
      let rig = rig(w)
      #expect(await rig.timelines.hasTimelineSpace.first { $0 != nil } == .some(.some(false)))
      try await w.space("space")
      try await w.member("space", shown: false)
      try await w.member("space", shown: true)
      #expect(await rig.timelines.hasTimelineSpace.first { $0 == true } != nil)
      rig.session.set(.signedOut)
      #expect(await rig.timelines.hasTimelineSpace.first { $0 == false } != nil)
    }
  }

  @Test(.timeLimit(.minutes(1))) func aListOfItsOwnIsReadForTheSignedInViewerAndNobodyElse() async throws {
    try await world { w in
      let rig = rig(w)
      let source = rig.timelines.open(.main(.both)) { viewer in PartnerTimeline(partner: viewer == w.id("viewer") ? w.id("peer") : viewer) }
      try await w.partner("peer", inTimeline: false)
      try await w.asset("theirs", owner: "peer")
      try await w.asset("mine")
      var states = source.states().makeAsyncIterator()
      let first = try #require(await next(&states) { $0.count == 1 })
      #expect(try await w.names(first) == ["theirs"])
      rig.session.set(.signedOut)
      rig.session.set(.active(Session(account: AccountKey(userId: w.id("other"), local: "there"), generation: 2)))
      guard case .loading? = await states.next() else {
        Issue.record("something was shown before it was read")
        return
      }
      #expect(try await w.names(try #require(await next(&states))) == [])
    }
  }

  @Test func theRowOfAServersPhotoIsFoundUnlessItIsLocked() async throws {
    try await world { w in
      let timelines = rig(w).timelines
      try await w.asset("open")
      try await w.asset("locked", visibility: "locked")
      let key = try await w.rowKey("open")
      #expect(try await timelines.row(of: w.id("open")) == RowKey(low: key))
      #expect(try await timelines.row(of: w.id("locked")) == nil)
      #expect(try await timelines.row(of: w.id("nowhere")) == nil)
    }
  }
}

struct PhotoFactsTests {
  private func facts(_ w: World, _ name: String) async throws -> PhotoFacts? {
    let key = RowKey(low: try await w.rowKey(name))
    return try await w.db.read { try $0.photoFacts([key])[key] }
  }

  @Test func aPhotoOnTheServerAndOnThePhoneIsBoth() async throws {
    try await world { w in
      try await w.asset("a", thumbHash: Data([1, 2, 3, 4, 5]))
      try await w.photo("file", checksum: "bytes of a")
      let a = try #require(try await facts(w, "a"))
      #expect(a.ref.remote == w.id("a") && a.ref.device == DeviceKey("file") && a.ref.isMerged)
      #expect(a.owner == w.id("viewer") && a.kind == .image && a.thumbHash == [1, 2, 3, 4, 5] && a.deviceVersion != nil)
    }
  }

  @Test func aFileThatCannotBeReadNowIsNotOffered() async throws {
    try await world { w in
      try await w.asset("a")
      let row = try await w.photo("file", checksum: "bytes of a")
      try await w.db.write { try $0.execute("UPDATE device_asset SET available = 0 WHERE row_key = ?1", row) }
      #expect(try await facts(w, "a")?.ref.device == nil)
    }
  }

  @Test func durationPlaceStackAndWhetherItMoves() async throws {
    try await world { w in
      try await w.asset("video", type: "video", duration: 61_000)
      try await w.asset("gif", duration: 900)
      try await w.asset("live", livePhoto: "moving", duration: 900)
      try await w.stack("burst", cover: "cover")
      for name in ["cover", "second"] { try await w.asset(name, stack: "burst") }
      try await w.asset("trashed", deleted: true, stack: "burst")
      try await w.db.write {
        try $0.execute("INSERT INTO remote_exif (asset_id, city, mark) VALUES (?1, 'Berlin', 1)", w.id("cover"))
      }
      let video = try #require(try await facts(w, "video")), cover = try #require(try await facts(w, "cover"))
      #expect(video.kind == .video && video.milliseconds == 61_000 && !video.isAnimated && video.stack == 0)
      #expect(try await facts(w, "gif")?.isAnimated == true)
      #expect(try await facts(w, "live")?.isAnimated == false)
      #expect(cover.stack == 2 && cover.city == "Berlin")
    }
  }

  @Test func nothingIsToldOfALockedPhotoNorOfItsCopyOnThePhone() async throws {
    try await world { w in
      try await w.asset("secret", visibility: "locked")
      let copy = try await w.photo("copy", checksum: "bytes of secret")
      let keys = [RowKey(low: try await w.rowKey("secret")), RowKey(low: copy)]
      #expect(try await w.db.read { try $0.photoFacts(keys) }.isEmpty)
    }
  }

  @Test func theContentVersionFollowsThePictureAndNothingElse() async throws {
    try await world { w in
      try await w.asset("a", thumbHash: Data([1, 2, 3, 4, 5]))
      let first = try #require(try await facts(w, "a")).contentVersion
      try await w.asset("a", favorite: true, thumbHash: Data([1, 2, 3, 4, 5]))
      #expect(try await facts(w, "a")?.contentVersion == first)
      // A copy on this device turns up.
      try await w.photo("file", checksum: "bytes of a")
      #expect(try await facts(w, "a")?.contentVersion == first)
      try await w.asset("a", thumbHash: Data([1, 2, 3, 4, 6]))
      #expect(try await facts(w, "a")?.contentVersion != first)
      let fixed = PhotoFacts(ref: try #require(AssetRef(row: RowKey(low: 1), device: DeviceKey("x"))), thumbHash: [1, 2, 3, 4, 5])
      #expect(fixed.contentVersion == first, "the same in every process")
    }
  }

  @Test func anEditOnThePhoneIsAnotherVersion() async throws {
    try await world { w in
      let row = RowKey(low: try await w.photo("file"))
      let before = try #require(try await w.db.read { try $0.photoFacts([row])[row] })
      let edited = w.photoRow("file", adjusted: "2024-02-02T12:00:00Z")
      _ = try await w.db.write { try $0.putDeviceAsset(edited, zone: w.zone) }
      let after = try #require(try await w.db.read { try $0.photoFacts([row])[row] })
      #expect(before.contentVersion != after.contentVersion)
    }
  }

  @Test(.timeLimit(.minutes(1))) func whoShowsThemHearsOfAChange() async throws {
    try await world { w in
      let timelines = DatabaseTimelines(w.db, session: LiveValue(.active(w.session)), pace: Pace())
      var changes = timelines.factChanges().makeAsyncIterator()
      let heard = Task { () -> Bool in
        var changes = timelines.factChanges().makeAsyncIterator()
        return await changes.next() != nil
      }
      try await Task.sleep(for: .milliseconds(100))
      try await w.asset("a")
      #expect(await heard.value)
      #expect(await changes.next() != nil)
    }
  }
}
