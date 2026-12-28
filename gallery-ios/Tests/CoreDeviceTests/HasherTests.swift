import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB
@testable import CoreDevice

/// A door that stays shut until it is opened.
final class Door: Sendable {
  private struct State {
    var isOpen = false
    var waiting: [CheckedContinuation<Void, Never>] = []
  }

  private let state = Mutex(State())

  func pass() async {
    await withCheckedContinuation { continuation in
      let isOpen = state.withLock { state in
        if !state.isOpen { state.waiting.append(continuation) }
        return state.isOpen
      }
      if isOpen { continuation.resume() }
    }
  }

  func open() {
    let waiting = state.withLock { state in
      state.isOpen = true
      defer { state.waiting = [] }
      return state.waiting
    }
    for one in waiting { one.resume() }
  }
}

/// 4.5, hash: which bytes, when, and what a failure does. Real database, time by hand.
struct HasherTests {
  struct Hashing {
    let rig: Rig
    let hasher: DeviceHasher
    let task: Task<Void, any Error>

    /// Nothing is being read and everything is stored.
    func settled(_ what: String = "", _ fits: (HashCounts) -> Bool) async throws {
      try await eventually(what) {
        if rig.clock.sleepers > 0, !hasher.progress.value.isRunning { rig.clock.advance(.milliseconds(500)) }
        return fits(try await rig.counts())
      }
    }

    func advance(to seconds: Int64) {
      rig.wall.withLock { $0 = seconds * 1000 }
      rig.clock.advance(.seconds(seconds))
    }

    func stop() async {
      task.cancel()
      _ = await task.result
    }
  }

  private func hashing(
    _ conditions: HashConditions = HashConditions(), prepare: (Rig) async throws -> Void, body: (Hashing) async throws -> Void
  ) async throws {
    try await rig { r in
      try await prepare(r)
      try await r.scanned()
      r.conditions.set(conditions)
      let hasher = r.hasher()
      let task = Task { try await hasher.run(r.account) }
      let hashing = Hashing(rig: r, hasher: hasher, task: task)
      do {
        try await body(hashing)
      } catch {
        await hashing.stop()
        throw error
      }
      await hashing.stop()
    }
  }

  // What is hashed

  @Test func everyPhotoThatShowsIsHashedAndNewOnesAsTheyCome() async throws {
    let ids = Mutex<[String: String]>([:])
    try await hashing { r in
      for i in 1...80 { r.phone.add("\(i).jpg") }
      let out = r.phone.add("out.jpg"), shared = r.phone.add("s.jpg", shared: true)
      let excluded = r.phone.album("screenshots", [out]), family = r.phone.album("family", [shared], shared: true)
      ids.withLock { $0 = ["excluded": excluded, "family": family] }
      try await r.scanned()
      try await r.choose(excluded, .excluded)
    } body: { h in
      let albums = ids.withLock { $0 }
      try await h.settled { $0.hashed == 80 }
      for row in try await h.rig.index() where row.name != "out.jpg" && row.name != "s.jpg" {
        #expect(row.checksum == sha1("bytes of \(row.name)"))
      }
      #expect(try await h.rig.counts().waiting == 0)
      #expect(try await h.rig.index().filter { $0.checksum == nil }.map(\.name).sorted() == ["out.jpg", "s.jpg"])
      #expect(h.rig.phone.opened.count == 80)
      try await eventually { !h.hasher.progress.value.isRunning }
      h.rig.phone.add("new.jpg")
      try await h.rig.scanned()
      try await h.settled { $0.hashed == 81 }
      try await h.rig.choose(albums["family"]!, .selected)
      try await h.settled("a shared album that is selected") { $0.hashed == 82 }
      try await h.rig.choose(albums["excluded"]!, .none)
      try await h.settled("not excluded any more") { $0.hashed == 83 }
    }
  }

  @Test func thoseSelectedForBackupComeFirstThenTheNewest() async throws {
    let ids = Mutex<[String]>([])
    let door = Door()
    try await hashing(HashConditions(isInFront: false)) { r in
      let all = (1...12).map { r.phone.add("\($0).jpg") }
      let trip = r.phone.album("trip", [all[0], all[2]])
      try await r.scanned()
      try await r.choose(trip, .selected)
      let expected = [all[2], all[0]] + all.reversed().filter { $0 != all[2] && $0 != all[0] }
      ids.withLock { $0 = expected }
      let queue = try await r.store.hashQueue(r.account, .local, now: 0, limit: 99, except: [])
      #expect(queue.map(\.key.localIdentifier) == expected)
      let some = try await r.store.hashQueue(r.account, .local, now: 0, limit: 3, except: [queue[0].row, queue[3].row])
      #expect(some == [queue[1], queue[2], queue[4]])
      r.phone.onOpen { _, _, _ in await door.pass() }
    } body: { h in
      try await eventually { h.rig.phone.opened.count == 4 }
      #expect(Set(h.rig.phone.opened) == Set(ids.withLock { $0 }.prefix(4)))
      door.open()
      try await h.settled { $0.hashed == 12 }
    }
  }

  @Test(arguments: [true, false])
  func thirtyTwoAtOnceInFrontAndFourInBackground(_ isInFront: Bool) async throws {
    let door = Door()
    try await hashing(HashConditions(isInFront: isInFront)) { r in
      for i in 1...60 { r.phone.add("\(i).jpg") }
      r.phone.onOpen { _, _, _ in await door.pass() }
    } body: { h in
      let most = isInFront ? 32 : 4
      try await eventually { h.rig.phone.opened.count == most }
      try await Task.sleep(for: .milliseconds(50))
      #expect(h.rig.phone.opened.count == most)
      // Left for the background: no more are started than the fewer.
      h.rig.conditions.set(HashConditions(isInFront: true))
      try await eventually { h.rig.phone.opened.count == 32 }
      door.open()
      try await h.settled { $0.hashed == 60 }
    }
  }

  @Test func bothFilesOfALivePhotoAreHashed() async throws {
    try await hashing { r in
      r.phone.add("live.heic", video: "moving")
    } body: { h in
      try await h.settled { $0.hashed == 1 }
      let row = try await h.rig.index().first
      #expect(row?.checksum == sha1("bytes of live.heic") && row?.paired == sha1("moving"))
      #expect(h.rig.phone.opened.count == 2)
    }
  }

  /// Its photo is hashed, so that the photo can be backed up without its motion if the user says so; the upload reads the video
  /// again and tells the user when it still cannot. Before, the whole photo was never hashed.
  @Test(arguments: [PhotoReadError.unreadable("broken"), .gone])
  func aLivePhotoWhoseVideoCannotBeReadIsHashedByItsPhoto(_ fault: PhotoReadError) async throws {
    try await hashing { r in
      r.phone.add("live.heic", video: "moving")
      r.phone.onOpen { _, part, _ in if part == .pairedVideo { throw fault } }
    } body: { h in
      try await h.settled { $0.hashed == 1 }
      let row = try await h.rig.index().first
      #expect(row?.checksum == sha1("bytes of live.heic") && row?.paired == nil)
    }
  }

  /// A reading that ends well and gives no bytes: its checksum would be the same for every such photo, and the server takes
  /// none of them.
  @Test func aPhotoThatGivesNoBytesGetsNoChecksumAndIsReadAgain() async throws {
    try await hashing { r in
      r.phone.add("1.jpg", content: "")
      r.phone.add("2.jpg")
    } body: { h in
      try await h.settled { $0.hashed == 1 && $0.failed == [.unreadable: 1] }
      #expect(try await h.rig.index().compactMap(\.checksum) == [sha1("bytes of 2.jpg")])
    }
  }

  @Test func aLivePhotoWhoseVideoGivesNoBytesIsHashedByItsPhoto() async throws {
    try await hashing { r in
      r.phone.add("live.heic", video: "")
    } body: { h in
      try await h.settled { $0.hashed == 1 }
      let row = try await h.rig.index().first
      #expect(row?.checksum == sha1("bytes of live.heic") && row?.paired == nil)
    }
  }

  /// A video only in iCloud, or one there is no room for, is in the way for now: the photo waits as any other does.
  @Test func aLivePhotoWhoseVideoIsOnlyInICloudIsNotHashedWithoutIt() async throws {
    try await hashing { r in
      r.phone.add("live.heic", video: "moving")
      r.phone.onOpen { _, part, _ in if part == .pairedVideo { throw PhotoReadError.inCloud } }
    } body: { h in
      try await eventually { (try? await h.rig.index().first?.checksum) == nil && h.rig.phone.opened.count >= 2 }
      #expect(try await h.rig.index().first?.checksum == nil)
    }
  }

  // Which version

  @Test func aPhotoEditedWhileItIsReadGetsNoChecksumAndIsReadAgain() async throws {
    let edits = Mutex(1)
    try await hashing { r in
      let id = r.phone.add("1.jpg")
      r.phone.onLastByte { [phone = r.phone] _ in
        if edits.withLock({ edits in defer { edits -= 1 }; return edits > 0 }) { phone.edit(id, "other") }
      }
    } body: { h in
      try await h.settled { $0.failed == [.changing: 1] }
      let id = try await h.rig.index()[0].id
      #expect(try await h.rig.row(id)?.checksum == nil)
      try await eventually { h.rig.outdated.withLock { $0 } == [id] }
      try await h.rig.scanner.look([DeviceKey(id)])
      try await h.settled { $0.hashed == 1 }
      #expect(try await h.rig.row(id)?.checksum == sha1("other"))
    }
  }

  @Test func aPhotoTheIndexIsBehindOnIsNotReadAtAll() async throws {
    let ids = Mutex("")
    try await hashing { r in
      let id = r.phone.add("1.jpg")
      ids.withLock { $0 = id }
      try await r.scanned()
      r.phone.edit(id, "other")
      r.phone.forgetHistory()
      r.phone.onRead { _ in }
      try await r.db.write { try $0.execute("UPDATE device_state SET change_token = ?1", r.phone.token()) }
    } body: { h in
      try await h.settled { $0.failed == [.changing: 1] }
      #expect(h.rig.phone.opened == [])
    }
  }

  @Test func aPhotoThatIsGoneIsToldApart() async throws {
    let ids = Mutex("")
    try await hashing { r in
      let id = r.phone.add("1.jpg")
      ids.withLock { $0 = id }
      r.phone.onOpen { [phone = r.phone] _, _, _ in phone.delete(id) }
    } body: { h in
      try await h.settled { $0.failed == [.gone: 1] }
      try await eventually { !h.rig.outdated.withLock { $0 }.isEmpty }
      try await h.rig.scanned()
      #expect(try await h.rig.index() == [])
    }
  }

  // Failures

  @Test func oneThatCannotBeReadStopsNobodyWaitsLongerEachTimeAndIsGivenUp() async throws {
    let broken = Mutex("")
    try await hashing { r in
      let ids = (1...9).map { r.phone.add("\($0).jpg") }
      broken.withLock { $0 = ids[4] }
      r.phone.onOpen { id, _, _ in if id == ids[4] { throw PhotoReadError.unreadable("broken") } }
    } body: { h in
      let id = broken.withLock { $0 }
      try await h.settled { $0.hashed == 8 && $0.failed == [.unreadable: 1] }
      var waits: [Int64] = []
      for attempt in 1...6 {
        try await eventually("attempt \(attempt)") {
          if try await h.rig.failure(id)?.attempts == attempt { return true }
          h.rig.clock.advance(.milliseconds(500))
          return false
        }
        let retryAt = try #require(try await h.rig.failure(id)).retryAt
        waits.append((retryAt - h.rig.wall.withLock { $0 }) / 1000)
        #expect(try await h.rig.row(id)?.state == (attempt < 5 ? "pending" : "unreadable"), "attempt \(attempt)")
        try await eventually { !h.hasher.progress.value.isRunning }
        h.rig.wall.withLock { $0 = retryAt }
        h.rig.clock.advance(.seconds(86_400))
      }
      #expect(waits == [5, 20, 80, 320, 1280, 5120])
      h.rig.phone.onOpen(nil)
      try await h.rig.store.retryFailed()
      try await h.settled { $0.hashed == 9 }
      #expect(try await h.rig.failure(id) == nil)
    }
  }

  /// Nothing but the clock moves.
  @Test func aFailedPhotoIsTriedAgainWhenItsTimeHasCome() async throws {
    try await hashing { r in
      r.phone.add("1.jpg")
      r.phone.onOpen { _, _, _ in throw PhotoReadError.unreadable("broken") }
    } body: { h in
      try await h.settled { $0.failed == [.unreadable: 1] }
      h.rig.phone.onOpen(nil)
      try await Task.sleep(for: .milliseconds(100))
      #expect(try await h.rig.counts().hashed == 0)
      try await eventually { h.rig.clock.sleepers > 0 }
      h.advance(to: 5)
      try await h.settled { $0.hashed == 1 }
    }
  }

  @Test func afterADayAtMostWhateverTheClockDid() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      let job = try await r.store.hashQueue(r.account, .local, now: 0, limit: 1, except: [])[0]
      try await r.store.storeHashes([(job, .failed(.unreadable, retryAt: 1_000_000_000, giveUp: false))])
      #expect(try await r.store.hashQueue(r.account, .local, now: 999_000_000, limit: 1, except: []) == [])
      #expect(try await r.store.hashQueue(r.account, .local, now: 0, limit: 1, except: []).map(\.key.localIdentifier) == [id])
    }
  }

  @Test func failuresDoNotRebuildTheTimeline() async throws {
    try await rig { r in
      for i in 1...3 { r.phone.add("\(i).jpg") }
      try await r.scanned()
      let jobs = try await r.store.hashQueue(r.account, .local, now: 0, limit: 9, except: [])
      let before = r.db.version
      try await r.store.storeHashes([
        (jobs[0], .failed(.stalled, retryAt: 5, giveUp: false)), (jobs[1], .failed(.unreadable, retryAt: 5, giveUp: true)),
        (jobs[2], .inCloud(retryAt: 5)),
      ])
      #expect(r.db.version > before)
      #expect(r.db.changes(since: before).retiled == [])
      #expect(r.db.changes(since: before).tables?.contains("device_hash_failure") == true)
    }
  }

  @Test func oneThatGivesNoBytesIsLeftBehindTheOthersGoOnAndStoppingDoesNotWaitForIt() async throws {
    let door = Door()
    try await hashing { r in
      let ids = (1...9).map { r.phone.add("\($0).jpg") }
      r.phone.onOpen { id, _, _ in if id == ids[8] { await door.pass() } }
    } body: { h in
      try await eventually {
        h.rig.clock.advance(.milliseconds(500))
        return try await h.rig.counts().hashed == 8
      }
      try await eventually {
        h.rig.clock.advance(.seconds(30))
        return try await h.rig.counts().failed == [.stalled: 1]
      }
      await h.stop()
      door.open()
    }
  }

  @Test func aSlowPhotoIsNotAStuckOne() async throws {
    let clock = Mutex<ManualClock?>(nil)
    try await hashing { r in
      clock.withLock { $0 = r.clock }
      r.phone.add("1.jpg", content: String(repeating: "x", count: 5))
      r.phone.onOpen { [phone = r.phone] _, _, _ in phone.onOpen(nil) }
    } body: { h in
      try await h.settled { $0.hashed == 1 }
    }
    // A byte every 20 s, for 200 s.
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      let files = PhotoFiles(r.phone, SlowReader(clock: r.clock), r.clock, stall: .seconds(30))
      let job = try await r.store.hashQueue(r.account, .local, now: 0, limit: 1, except: [])[0]
      let reading = Task { await files.read(job, network: false) { _ in } }
      let isDone = Mutex(false)
      let watching = Task {
        _ = await reading.value
        isDone.withLock { $0 = true }
      }
      try await eventually {
        // Both the reader and whoever watches it are asleep.
        if r.clock.sleepers >= 2 || isDone.withLock({ $0 }) { r.clock.advance(.seconds(10)) }
        return isDone.withLock { $0 }
      }
      await watching.value
      #expect(await reading.value == .bytes(sha1: sha1("0123456789"), paired: nil))
      #expect(job.key.localIdentifier == id)
    }
  }

  @Test func aPhotoThatStopsGivingBytesIsAStuckOne() async throws {
    try await rig { r in
      r.phone.add("1.jpg")
      try await r.scanned()
      let door = Door()
      let files = PhotoFiles(r.phone, StoppingReader(door: door), r.clock, stall: .seconds(30))
      let job = try await r.store.hashQueue(r.account, .local, now: 0, limit: 1, except: [])[0]
      let isDone = Mutex(false)
      let reading = Task {
        defer { isDone.withLock { $0 = true } }
        return await files.read(job, network: false) { _ in }
      }
      for _ in 0..<2_000 where !isDone.withLock({ $0 }) {
        r.clock.advance(.seconds(30))
        try await Task.sleep(for: .milliseconds(2))
      }
      #expect(isDone.withLock { $0 })
      door.open()
      if isDone.withLock({ $0 }) { #expect(await reading.value == .failed(.stalled)) }
    }
  }

  private struct StoppingReader: PhotoReader {
    let door: Door

    func read(
      _: DeviceKey, _: PhotoPart, network _: Bool, progress _: @escaping @Sendable (Double) -> Void,
      take: @escaping @Sendable (Data) throws -> Void
    ) async throws {
      try take(Data([1]))
      await door.pass()
    }
  }

  private struct SlowReader: PhotoReader {
    let clock: ManualClock

    func read(
      _: DeviceKey, _: PhotoPart, network _: Bool, progress _: @escaping @Sendable (Double) -> Void,
      take: @escaping @Sendable (Data) throws -> Void
    ) async throws {
      for byte in "0123456789".utf8 {
        try await clock.sleep(for: .seconds(20))
        try take(Data([byte]))
      }
    }
  }

  @Test func whenManyAreStuckNothingMoreIsTriedUntilOneGivesWay() async throws {
    let door = Door()
    try await hashing(HashConditions(isInFront: false)) { r in
      for i in 1...30 { r.phone.add("\(i).jpg") }
      r.phone.onOpen { _, _, _ in await door.pass() }
    } body: { h in
      try await eventually {
        h.rig.clock.advance(.seconds(30))
        return h.hasher.files.stuck.value >= 8
      }
      for _ in 0..<20 {
        h.rig.clock.advance(.seconds(30))
        try await Task.sleep(for: .milliseconds(2))
      }
      #expect(h.rig.phone.opened.count <= 12)
      door.open()
      try await h.settled { $0.hashed + $0.failedInAll == 30 }
      try await eventually { h.hasher.files.stuck.value == 0 }
      try await h.rig.store.retryFailed()
      try await h.settled { $0.hashed == 30 }
    }
  }

  @Test func withoutAccessItStopsAndNoPhotoIsBlamed() async throws {
    try await hashing { r in
      for i in 1...9 { r.phone.add("\(i).jpg") }
      try await r.scanned()
      r.phone.onOpen { [phone = r.phone] _, _, _ in
        phone.access(.denied)
        throw PhotoReadError.noAccess
      }
    } body: { h in
      try await h.task.value
      let counts = try await h.rig.counts()
      #expect(counts.waiting == 9 && counts.failed == [:])
    }
  }

  // iCloud

  @Test func whatIsInICloudIsNotFetchedWithoutLeaveAndIsCounted() async throws {
    try await hashing { r in
      for i in 1...3 { r.phone.offload(r.phone.add("\(i).jpg")) }
      r.phone.add("here.jpg")
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
    } body: { h in
      try await h.settled { $0.hashed == 1 && $0.inCloud == 3 && $0.waiting == 0 }
      #expect(try await h.rig.index().filter(\.isInCloud).count == 3)
      #expect(!h.rig.phone.opened.contains { $0.hasSuffix("network") })
      #expect(h.hasher.progress.value.cloudWait == .notAllowed)
      // Looked for a day later, and found.
      for id in try await h.rig.index().map(\.id) { h.rig.phone.offload(id, false) }
      try await eventually { !h.hasher.progress.value.isRunning && h.rig.clock.sleepers > 0 }
      h.advance(to: 86_400)
      try await h.settled { $0.hashed == 4 && $0.inCloud == 0 }
      #expect(try await h.rig.index().filter(\.isInCloud) == [])
    }
  }

  @Test func withLeaveTheyAreFetchedOneAtATimeThoseSelectedForBackupOnly() async throws {
    let door = Door()
    let running = Mutex((now: 0, most: 0))
    let ids = Mutex<[String]>([])
    try await hashing(HashConditions(downloads: [.image, .video])) { r in
      let all = (1...4).map { r.phone.add("\($0).jpg") }
      for id in all { r.phone.offload(id) }
      ids.withLock { $0 = all }
      let trip = r.phone.album("trip", Array(all[0...2]))
      try await r.scanned()
      try await r.choose(trip, .selected)
      r.phone.onOpen { _, _, network in
        if !network { return }
        running.withLock { $0 = ($0.now + 1, max($0.most, $0.now + 1)) }
        await door.pass()
        running.withLock { $0.now -= 1 }
      }
    } body: { h in
      let all = ids.withLock { $0 }
      try await eventually { h.hasher.progress.value.fetching?.key == DeviceKey(all[2]) }
      #expect(h.hasher.progress.value.fetching?.name == "3.jpg")
      // Something else happens meanwhile.
      let other = h.rig.phone.add("5.jpg")
      try await h.rig.scanned()
      try await eventually { h.rig.phone.opened.contains(other) }
      try await Task.sleep(for: .milliseconds(50))
      #expect(h.rig.phone.opened.filter { $0.hasSuffix("network") }.count == 1)
      door.open()
      try await h.settled { $0.hashed == 4 && $0.inCloud == 1 }
      #expect(running.withLock { $0.most } == 1)
      #expect(!h.rig.phone.opened.contains("\(all[3]) network"))
      #expect(try await h.rig.row(all[0])?.checksum == sha1("bytes of 1.jpg"))
      // It may have been fetched and thrown away again.
      #expect(try await h.rig.row(all[0])?.isInCloud == true)
      #expect(h.hasher.progress.value.fetching == nil)
    }
  }

  @Test func videosAndPhotosAreAllowedApart() async throws {
    try await hashing(HashConditions(downloads: [.image])) { r in
      r.phone.offload(r.phone.add("v.mov", isVideo: true))
      r.phone.offload(r.phone.add("p.jpg"))
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
    } body: { h in
      try await h.settled { $0.hashed == 1 && $0.inCloud == 1 }
      h.rig.conditions.set(HashConditions(downloads: [.video]))
      try await h.settled { $0.hashed == 2 }
    }
  }

  @Test func leaveThatIsTakenBackEndsTheFetchAndBlamesNoPhoto() async throws {
    try await hashing(HashConditions(downloads: [.image])) { r in
      let id = r.phone.add("1.jpg")
      r.phone.offload(id)
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
      r.phone.onOpen { _, _, network in if network { try await Task.sleep(for: .seconds(3600)) } }
    } body: { h in
      try await eventually { h.rig.phone.opened.contains { $0.hasSuffix("network") } }
      h.rig.conditions.set(HashConditions())
      try await eventually { h.hasher.progress.value.fetching == nil && !h.hasher.progress.value.isRunning }
      let counts = try await h.rig.counts()
      #expect(counts.inCloud == 1 && counts.failed == [:])
    }
  }

  @Test func twoGigabytesStayFree() async throws {
    try await hashing(HashConditions(downloads: [.image])) { r in
      for i in 1...2 { r.phone.offload(r.phone.add("\(i).jpg")) }
      r.free.withLock { $0 = DeviceHasher.reserve - 1 }
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
    } body: { h in
      try await h.settled { $0.inCloud == 2 }
      #expect(h.hasher.progress.value.cloudWait == .noSpace)
      #expect(!h.rig.phone.opened.contains { $0.hasSuffix("network") })
      h.rig.free.withLock { $0 = DeviceHasher.reserve }
      try await h.settled { $0.hashed == 2 }
    }
  }

  /// Says how far it is, and then nothing until it is cancelled.
  private struct Fetching: PhotoReader {
    let started: @Sendable () -> Void

    func read(
      _: DeviceKey, _: PhotoPart, network: Bool, progress: @escaping @Sendable (Double) -> Void,
      take _: @escaping @Sendable (Data) throws -> Void
    ) async throws {
      if !network { throw PhotoReadError.inCloud }
      started()
      progress(0.5)
      try await Task.sleep(for: .seconds(3600))
    }
  }

  @Test func aFetchThatWouldFillTheDeviceEndsAndBlamesNoPhoto() async throws {
    try await rig { r in
      r.phone.offload(r.phone.add("1.jpg"))
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
      r.conditions.set(HashConditions(downloads: [.image]))
      let hasher = r.hasher(Fetching { r.free.withLock { $0 = DeviceHasher.reserve - 1 } })
      let task = Task { try await hasher.run(r.account) }
      try await eventually {
        if hasher.progress.value.fetching == nil { r.clock.advance(.milliseconds(500)) }
        return hasher.progress.value.cloudWait == .noSpace && hasher.progress.value.fetching == nil
      }
      #expect(try await r.counts().failed == [:])
      #expect(try await r.counts().inCloud == 1)
      task.cancel()
      _ = await task.result
    }
  }

  @Test func howFarAFetchIsCanBeSeen() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
      r.conditions.set(HashConditions(downloads: [.image]))
      let hasher = r.hasher(Fetching {})
      let task = Task { try await hasher.run(r.account) }
      try await eventually {
        if hasher.progress.value.fetching == nil { r.clock.advance(.milliseconds(500)) }
        return hasher.progress.value.fetching == CloudFetch(key: DeviceKey(id), name: "1.jpg", fraction: 0.5)
      }
      task.cancel()
      _ = await task.result
      #expect(hasher.progress.value == HashProgress())
    }
  }

  @Test func withoutANetworkTheyWaitAndNoPhotoIsBlamed() async throws {
    let isOnline = Mutex(false)
    try await hashing(HashConditions(downloads: [.image])) { r in
      r.phone.offload(r.phone.add("1.jpg"))
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
      r.phone.onOpen { _, _, network in if network, !isOnline.withLock({ $0 }) { throw PhotoReadError.noNetwork } }
    } body: { h in
      try await eventually { h.hasher.progress.value.cloudWait == .noNetwork }
      #expect(try await h.rig.counts().failed == [:])
      isOnline.withLock { $0 = true }
      try await eventually {
        h.rig.clock.advance(.seconds(60))
        return try await h.rig.counts().hashed == 1
      }
    }
  }

  @Test func aFetchThatFailsIsTheOnesFaultThatFailed() async throws {
    try await hashing(HashConditions(downloads: [.image])) { r in
      let all = (1...3).map { r.phone.add("\($0).jpg") }
      for id in all { r.phone.offload(id) }
      try await r.scanned()
      try await r.choose(Phone.recents, .selected)
      r.phone.onOpen { id, _, network in if network, id == all[1] { throw PhotoReadError.unreadable("broken") } }
    } body: { h in
      try await h.settled { $0.hashed == 2 && $0.failed == [.unreadable: 1] && $0.inCloud == 0 }
    }
  }

  // Inherited

  private func inherited(_ r: Rig, _ names: String...) async throws {
    for name in names { r.phone.add(name) }
    try await r.scanned()
    try await r.hashAll()
    try await r.db.write { try $0.run("UPDATE device_asset SET inherited = 1") }
  }

  @Test func inheritedChecksumsAreReadAgainWhileCharging() async throws {
    try await hashing { r in
      try await inherited(r, "1.jpg", "2.jpg")
    } body: { h in
      try await eventually { !h.hasher.progress.value.isRunning }
      try await Task.sleep(for: .milliseconds(50))
      #expect(h.rig.phone.opened == [])
      #expect(try await h.rig.counts().inherited == 2)
      h.rig.conditions.set(HashConditions(isCharging: true))
      try await h.settled { $0.hashed == 2 && $0.inherited == 0 }
    }
  }

  @Test func anInheritedChecksumThatIsWrongBecomesThePrevious() async throws {
    try await hashing(HashConditions(isCharging: true)) { r in
      try await inherited(r, "1.jpg")
      try await r.db.write { try $0.execute("UPDATE device_asset SET checksum = ?1", sha1("other")) }
    } body: { h in
      try await h.settled { $0.inherited == 0 && $0.hashed == 1 }
      let row = try await h.rig.index().first
      #expect(row?.checksum == sha1("bytes of 1.jpg") && row?.previous == sha1("other"))
    }
  }

  @Test func anInheritedChecksumThatCannotBeReadAgainStays() async throws {
    try await hashing(HashConditions(isCharging: true)) { r in
      try await inherited(r, "cloud.jpg", "broken.jpg")
      let ids = try await r.index().map(\.id)
      r.phone.offload(ids[1])
      r.phone.onOpen { id, _, _ in if id == ids[0] { throw PhotoReadError.unreadable("broken") } }
    } body: { h in
      try await eventually { try await h.rig.index().contains { $0.isInCloud } }
      try await eventually {
        h.rig.clock.advance(.milliseconds(500))
        return try await h.rig.index().allSatisfy { $0.checksum != nil && $0.isInherited }
      }
      #expect(try await h.rig.counts().hashed == 2)
      #expect(try await h.rig.counts().failed == [:])
    }
  }

  // Storing

  @Test func stoppingStoresWhatWasRead() async throws {
    let door = Door()
    try await hashing { r in
      let ids = (1...20).map { r.phone.add("\($0).jpg") }
      r.phone.onOpen { id, _, _ in if id == ids[0] { await door.pass() } }
    } body: { h in
      try await eventually { h.rig.phone.opened.count == 20 }
      try await Task.sleep(for: .milliseconds(100))
      // No timer ran.
      await h.stop()
      door.open()
      #expect(try await h.rig.counts().hashed == 19)
    }
  }

  @Test func whatWasHashedIsStoredInBatchesAndLittleIsLostWhenTheProcessDies() async throws {
    try await rig { r in
      for i in 1...400 { r.phone.add("\(i).jpg") }
      r.page = 500
      try await r.scanned()
      for isCommitted in [false, true] {
        for at in 0..<3 {
          r.mortal.state.withLock { $0 = .init(writes: 0, dieAt: at, isCommitted: isCommitted) }
          await #expect(throws: (any Error).self) { try await r.hasher().run(r.account) }
          try await r.restart()
          #expect(try await r.index().allSatisfy { $0.checksum == nil || $0.checksum == sha1("bytes of \($0.name)") })
        }
      }
      r.mortal.state.withLock { $0 = .init() }
      let hasher = r.hasher()
      let task = Task { try await hasher.run(r.account) }
      try await eventually {
        r.clock.advance(.milliseconds(500))
        return try await r.counts().hashed == 400
      }
      task.cancel()
      _ = await task.result
      #expect(r.mortal.state.withLock { $0.writes } < 60)
    }
  }

  @Test func aResultForAnotherVersionIsIgnored() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      let job = try await r.store.hashQueue(r.account, .local, now: 0, limit: 1, except: [])[0]
      r.phone.edit(id, "other")
      try await r.scanned()
      try await r.store.storeHashes([(job, .hashed(sha1: sha1("bytes of 1.jpg"), paired: nil, isLocal: true))])
      try await r.store.storeHashes([(job, .failed(.unreadable, retryAt: 5, giveUp: true))])
      try await r.store.storeHashes([(job, .inCloud(retryAt: 5))])
      let row = try await r.row(id)
      #expect(row?.checksum == nil && row?.state == "pending" && row?.isInCloud == false)
      #expect(try await r.failure(id) == nil)
    }
  }

  @Test func givingUpOnAnInheritedChecksumKeepsIt() async throws {
    try await rig { r in
      try await inherited(r, "1.jpg")
      let job = try await r.store.hashQueue(r.account, .inherited, now: 0, limit: 1, except: [])[0]
      try await r.store.storeHashes([(job, .failed(.unreadable, retryAt: 5, giveUp: true))])
      let row = try await r.index().first
      #expect(row?.state == "hashed" && row?.checksum != nil && row?.isInherited == true)
      #expect(try await r.store.hashQueue(r.account, .inherited, now: 4, limit: 1, except: []) == [])
      #expect(try await r.store.hashQueue(r.account, .inherited, now: 5, limit: 1, except: []).first?.attempts == 1)
    }
  }

  @Test func anUnavailablePhotoIsNotHashed() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      r.phone.pick(id, false)
      r.phone.access(.limited)
      try await r.scanned()
      #expect(try await r.store.hashQueue(r.account, .local, now: 0, limit: 9, except: []) == [])
      #expect(try await r.counts() == HashCounts())
    }
  }
}
