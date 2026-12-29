import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing
@testable import CoreDB
@testable import CoreDevice

/// 4.5, device index: what is looked at, what is kept and what may go. Real database.
struct ScannerTests {
  // What is looked at

  @Test func theFirstScanReadsEverythingTheNewestFirst() async throws {
    try await rig { r in
      for i in 1...10 { r.phone.add("\(i).jpg") }
      let seen = Mutex<[[Int]]>([])
      let scanner = DeviceScanner(r.phone, r.store, page: 4) { done, total in seen.withLock { $0.append([done, total]) } }
      let result = try await scanner.scan()
      #expect(result.isComplete && result.read.count == 10)
      #expect(try await r.names() == (1...10).map { "\($0).jpg" }.sorted())
      #expect(seen.withLock { $0 } == [[4, 10], [8, 10], [10, 10]])
    }
  }

  @Test func whatChangedSinceIsReadAndNothingElse() async throws {
    try await rig { r in
      let ids = (1...10).map { r.phone.add("\($0).jpg") }
      try await r.scanned()
      _ = r.phone.asked()
      r.phone.edit(ids[3], "edited")
      r.phone.add("11.jpg")
      try await r.scanned()
      let asked = r.phone.asked()
      #expect(asked.contains("photos 2") && !asked.contains("list"), "\(asked)")
      #expect(try await r.names().count == 11)
    }
  }

  @Test func aScanThatFindsNothingNewWritesNothing() async throws {
    try await rig { r in
      _ = r.phone.album("trip", [r.phone.add("1.jpg")])
      try await r.scanned()
      let before = try await r.db.write { $0.sql.totalChanges }
      let version = r.db.version
      try await r.scanned()
      try await r.scanned(full: true)
      #expect(try await r.db.write { $0.sql.totalChanges } == before)
      #expect(r.db.version == version)
    }
  }

  @Test func withoutATokenThatCanBeReadEverythingIsLookedAt() async throws {
    try await rig { r in
      let first = r.phone.add("1.jpg")
      r.phone.add("2.jpg")
      try await r.scanned()
      r.phone.delete(first)
      r.phone.forgetHistory()
      _ = r.phone.asked()
      try await r.scanned()
      #expect(r.phone.asked().contains("list"))
      #expect(try await r.names() == ["2.jpg"])
      // And from there on by the history again.
      _ = r.phone.asked()
      try await r.scanned()
      #expect(r.phone.asked() == ["token", "changes", "albums"])
    }
  }

  /// Also of a photo an app from before indexed, which did not know of bursts.
  @Test func aFullPassReadsAPhotoWhosePlaceInItsBurstIsAnother() async throws {
    try await rig { r in
      let ids = r.phone.burst("1.jpg", "2.jpg")
      try await r.scanned()
      func roles() async throws -> [Int64] {
        try await r.db.read { try $0.query("SELECT burst_role FROM device_asset ORDER BY name") { $0.long(0) } }
      }
      #expect(try await roles() == [0, 2])
      r.phone.cover(ids[1])
      _ = r.phone.asked()
      try await r.scanned(full: true)
      #expect(r.phone.asked().filter { $0.hasPrefix("photos") } == ["photos 2"])
      #expect(try await roles() == [2, 0])
    }
  }

  @Test func aFullPassReadsOnlyPhotosThatLookDifferent() async throws {
    try await rig { r in
      let ids = (1...5).map { r.phone.add("\($0).jpg") }
      try await r.scanned()
      r.phone.favorite(ids[0])
      _ = r.phone.asked()
      try await r.scanned(full: true)
      #expect(r.phone.asked().filter { $0.hasPrefix("photos") } == ["photos 1"])
      #expect(try await r.row(ids[0])?.isFavorite == true)
    }
  }

  @Test func whatHappensWhileItIsReadIsSeenByTheNextScan() async throws {
    try await rig { r in
      r.phone.add("1.jpg")
      let isDone = Mutex(false)
      r.phone.onRead { [phone = r.phone] _ in
        if isDone.withLock({ done in defer { done = true }; return done }) { return }
        phone.state.withLock { state in
          state.photos["late"] = Phone.Photo(id: "late", content: "x", name: "late.jpg", createdAt: 1, modifiedAt: 1)
          state.history.append((["late"], []))
        }
      }
      try await r.scanned()
      r.phone.onRead(nil)
      try await r.scanned()
      #expect(try await r.names() == ["1.jpg", "late.jpg"])
    }
  }

  // What may go

  @Test func aPhotoThatIsDeletedOrHiddenGoes() async throws {
    try await rig { r in
      let deleted = r.phone.add("deleted.jpg"), hidden = r.phone.add("hidden.jpg")
      r.phone.add("stays.jpg")
      try await r.scanned()
      r.phone.delete(deleted)
      r.phone.hide(hidden)
      try await r.scanned()
      #expect(try await r.index().map(\.name) == ["stays.jpg"])
    }
  }

  @Test func aPhotoThatWasDeletedAndPutBackStays() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      try await r.hashAll()
      let before = try await r.row(id)
      r.phone.delete(id)
      r.phone.delete(id, false)
      try await r.scanned()
      #expect(try await r.row(id) == before)
    }
  }

  @Test func underLimitedAccessNothingGoesAndEveryScanComparesEverything() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg"), b = r.phone.add("b.jpg"), c = r.phone.add("c.jpg")
      try await r.scanned()
      try await r.hashAll()
      let hashed = try await r.index().map(\.checksum)
      r.phone.pick(b, false)
      r.phone.pick(c, false)
      r.phone.access(.limited)
      try await r.scanned()
      #expect(try await r.names() == ["a.jpg"])
      #expect(try await r.unavailable() == ["b.jpg", "c.jpg"])
      #expect(try await r.index().map(\.checksum) == hashed)
      #expect(try await r.store.changeToken() == nil)
      // Picked again: no history tells.
      r.phone.pick(c)
      r.phone.pick(a, false)
      try await r.scanned()
      #expect(try await r.names() == ["c.jpg"])
      #expect(try await r.index().map(\.checksum) == hashed)
      // With all of them in sight again, what was deleted meanwhile goes.
      r.phone.delete(b)
      r.phone.access(.full)
      try await r.scanned()
      #expect(try await r.index().map(\.name).sorted() == ["a.jpg", "c.jpg"])
      #expect(try await r.unavailable() == [])
    }
  }

  @Test(arguments: [PhotoAccess.denied, .notAsked, .restricted])
  func withoutAccessEverythingIsFrozen(_ access: PhotoAccess) async throws {
    try await rig { r in
      _ = r.phone.album("trip", [r.phone.add("a.jpg")])
      try await r.scanned()
      try await r.hashAll()
      let before = try await r.index(), albums = try await r.albums()
      r.phone.access(access)
      let result = try await r.scan()
      #expect(result == ScanResult(access: access) && !result.isComplete)
      #expect(try await r.index() == before)
      #expect(try await r.albums() == albums)
      // And when it returns everything is looked at.
      r.phone.access(.full)
      _ = r.phone.asked()
      try await r.scanned()
      #expect(r.phone.asked().contains("list"))
      #expect(try await r.index() == before)
    }
  }

  @Test func accessThatEndsWhileItIsReadRemovesNothing() async throws {
    for full in [true, false] {
      try await rig { r in
        for i in 1...4 { r.phone.add("\(i).jpg") }
        try await r.scanned()
        let start = r.phone.reads
        r.phone.add("5.jpg")
        for at in 0..<12 {
          r.phone.access(.full)
          r.phone.onRead { [phone = r.phone] number in
            if number == start + at || at > 5 { phone.state.withLock { $0.access = .denied } }
          }
          let result = try await r.scan(full: full)
          r.phone.onRead(nil)
          #expect(try await r.index().count >= 4, "\(result) at \(at)")
          #expect(try await r.unavailable() == [])
        }
      }
    }
  }

  @Test func aLibraryThatIsSuddenlyEmptyIsNotBelieved() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      try await r.hashAll()
      r.phone.change { $0.isEmpty = true }
      try await r.scanned(full: true)
      #expect(try await r.unavailable() == ["1.jpg"])
      r.phone.change { $0.isEmpty = false }
      try await r.scanned()
      #expect(try await r.row(id)?.checksum == sha1("bytes of 1.jpg"))
      #expect(try await r.names() == ["1.jpg"])
    }
  }

  /// Or its photos would leave the timeline and the backup with the album that was selected.
  @Test func norAreTheAlbumsOfALibraryThatIsSuddenlyEmpty() async throws {
    try await rig { r in
      _ = r.phone.album("trip", [r.phone.add("1.jpg")])
      try await r.scanned()
      let before = try await r.albums()
      #expect(before.values.contains(["1.jpg"]), "\(before)")
      r.phone.change { $0.isEmpty = true }
      try await r.scanned(full: true)
      #expect(try await r.albums() == before)
      r.phone.change { $0.isEmpty = false }
      try await r.scanned()
      #expect(try await r.albums() == before)
    }
  }

  @Test func theLastPhotoOfALibraryGoesWhenItsDeletionIsKnown() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      r.phone.delete(id)
      try await r.scanned()
      #expect(try await r.index() == [])
    }
  }

  @Test func aReadThatFailsRemovesNothingAndKeepsTheToken() async throws {
    for full in [true, false] {
      for at in 0..<14 {
        try await rig { r in
          _ = r.phone.album("trip", [r.phone.add("1.jpg"), r.phone.add("2.jpg")])
          _ = r.phone.album("shared", [r.phone.add("s.jpg", shared: true)], shared: true)
          try await r.scanned()
          let token = try await r.store.changeToken()
          r.phone.add("3.jpg")
          let start = r.phone.reads
          r.phone.onRead { if $0 == start + at { throw LibraryUnavailable("broken") } }
          let result = try await r.scan(full: full)
          r.phone.onRead(nil)
          if result.failure != nil {
            #expect(result.failure == "broken")
            #expect(try await r.names().contains("1.jpg"))
            #expect(try await r.index().count >= 3)
            #expect(try await r.store.changeToken() == token)
          }
          try await r.scanned()
          #expect(try await r.names() == ["1.jpg", "2.jpg", "3.jpg", "s.jpg"])
        }
      }
    }
  }

  @Test func processDeathAtEveryWriteLosesNothing() async throws {
    for full in [true, false] {
      for isCommitted in [true, false] {
        for at in 0..<6 {
          try await rig { r in
            let ids = (1...6).map { r.phone.add("\($0).jpg") }
            let album = r.phone.album("trip", [ids[0]])
            try await r.scanned()
            r.phone.delete(ids[1])
            r.phone.edit(ids[2], "edited")
            r.phone.add("7.jpg")
            r.phone.members(album) { $0 = [ids[3]] }
            r.mortal.state.withLock { $0 = .init(writes: 0, dieAt: at, isCommitted: isCommitted) }
            _ = try await r.scan(full: full)
            try await r.restart()
            try await r.scanned()
            #expect(try await r.names() == ["1.jpg", "3.jpg", "4.jpg", "5.jpg", "6.jpg", "7.jpg"])
            #expect(try await r.row(ids[2])?.version.adjustedAt != nil)
            #expect(try await r.albums()["trip"] == ["4.jpg"])
          }
        }
      }
    }
  }

  // What a change means

  @Test func anEditLosesTheHashAndAFavoriteDoesNot() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      try await r.hashAll()
      r.phone.favorite(id)
      try await r.scanned()
      #expect(try await r.row(id)?.checksum == sha1("bytes of 1.jpg"))
      r.phone.edit(id, "edited")
      try await r.scanned()
      let row = try await r.row(id)
      #expect(row?.checksum == nil && row?.previous == sha1("bytes of 1.jpg"))
      try await r.hashAll()
      r.phone.revert(id, to: "bytes of 1.jpg")
      try await r.scanned()
      #expect(try await r.row(id)?.checksum == nil)
      #expect(try await r.row(id)?.previous == sha1("bytes of 1.jpg"), "the edit never was on the server")
    }
  }

  @Test func lookingAtOneReadsItWhateverTheHistorySays() async throws {
    try await rig { r in
      let id = r.phone.add("1.jpg")
      try await r.scanned()
      r.phone.edit(id, "edited")
      let token = try await r.store.changeToken()
      try await r.scanner.look([DeviceKey(id), DeviceKey("nowhere")])
      #expect(try await r.row(id)?.version.adjustedAt != nil)
      #expect(try await r.store.changeToken() == token)
      r.phone.delete(id)
      try await r.scanner.look([DeviceKey(id)])
      #expect(try await r.index().count == 1, "only a scan removes")
    }
  }

  // Albums

  @Test func aPhotoIsInSeveralAlbums() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg"), b = r.phone.add("b.mov", isVideo: true)
      let trip = r.phone.album("trip", [a, b])
      let other = r.phone.album("other", [a])
      r.phone.favorite(a)
      try await r.scanned()
      #expect(try await r.albums() == [
        "Recents": [], "Favorites": ["a.jpg"], "Videos": ["b.mov"], "trip": ["a.jpg", "b.mov"], "other": ["a.jpg"],
      ])
      r.phone.members(trip) { $0 = [b] }
      r.phone.members(other) { $0 += [b] }
      r.phone.favorite(a, false)
      r.phone.favorite(b)
      try await r.scanned()
      #expect(try await r.albums() == [
        "Recents": [], "Favorites": ["b.mov"], "Videos": ["b.mov"], "trip": ["b.mov"], "other": ["a.jpg", "b.mov"],
      ])
    }
  }

  @Test func aPhotoThatComesBackIsInTheAlbumsItWasIn() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg")
      r.phone.add("b.jpg")
      _ = r.phone.album("trip", [a])
      try await r.scanned()
      r.phone.hide(a)
      try await r.scanned()
      #expect(try await r.albums()["trip"] == [])
      r.phone.hide(a, false)
      try await r.scanned()
      #expect(try await r.albums()["trip"] == ["a.jpg"])
    }
  }

  @Test func albumsThatDidNotChangeAreNotReadAgain() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg")
      let trip = r.phone.album("trip", [a])
      _ = r.phone.album("other", [a])
      try await r.scanned()
      _ = r.phone.asked()
      r.phone.members(trip) { _ in }
      try await r.scanned()
      #expect(r.phone.asked().filter { $0.hasPrefix("members") || $0.hasPrefix("among") } == ["members \(trip)"])
    }
  }

  @Test func albumsAreRenamedAndDeletedAndTheirPhotosStay() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg")
      let trip = r.phone.album("trip", [a]), gone = r.phone.album("gone", [a])
      try await r.scanned()
      r.phone.rename(trip, "journey")
      r.phone.deleteAlbum(gone)
      try await r.scanned()
      #expect(Set(try await r.albums().keys) == ["Recents", "Favorites", "Videos", "journey"])
      #expect(try await r.names() == ["a.jpg"])
    }
  }

  @Test func anAlbumSomebodyChoseStaysListedEmptyAfterItIsDeleted() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg"), gone = r.phone.album("gone", [a])
      try await r.scanned()
      try await r.choose(gone, .excluded)
      r.phone.deleteAlbum(gone)
      try await r.scanned()
      #expect(try await r.albums()["gone"] == [])
      try await r.choose(gone, .none)
      try await r.scanned()
      #expect(try await r.albums()["gone"] == nil)
    }
  }

  /// An album whose photos cannot all be seen has not lost them, or an excluded photo would be backed up.
  @Test func underLimitedAccessAlbumsOnlyGain() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg"), b = r.phone.add("b.jpg")
      let trip = r.phone.album("trip", [a]), hidden = r.phone.album("hidden", [b])
      try await r.scanned()
      r.phone.pick(a, false)
      r.phone.members(trip) { $0 = [b] }
      r.phone.deleteAlbum(hidden)
      r.phone.access(.limited)
      try await r.scanned()
      #expect(try await r.albums()["trip"] == ["a.jpg", "b.jpg"])
      #expect(try await r.albums()["hidden"] == ["b.jpg"])
    }
  }

  @Test func manyChangesAtOnceReadSmartAlbumsWhole() async throws {
    try await rig { r in
      r.page = 500
      r.phone.add("0.jpg")
      try await r.scanned()
      _ = r.phone.asked()
      for i in 1...2_001 { r.phone.add("\(i).mov", isVideo: true) }
      try await r.scanned()
      let asked = r.phone.asked()
      #expect(asked.contains("members \(Phone.videos)") && !asked.contains("among \(Phone.videos)"))
      #expect(try await r.albums()["Videos"]?.count == 2_001)
    }
  }

  // iCloud shared albums

  @Test func sharedAlbumsAreRecheckedBecauseTheHistoryOmitsThem() async throws {
    try await rig { r in
      let a = r.phone.add("a.jpg"), s = r.phone.add("s.jpg", shared: true), t = r.phone.add("t.jpg", shared: true)
      let shared = r.phone.album("family", [s], shared: true)
      try await r.scanned()
      #expect(try await r.names() == ["a.jpg", "s.jpg"])
      #expect(try await r.row(s)?.isShared == true)
      #expect(try await r.row(a)?.isShared == false)
      r.phone.members(shared) { $0 = [t] }
      try await r.scanned()
      #expect(try await r.names() == ["a.jpg", "t.jpg"])
      #expect(try await r.albums()["family"] == ["t.jpg"])
      r.phone.deleteAlbum(shared)
      try await r.scanned()
      #expect(try await r.names() == ["a.jpg"])
    }
  }

  @Test func aSharedPhotoThatChangedIsReadAgain() async throws {
    try await rig { r in
      let s = r.phone.add("s.jpg", shared: true)
      _ = r.phone.album("family", [s], shared: true)
      try await r.scanned()
      r.phone.edit(s, "edited")
      try await r.scanned()
      #expect(try await r.row(s)?.version.adjustedAt != nil)
    }
  }

  @Test func whichAlbumsAPhotoIsInLeavesSharedAlbumsAlone() async throws {
    try await rig { r in
      let s = r.phone.add("s.jpg", shared: true)
      _ = r.phone.album("family", [s], shared: true)
      try await r.scanned()
      try await r.store.setAlbums([DeviceKey(s): []])
      #expect(try await r.albums()["family"] == ["s.jpg"])
    }
  }

  @Test func scansComeOneAfterTheOther() async throws {
    try await rig { r in
      for i in 1...20 { r.phone.add("\(i).jpg") }
      try await withThrowingTaskGroup(of: ScanResult.self) { group in
        for _ in 0..<8 { group.addTask { try await r.scanner.scan() } }
        for try await result in group { #expect(result.isComplete) }
      }
      #expect(try await r.names().count == 20)
      _ = r.phone.asked()
      let scanner = r.scanner
      try await withThrowingTaskGroup(of: ScanResult.self) { group in
        for _ in 0..<8 { group.addTask { try await scanner.scan() } }
        for try await result in group { #expect(result.isComplete) }
      }
      #expect(r.phone.asked() == (0..<8).flatMap { _ in ["token", "changes", "albums"] })
    }
  }
}
