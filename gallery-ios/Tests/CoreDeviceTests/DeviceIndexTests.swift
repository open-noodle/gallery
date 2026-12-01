import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB
@testable import CoreDevice

/// When it looks, for whom it hashes, and what screens are told.
struct DeviceIndexTests {
  struct Running {
    let rig: Rig
    let index: DeviceIndex
    let session: LiveValue<SessionState>
    let foreground: LiveValue<Bool>

    /// Lets scans follow each other and hashes be stored.
    func eventually(_ what: String = "", sourceLocation: SourceLocation = #_sourceLocation, _ condition: () async throws -> Bool) async throws {
      try await CoreDeviceTests.eventually(what, sourceLocation: sourceLocation) {
        rig.clock.advance(.milliseconds(250))
        return try await condition()
      }
    }

    /// For what waits for a scan, which waits for the one before it to be a while ago.
    func advancing<T: Sendable>(_ body: @Sendable () async -> T) async -> T {
      let advancing = Task {
        while !Task.isCancelled {
          rig.clock.advance(.milliseconds(250))
          try? await Task.sleep(for: .milliseconds(1))
        }
      }
      defer { advancing.cancel() }
      return await body()
    }
  }

  private func running(
    signedIn: Bool = true, inFront: Bool = true, prepare: (Rig) async throws -> Void = { _ in }, body: (Running) async throws -> Void
  ) async throws {
    try await rig { r in
      try await prepare(r)
      let session = LiveValue<SessionState>(signedIn ? .active(Session(account: r.account, generation: 1)) : .signedOut)
      let foreground = LiveValue(inFront)
      let index = DeviceIndex(
        r.phone, r.phone, r.store, session: session, foreground: foreground, conditions: r.conditions, freeSpace: { .max },
        clock: r.clock, now: { r.wall.withLock { $0 } }, onProblem: { what, _ in r.problems.withLock { $0.append(what) } }
      )
      index.start()
      do {
        try await body(Running(rig: r, index: index, session: session, foreground: foreground))
      } catch {
        await index.stop()
        throw error
      }
      await index.stop()
    }
  }

  // When it looks

  @Test func itLooksAtTheStartAndWheneverTheLibraryChanges() async throws {
    try await running { r in r.phone.add("1.jpg") } body: { w in
      try await w.eventually { try await w.rig.names() == ["1.jpg"] }
      w.rig.phone.add("2.jpg")
      try await w.eventually { try await w.rig.names() == ["1.jpg", "2.jpg"] }
      try await w.eventually { w.index.index.value.phase == .upToDate }
      #expect(w.index.index.value.completedAt == 0)
    }
  }

  @Test func inTheBackgroundItLooksOnlyWhenAskedAndOnReturningAtOnce() async throws {
    try await running(inFront: false) { r in r.phone.add("1.jpg") } body: { w in
      for _ in 0..<20 {
        w.rig.clock.advance(.seconds(1))
        try await Task.sleep(for: .milliseconds(2))
      }
      #expect(try await w.rig.names() == [])
      await w.advancing { await w.index.refresh() }
      #expect(try await w.rig.names() == ["1.jpg"])
      w.rig.phone.add("2.jpg")
      w.foreground.set(true)
      try await w.eventually { try await w.rig.names() == ["1.jpg", "2.jpg"] }
      w.foreground.set(false)
      try await w.eventually { w.rig.phone.state.withLock { $0.listeners.isEmpty } }
    }
  }

  @Test func refreshReturnsWhenWhatIsThereIsIndexed() async throws {
    try await running { _ in } body: { w in
      try await w.eventually { w.index.index.value.phase == .upToDate }
      for i in 1...5 {
        w.rig.phone.add("\(i).jpg")
        await w.advancing { await w.index.refresh() }
        #expect(try await w.rig.names().count == i)
      }
    }
  }

  @Test(.timeLimit(.minutes(2))) func afterItStoppedNobodyWaitsForItForEver() async throws {
    try await rig { r in
      let isReading = DispatchSemaphore(value: 0), isBlocked = Mutex(true)
      r.phone.onRead { _ in if isBlocked.withLock({ blocked in defer { blocked = false }; return blocked }) { isReading.wait() } }
      let index = DeviceIndex(
        r.phone, r.phone, r.store, session: LiveValue(.signedOut), foreground: LiveValue(true), conditions: r.conditions,
        freeSpace: { .max }, clock: r.clock
      )
      index.start()
      try await eventually { !isBlocked.withLock { $0 } }
      // While one scan runs, these wait for the next, which never comes.
      let callers = (0..<20).map { _ in Task { await index.refresh() } }
      try await Task.sleep(for: .milliseconds(50))
      let stopping = Task { await index.stop() }
      try await Task.sleep(for: .milliseconds(20))
      isReading.signal()
      await stopping.value
      for caller in callers { await caller.value }
      await index.refresh()
    }
  }

  @Test func aLibraryThatCannotBeReadIsTriedAgainAndSaysSo() async throws {
    let isBroken = Mutex(true)
    try await running { r in
      r.phone.add("1.jpg")
      r.phone.onRead { _ in if isBroken.withLock({ $0 }) { throw LibraryUnavailable("starting") } }
    } body: { w in
      try await CoreDeviceTests.eventually { w.index.index.value.phase == .failed("starting") }
      // Nothing asks but the times to wait.
      try await CoreDeviceTests.eventually {
        w.rig.clock.advance(.seconds(2))
        return w.rig.problems.withLock { $0.filter { $0 == "photo library" }.count } >= 3
      }
      isBroken.withLock { $0 = false }
      // After the last of them only the next return to the app asks.
      w.foreground.set(false)
      try await w.eventually { w.rig.phone.state.withLock { $0.listeners.isEmpty } }
      w.foreground.set(true)
      try await w.eventually { try await w.rig.names() == ["1.jpg"] }
      try await w.eventually { w.index.index.value.phase == .upToDate }
    }
  }

  // Access

  @Test func accessAndItsChangesAreTold() async throws {
    try await running { r in
      r.phone.add("1.jpg")
      r.phone.access(.notAsked)
    } body: { w in
      try await w.eventually { w.index.index.value.phase == .noAccess }
      #expect(w.index.hashing.value.phase == .noAccess)
      #expect(w.rig.phone.state.withLock { $0.listeners.isEmpty }, "watching may ask the user")
      let access = await w.advancing { await w.index.requestAccess() }
      #expect(access == .full)
      #expect(w.index.index.value.access == .full)
      #expect(try await w.rig.names() == ["1.jpg"])
      try await w.eventually { w.index.hashing.value.counts.hashed == 1 }
      w.rig.phone.access(.denied)
      try await w.eventually { w.index.index.value.access == .denied && w.index.hashing.value.phase == .noAccess }
      #expect(try await w.rig.names() == ["1.jpg"])
      // Nobody watches a library that may not be read; it is looked at again on returning.
      try await w.eventually { w.rig.phone.state.withLock { $0.listeners.isEmpty } }
      w.rig.phone.access(.limited)
      w.foreground.set(false)
      try await w.eventually { w.rig.phone.state.withLock { $0.listeners.isEmpty } }
      w.foreground.set(true)
      try await w.eventually { w.index.index.value.access == .limited && w.index.index.value.phase == .upToDate }
    }
  }

  @Test func photosPickedInTheSystemsPickerAreThereWhenItCloses() async throws {
    try await running { r in
      for i in 1...3 { r.phone.pick(r.phone.add("\(i).jpg"), false) }
      r.phone.access(.limited)
    } body: { w in
      try await w.eventually { w.index.index.value.phase == .upToDate }
      #expect(try await w.rig.names() == [])
      await w.advancing { await w.index.pickMore() }
      #expect(try await w.rig.names().count == 3)
    }
  }

  // For whom it hashes

  @Test func nothingIsHashedBeforeSomebodySignedInAndNothingAfterTheySignedOut() async throws {
    try await running(signedIn: false) { r in r.phone.add("1.jpg") } body: { w in
      try await w.eventually { w.index.index.value.phase == .upToDate }
      #expect(w.index.hashing.value.phase == .signedOut)
      #expect(w.rig.phone.opened == [])
      w.session.set(.active(Session(account: w.rig.account, generation: 1)))
      try await w.eventually { w.index.hashing.value.counts.hashed == 1 && w.index.hashing.value.phase == .upToDate }
      w.session.set(.signedOut)
      try await w.eventually { w.index.hashing.value.phase == .signedOut }
      w.rig.phone.add("2.jpg")
      try await w.eventually { try await w.rig.names().count == 2 }
      #expect(w.rig.phone.opened.count == 1)
      #expect(w.index.hashing.value.counts == HashCounts())
    }
  }

  @Test func choosingAlbumsStartsHashingAgain() async throws {
    let albums = Mutex("")
    let door = Door()
    try await running { r in
      let ids = (1...3).map { r.phone.add("\($0).jpg") }
      let album = r.phone.album("screenshots", [ids[0], ids[1]])
      albums.withLock { $0 = album }
      r.phone.onOpen { id, _, _ in if id == ids[0] { await door.pass() } }
    } body: { w in
      try await w.eventually { w.index.hashing.value.counts.hashed == 2 }
      #expect(w.index.hashing.value.phase == .running)
      // What is being read is not wanted any more.
      try await w.index.choose(w.rig.account, [albums.withLock { $0 }: .excluded])
      try await w.eventually { w.index.hashing.value.phase == .upToDate && w.index.hashing.value.counts.hashed == 1 }
      let opened = w.rig.phone.opened.count
      try await w.index.choose(w.rig.account, [albums.withLock { $0 }: .none])
      try await w.eventually { w.rig.phone.opened.count > opened }
      door.open()
      try await w.eventually { w.index.hashing.value.counts.hashed == 3 }
    }
  }

  @Test func recentsCannotBeExcludedAndNothingElseOfThatChoiceHappens() async throws {
    try await running { r in _ = r.phone.album("trip", [r.phone.add("1.jpg")]) } body: { w in
      try await w.eventually { w.index.index.value.phase == .upToDate }
      let trip = try #require(try await list(w).first { $0.name == "trip" })
      await #expect(throws: DeviceCatalogError.recentsCannotBeExcluded) {
        try await w.index.choose(w.rig.account, [Phone.recents: .excluded, trip.id: .excluded])
      }
      #expect(try await list(w).allSatisfy { $0.selection == .none })
      try await w.index.choose(w.rig.account, [Phone.recents: .selected, trip.id: .excluded])
      #expect(try await list(w).map(\.selection) == [.selected, .excluded, .none, .none])
    }
  }

  private func list(_ w: Running, _ account: AccountKey? = nil) async throws -> [DeviceAlbum] {
    for try await albums in w.index.albums(account ?? w.rig.account) { return albums }
    return []
  }

  @Test func albumsHaveCountsAndChoicesPerAccount() async throws {
    try await running { r in
      let a = r.phone.add("a.jpg"), b = r.phone.add("b.jpg"), s = r.phone.add("s.jpg", shared: true)
      _ = r.phone.album("trip", [a, b])
      _ = r.phone.album("family", [s], shared: true)
    } body: { w in
      try await w.eventually { w.index.index.value.phase == .upToDate }
      let albums = try await list(w)
      #expect(albums.map(\.name) == ["Recents", "trip", "family", "Favorites", "Videos"])
      #expect(albums.map(\.count) == [2, 2, 1, 0, 0])
      #expect(albums.map(\.kind) == [.library, .user, .shared, .smart, .smart])
      #expect(albums[1].newest != nil && albums[1].newestAt != nil && albums[0].newest == albums[1].newest)
      try await w.index.choose(w.rig.account, [albums[1].id: .selected, albums[2].id: .excluded])
      #expect(try await list(w).map(\.selection) == [.none, .selected, .excluded, .none, .none])
      let other = AccountKey(userId: RemoteId(high: 2, low: 2), local: "here")
      #expect(try await list(w, other).allSatisfy { $0.selection == .none })
      for try await albums in w.index.albums(nil) {
        #expect(albums.allSatisfy { $0.selection == .none })
        break
      }
    }
  }

  @Test func albumsAreToldAgainWhenTheyLoseAPhoto() async throws {
    let album = Mutex("")
    try await running { r in
      let a = r.phone.add("a.jpg"), b = r.phone.add("b.jpg"), trip = r.phone.album("trip", [a, b])
      album.withLock { $0 = trip }
    } body: { w in
      let trip = album.withLock { $0 }
      try await w.eventually { w.index.index.value.phase == .upToDate }
      let counts = LiveValue<[Int]>([])
      let watching = Task {
        for try await albums in w.index.albums(w.rig.account) {
          if let count = albums.first(where: { $0.id == trip })?.count { counts.update { $0.append(count) } }
        }
      }
      try await w.eventually { counts.value.last == 2 }
      w.rig.phone.members(trip) { $0.removeLast() }
      try await w.eventually { counts.value.last == 1 }
      watching.cancel()
      _ = await watching.result
    }
  }

  // iCloud ids

  @Test func iCloudIdsAreResolvedWithTheScanAndMissingOnesAskedAgain() async throws {
    let ids = Mutex<[String]>([])
    try await running { r in
      let all = (1...4).map { r.phone.add("\($0).jpg") }
      ids.withLock { $0 = all }
      r.phone.cloudId(all[0], .known("guid:1:hash"))
      r.phone.cloudId(all[1], .incomplete)
    } body: { w in
      let all = ids.withLock { $0 }
      func stored() async throws -> [String?] {
        try await w.rig.db.read { try $0.query("SELECT cloud_id FROM device_asset ORDER BY created_at") { $0.textOrNil(0) } }
      }
      try await w.eventually { try await stored() == ["guid:1:hash", nil, nil, nil] }
      // Half of one is asked about with every scan, none only once.
      w.rig.phone.cloudId(all[1], .known("guid:2:hash"))
      w.rig.phone.cloudId(all[2], .known("guid:3:hash"))
      _ = w.rig.phone.asked()
      w.rig.phone.add("5.jpg")
      try await w.eventually { try await stored() == ["guid:1:hash", "guid:2:hash", nil, nil, nil] }
      let asked = Set(w.rig.phone.asked().filter { $0.hasPrefix("cloud") })
      #expect(!asked.isEmpty && asked.isSubset(of: ["cloud ids 1", "cloud ids 2"]), "\(asked)")
      // A new process asks all of them again.
      let again = CloudIds(w.rig.phone, w.rig.store)
      try await again.resolve([])
      #expect(try await stored() == ["guid:1:hash", "guid:2:hash", "guid:3:hash", nil, nil])
    }
  }

  @Test func aHashIsInheritedFromTheServersPhotoAndIsMarked() async throws {
    let ids = Mutex("")
    try await running(signedIn: false) { r in
      let id = r.phone.add("1.jpg")
      ids.withLock { $0 = id }
      r.phone.cloudId(id, .known("guid:1:hash"))
    } body: { w in
      let id = ids.withLock { $0 }
      try await w.eventually { w.index.index.value.phase == .upToDate }
      // The server tells of it afterwards.
      let created = try #require(try await w.rig.row(id)).version.createdAt
      try await w.rig.server(has: sha1("there"), "guid:1:hash", created)
      try await CoreDeviceTests.eventually {
        w.rig.clock.advance(.seconds(2))
        return try await w.rig.row(id)?.isInherited == true
      }
      #expect(try await w.rig.row(id)?.checksum == sha1("there"))
    }
  }

  // For downloads (16.6)

  /// Hashed at once, although nobody is signed in and the hasher does not run, and then the server's: nothing is sent.
  @Test func aPhotoTheAppSavedIsHashedAtOnceAndNotBackedUpAgain() async throws {
    try await running(signedIn: false) { _ in } body: { w in
      try await w.eventually { w.index.index.value.phase == .upToDate }
      let account = w.rig.account, session = Session(account: account, generation: 1)
      try await w.rig.db.write { tx in
        try tx.startSession(session)
        var row = RemoteAssetRow(
          id: RemoteId(high: 5, low: 5), ownerId: account.userId, checksum: sha1("the download"), name: "1.jpg", type: "image",
          visibility: "timeline", createdAt: 1, updatedAt: 1
        )
        row.uploadedAt = 1
        try tx.upsertAssets([row], viewer: account.userId, now: 5, zone: .gmt)
        try tx.completeSync(session, now: 5)
      }
      try await w.rig.choose(Phone.recents, .selected)
      let id = w.rig.phone.add("1.jpg", content: "the download", video: "moving")
      let saved = SavedPhotos(w.index, w.rig.phone, w.rig.phone)
      #expect(await w.advancing { await saved.take([DeviceKey(id), DeviceKey("nowhere")]) } == 1)
      let row = try #require(try await w.rig.row(id))
      #expect(row.checksum == sha1("the download") && row.paired == sha1("moving") && !row.isInherited)
      guard case let .page(items, _) = try await w.rig.db.read({ try $0.backupWork(session, limit: 10, hashedOnly: false) }) else {
        Issue.record("no plan")
        return
      }
      #expect(items.allSatisfy { $0.device != DeviceKey(id) || $0.task != .upload })
    }
  }

  // For the uploader

  @Test func theUploaderReadsTheVersionAgainAndStoresWhatItSent() async throws {
    try await running(signedIn: false) { _ in } body: { w in
      let id = w.rig.phone.add("1.jpg"), key = DeviceKey(id)
      try await w.eventually { try await w.rig.names() == ["1.jpg"] }
      let version = try #require(try await w.index.currentVersion(key))
      #expect(try await w.index.storeChecksum(key, version, sha1: sha1("sent"), paired: nil))
      #expect(try await w.rig.row(id)?.checksum == sha1("sent"))
      try await w.index.rememberUploaded(key, sha1: sha1("sent"))
      #expect(try await w.rig.row(id)?.previous == sha1("sent"))
      w.rig.phone.edit(id, "edited")
      #expect(try await w.index.currentVersion(key) != version)
      try await w.eventually { try await w.rig.row(id)?.checksum == nil }
      #expect(try await w.index.storeChecksum(key, version, sha1: sha1("sent"), paired: nil) == false)
      w.rig.phone.delete(id)
      #expect(try await w.index.currentVersion(key) == nil)
      #expect(try await w.index.storeChecksum(DeviceKey("nowhere"), version, sha1: sha1("x"), paired: nil) == false)
    }
  }
}
