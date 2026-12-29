@testable import CoreAPI
@testable import CoreDB
@testable import CoreDevice
import CoreLocation
import CoreModel
import CryptoKit
import Foundation
import GalleryPhotos
import Photos
import Synchronization
import Testing

/// The index and the hashes against the photo library of a simulator. With access taken away or limited, the tests of
/// `AccessTests` run instead (tools/photo-library.sh).
extension OnePhotoLibrary {
  @Suite(.enabled(if: PHPhotoLibrary.authorizationStatus(for: .readWrite) == .authorized)) struct LibraryTests {
    let library = SystemPhotoLibrary()
    let reader = SystemPhotoReader()

    private func index(_ body: (DeviceStore, DeviceScanner, CoreDatabase) async throws -> Void) async throws {
      let folder = try Media.folder()
      let db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path)
      let store = DeviceStore(db)
      try await body(store, DeviceScanner(library, store), db)
      await db.close()
    }

    private func ids(_ db: CoreDatabase) async throws -> Set<String> {
      Set(try await db.read { try $0.query("SELECT id FROM device_asset WHERE available = 1") { $0.text(0) } })
    }

    private func albums(_ db: CoreDatabase, of id: String) async throws -> Set<String> {
      Set(try await db.read {
        try $0.query("""
          SELECT a.name FROM device_album a JOIN device_album_asset m ON m.album_key = a.album_key
          JOIN device_asset d ON d.row_key = m.row_key WHERE d.id = ?1 AND a.kind = 'user'
          """, id) { $0.text(0) }
      })
    }

    private func everything() -> Set<String> {
      var ids = Set<String>()
      let options = PHFetchOptions()
      options.includeAllBurstAssets = true
      let all = PHAsset.fetchAssets(with: options)
      all.enumerateObjects { asset, _, _ in ids.insert(asset.localIdentifier) }
      return ids
    }

    // Scans

    @Test func aFullPassFindsEverythingAndASecondFindsNothingNew() async throws {
      let photo = try await Person.photo(), live = try await Person.livePhoto()
      try await index { store, scanner, db in
        #expect(try await scanner.scan().isComplete)
        let found = try await ids(db)
        #expect(found == everything() && found.isSuperset(of: [photo, live]))
        let again = try await scanner.scan(full: true)
        #expect(again.isComplete && again.read.isEmpty)
        #expect(try await store.changeToken() != nil)
      }
    }

    /// Issue 1626. Photos shows one of them; the others are photos all the same, in the albums that one is in.
    @Test func everyFrameOfABurstIsAPhotoAndCanBeRead() async throws {
      let before = try await Person.burst(4), keys = before.map { DeviceKey($0) }
      let album = try await Person.album("S7 burst", [before[0]])
      #expect(Set(keys).isSubset(of: Set(try await library.list().map(\.key))))
      let photos = try await library.photos(keys)
      #expect(photos.map(\.key) == keys && photos.map(\.burst?.role) == [.cover, .rest, .rest, .rest])
      let burst = try #require(photos[0].burst?.id)
      #expect(photos.allSatisfy { $0.burst?.id == burst })
      #expect(Set(try await library.frames(ofBurst: burst)) == Set(keys))
      #expect(Set(try await library.members(of: album)) == Set(keys))
      #expect(Set(try await library.members(of: album, among: [keys[2]])) == [keys[2]])
      let pictures = SystemPhotoPictures()
      for key in keys {
        let count = Mutex(0)
        try await reader.read(key, .current, network: false, progress: { _ in }) { data in count.withLock { $0 += data.count } }
        #expect(count.withLock { $0 } > 0)
        _ = try await pictures.picture(key, version: nil, side: 64, network: false)
      }
      try await index { _, scanner, db in
        #expect(try await scanner.scan().isComplete)
        #expect(try await ids(db).isSuperset(of: before))
        for id in before { #expect(try await albums(db, of: id) == ["S7 burst"]) }
        // One taken since is found by the history.
        let new = try await Person.burst(3)
        #expect(try await scanner.scan().isComplete)
        #expect(try await ids(db).isSuperset(of: new))
        // So is the album its cover was put in, and what the cover alone was told of.
        try await Person.put([new[0]], in: album)
        try await Person.favorite(new[0])
        #expect(try await scanner.scan().isComplete)
        for id in new { #expect(try await albums(db, of: id) == ["S7 burst"]) }
        let favorites = try await db.read {
          try $0.query("""
            SELECT d.id FROM device_album a JOIN device_album_asset m ON m.album_key = a.album_key
            JOIN device_asset d ON d.row_key = m.row_key WHERE a.kind = 'smart' AND a.name = 'Favorites'
            """) { $0.text(0) }
        }
        #expect(Set(favorites).isSuperset(of: new))
        let again = try await scanner.scan(full: true)
        #expect(again.isComplete && again.read.isDisjoint(with: Set((before + new).map { DeviceKey($0) })))
      }
    }

    @Test func theHistoryTellsOfEveryKindOfChange() async throws {
      let edited = try await Person.photo(), favorite = try await Person.photo()
      let album = try await Person.album("S7 trip", [edited])
      try await index { store, scanner, db in
        #expect(try await scanner.scan().isComplete)
        #expect(try await albums(db, of: edited) == ["S7 trip"])
        try await Person.edit(edited)
        try await Person.favorite(favorite)
        let new = try await Person.photo()
        let result = try await scanner.scan()
        // The library may still be busy with what other tests added.
        #expect(result.isComplete && result.read.isSuperset(of: [DeviceKey(edited), DeviceKey(favorite), DeviceKey(new)]))
        #expect(try await ids(db) == everything())
        let row = try await db.read { try $0.single("SELECT adjusted_at IS NOT NULL, other_parts FROM device_asset WHERE id = ?1", edited) { ($0.bool(0), $0.int(1)) } }
        #expect(row?.0 == true && row?.1 == 1)
        let smart = try await db.read {
          try $0.query("""
            SELECT a.name FROM device_album a JOIN device_album_asset m ON m.album_key = a.album_key
            JOIN device_asset d ON d.row_key = m.row_key WHERE d.id = ?1 AND a.kind = 'smart'
            """, favorite) { $0.text(0) }
        }
        #expect(smart.contains("Favorites"))
        // Albums.
        try await Person.put([new], in: album)
        try await Person.take([edited], outOf: album)
        try await Person.rename(album, "S7 journey")
        #expect(try await scanner.scan().isComplete)
        #expect(try await albums(db, of: new) == ["S7 journey"])
        #expect(try await albums(db, of: edited) == [])
        _ = try await Person.album("S7 other", [new])
        #expect(try await scanner.scan().isComplete)
        #expect(try await albums(db, of: new) == ["S7 journey", "S7 other"])
        // What the history led to is what there is.
        let again = try await scanner.scan(full: true)
        #expect(again.isComplete && again.read.isEmpty)
        #expect(try await store.known(nil).count == everything().count)
      }
    }

    @Test func aTokenThatIsNoTokenMeansAFullPass() async throws {
      #expect(try await library.changes(since: Data("nonsense".utf8)) == nil)
      let token = try await library.token()
      #expect(try await library.changes(since: token) == LibraryChanges())
      let id = try await Person.photo()
      #expect(try await library.changes(since: token)?.touched.contains(DeviceKey(id)) == true)
    }

    @Test func albumsAreOfTheRightKind() async throws {
      let album = try await Person.album("S7 kinds")
      let all = try await library.albums()
      #expect(all.filter { $0.kind == .library }.count == 1)
      #expect(all.first { $0.id == album }?.kind == .user)
      let names = Set(all.filter { $0.kind == .smart }.map(\.name))
      #expect(names.isSuperset(of: ["Favorites", "Videos", "Screenshots", "Live Photos"]), "\(names)")
      #expect(!names.contains("Hidden") && !names.contains("Recovered"))
      #expect(try await library.members(of: "nowhere") == [])
    }

    @Test func thePhotosAreListedTheNewestFirst() async throws {
      let old = try await Person.photo(at: Date(timeIntervalSince1970: 500)), new = try await Person.photo()
      let list = try await library.list()
      #expect(list.map(\.look.createdAt) == list.map(\.look.createdAt).sorted(by: >))
      let keys = list.map(\.key.localIdentifier)
      #expect(try #require(keys.firstIndex(of: new)) < (try #require(keys.firstIndex(of: old))))
      #expect(list.last?.look.createdAt ?? 0 <= 500_000)
    }

    @Test func whatIsListedIsWhatIsRead() async throws {
      _ = try await Person.photo(place: CLLocation(latitude: 1.5, longitude: -2.25))
      let list = try await library.list()
      let photos = try await library.photos(list.map(\.key))
      #expect(photos.count == list.count)
      for (entry, photo) in zip(list, photos) {
        #expect(entry.key == photo.key)
        let v = photo.version
        #expect(entry.look == PhotoLook(
          modifiedAt: photo.modifiedAt, createdAt: v.createdAt, width: v.width, height: v.height, isFavorite: photo.isFavorite, burst: photo.burst
        ))
      }
    }

    @Test func cloudIdsAreAskedFor() async throws {
      let id = try await Person.photo()
      let found = try await library.cloudIds([DeviceKey(id)])
      print("S7 cloud id in a simulator without an iCloud account: \(found)")
      #expect(found.keys.contains(DeviceKey(id)))
    }

    // New photos

    @Test func aNewPhotoIsInTheIndexAndHashedWhileTheAppIsOpenAndOnReturning() async throws {
      let folder = try Media.folder()
      let db = try await CoreDatabase.open(path: folder.appendingPathComponent("core.sqlite").path)
      let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "here")
      let foreground = LiveValue(true)
      let index = DeviceIndex(
        library, reader, DeviceStore(db), session: LiveValue(SessionState.active(Session(account: account, generation: 1))), foreground: foreground,
        conditions: LiveValue(HashConditions()), freeSpace: { freeSpace() }
      )
      index.start()
      _ = await index.index.first { $0.phase == .upToDate }
      func arrival(_ id: String, _ hashed: Bool = false) async throws -> Duration {
        let start = ContinuousClock.now
        while true {
          let state = try await db.read { try $0.single("SELECT state FROM device_asset WHERE id = ?1", id) { $0.text(0) } }
          if let state, !hashed || state == "hashed" { return ContinuousClock.now - start }
          if ContinuousClock.now - start > .seconds(120) { throw CocoaError(.fileNoSuchFile) }
          try await Task.sleep(for: .milliseconds(5))
        }
      }
      let open = try await Person.photo()
      print("S7 a new photo with the app open: in the index after \(try await arrival(open)), hashed after \(try await arrival(open, true)) more")
      foreground.set(false)
      try await Task.sleep(for: .milliseconds(500))
      let away = try await Person.photo()
      try await Task.sleep(for: .milliseconds(500))
      #expect(try await !ids(db).contains(away))
      foreground.set(true)
      print("S7 on returning: in the index after \(try await arrival(away))")
      await index.stop()
      await db.close()
    }

    // Reading

    private func bytes(_ id: String, _ part: PhotoPart = .current) async throws -> Data {
      let data = Mutex(Data())
      try await reader.read(DeviceKey(id), part, network: false) { _ in } take: { block in data.withLock { $0.append(block) } }
      return data.withLock { $0 }
    }

    @Test func everyByteIsRead() async throws {
      let file = try Media.jpeg("IMG.JPG", at: "2020:05:06 07:08:09")
      let video = try await Media.video()
      #expect(try await bytes(Person.add([(.photo, file)])) == Data(contentsOf: file))
      #expect(try await bytes(Person.add([(.video, video)])) == Data(contentsOf: video))
    }

    @Test func bothFilesOfALivePhotoAreRead() async throws {
      let content = UUID().uuidString
      let photo = try Media.jpeg("LIVE.JPG", content: content), video = try await Media.video("LIVE.MOV", content: content)
      let id = try await Person.add([(.photo, photo), (.pairedVideo, video)])
      #expect(try await bytes(id) == Data(contentsOf: photo))
      #expect(try await bytes(id, .pairedVideo) == Data(contentsOf: video))
    }

    @Test func theEditIsReadAndAfterARevertTheOriginal() async throws {
      let file = try Media.jpeg()
      let id = try await Person.add([(.photo, file)])
      let original = try Data(contentsOf: file)
      try await Person.edit(id)
      let edited = try await bytes(id)
      #expect(edited != original)
      try await Person.edit(id)
      #expect(try await bytes(id) != edited)
      try await Person.revert(id)
      #expect(try await bytes(id) == original)
    }

    /// What the index calls the same version has the same bytes, and what has other bytes is another version.
    @Test func bytesAndVersionsAgree() async throws {
      let id = try await Person.photo()
      var seen: [DeviceVersion: Data] = [:]
      var last = Data()
      let steps: [() async throws -> Void] = [
        {}, { try await Person.favorite(id) }, { try await Person.edit(id) }, { try await Person.edit(id) }, { try await Person.favorite(id, false) },
        { try await Person.revert(id) }, { try await Person.move(id, to: CLLocation(latitude: 1, longitude: 2)) }, { try await Person.edit(id) },
      ]
      for step in steps {
        try await step()
        let version = try #require(try await library.photos([DeviceKey(id)]).first).version
        let now = try await bytes(id)
        if let before = seen[version] { #expect(before == now) } else if !seen.isEmpty { #expect(now != last) }
        seen[version] = now
        last = now
      }
      #expect(seen.count == 5)
    }

    @Test func whatIsNotThereIsSaidToBeGone() async throws {
      await #expect(throws: PhotoReadError.gone) { try await bytes("nowhere/L0/001") }
      let id = try await Person.photo()
      await #expect(throws: PhotoReadError.gone) { try await bytes(id, .pairedVideo) }
    }

    @Test func whatTakesTheBytesCanEndTheReadingAndSoCanCancelling() async throws {
      struct Enough: Error {}
      let id = try await Person.photo()
      await #expect(throws: Enough.self) {
        try await reader.read(DeviceKey(id), .current, network: false) { _ in } take: { _ in throw Enough() }
      }
      let task = Task {
        withUnsafeCurrentTask { $0?.cancel() }
        try await reader.read(DeviceKey(id), .current, network: false) { _ in } take: { _ in }
      }
      await #expect(throws: CancellationError.self) { try await task.value }
    }

    @Test func everythingIsHashedByItsBytes() async throws {
      let file = try Media.jpeg()
      let id = try await Person.add([(.photo, file)])
      let live = try await Person.livePhoto()
      try await index { store, scanner, db in
        #expect(try await scanner.scan().isComplete)
        let account = AccountKey(userId: RemoteId(high: 1, low: 1), local: "here")
        let hasher = DeviceHasher(store, library, reader, conditions: LiveValue(HashConditions()), freeSpace: { freeSpace() })
        let task = Task { try await hasher.run(account) }
        for try await counts in store.hashCounts(account) where counts.waiting == 0 {
          #expect(counts.failed == [:] && counts.hashed == everything().count, "\(counts)")
          break
        }
        task.cancel()
        _ = await task.result
        let expected = Data(Insecure.SHA1.hash(data: try Data(contentsOf: file)))
        #expect(try await db.read { try $0.single("SELECT checksum FROM device_asset WHERE id = ?1", id) { $0.blob(0) } } == expected)
        #expect(try await db.read { try $0.single("SELECT length(paired_checksum) FROM device_asset WHERE id = ?1", live) { $0.int(0) } } == 20)
      }
    }
  }

  // With `limited` or `no`.

  @Suite(.enabled(if: PHPhotoLibrary.authorizationStatus(for: .readWrite) != .authorized)) struct AccessTests {
    @Test func accessIsWhatTheSystemSays() async throws {
      let library = SystemPhotoLibrary()
      switch PHPhotoLibrary.authorizationStatus(for: .readWrite) {
      case .limited:
        #expect(library.access() == .limited)
        let list = try await library.list()
        print("S7 limited access lists \(list.count) photos and \(try await library.albums().map(\.name))")
      case .denied:
        #expect(library.access() == .denied)
        #expect(try await library.list() == [])
        await #expect(throws: PhotoReadError.noAccess) {
          try await SystemPhotoReader().read(DeviceKey("x"), .current, network: false) { _ in } take: { _ in }
        }
        // A token and a history need no access, so nobody may take them for an answer.
        print("S7 without access: token \((try? await library.token()) != nil)")
      case let other: Issue.record("\(other)")
      }
    }
  }
}
