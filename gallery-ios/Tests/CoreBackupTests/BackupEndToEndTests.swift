@testable import CoreAPI
@testable import CoreBackup
@testable import CoreDB
@testable import CoreDevice
@testable import CoreHTTP
import CoreModel
import CoreSync
import Foundation
import Testing

private let testServers = ProcessInfo.processInfo.environment["GNA_TESTSERVERS"].flatMap { Int($0) }

/// Against the servers of `gallery-android/tools/testserver.sh up gallery immich`, with a set and a port offset of its own:
/// `GNA_SET=ios-s8 GNA_PORT_OFFSET=4300 … up`, then `GNA_TESTSERVERS=4300 swift test`. The truth is what the server answers.
@Suite(
  .serialized, .timeLimit(.minutes(5)),
  .enabled(if: testServers != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct BackupEndToEndTests {
  struct Variant: Sendable, CustomTestStringConvertible {
    let name: String
    let port: Int
    var isGallery: Bool { name != "immich" }
    var address: String { "http://127.0.0.1:\(port + (testServers ?? 0))/api" }
    var testDescription: String { name }
  }

  static let variants = [Variant(name: "gallery", port: 24811), Variant(name: "immich", port: 24813)]

  struct Refused: Error { let text: String }

  /// The server, as another client of a user.
  struct Api: Sendable {
    let server: Variant
    var token = "", userId = ""

    @discardableResult
    func call(_ method: String, _ path: String, _ body: [String: Any]? = nil) async throws -> Any? {
      var request = URLRequest(url: try #require(URL(string: server.address + path)))
      request.httpMethod = method
      if !token.isEmpty { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
      if let body {
        request.httpBody = try JSONSerialization.data(withJSONObject: body)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
      }
      let (data, response) = try await URLSession.shared.data(for: request)
      let code = (response as? HTTPURLResponse)?.statusCode ?? 0
      guard (200..<300).contains(code) else {
        throw Refused(text: "\(method) \(path) \(code) \(String(decoding: data, as: UTF8.self))")
      }
      return try? JSONSerialization.jsonObject(with: data)
    }

    func asset(_ id: String) async throws -> [String: Any] {
      try #require(try await call("GET", "/assets/\(id)") as? [String: Any])
    }

    /// By the hex of the checksum, the ids the server has.
    func has(_ contents: String...) async throws -> [String?] {
      let asked = contents.map { ["id": $0, "checksum": hex(sha1(Data($0.utf8)))] }
      let answer = try await call("POST", "/assets/bulk-upload-check", ["assets": asked]) as? [String: Any]
      return (answer?["results"] as? [[String: Any]] ?? []).map { $0["assetId"] as? String }
    }
  }

  private static func login(_ server: Variant, _ email: String) async throws -> Api {
    let answer = try #require(
      try await Api(server: server).call("POST", "/auth/login", ["email": email, "password": "password"]) as? [String: Any])
    return Api(server: server, token: answer["accessToken"] as? String ?? "", userId: answer["userId"] as? String ?? "")
  }

  /// The app as it is wired, but for the photo library, with its own sync.
  final class Wired: Sendable {
    let folder = Folder(), phone = Phone(), db: CoreDatabase, store: DeviceStore, sessions: SessionManager,
      connection: ServerConnection
    let wire: Wire, index: DeviceIndex, journal: Journal, sync: SyncCoordinator, engine: BackupEngine,
      foreground = LiveValue(false)
    let session: Session
    let logged = Events()

    init(_ api: Api) async throws {
      db = try await CoreDatabase.open(path: folder.url.appendingPathComponent("core.sqlite").path, durability: .none)
      store = DeviceStore(db) { .gmt }
      journal = try await Journal.open(path: folder.url.appendingPathComponent("j").path)
      sessions = try await SessionManager.restore(ConnectionRig.Store(), hooks: [endBackup(journal)]) { Issue.record($0) }
      let log = FileLog(folder: folder.url.appendingPathComponent("log"), redactor: Redactor()), network = FakeNetwork()
      wire = Wire(ClientIdentity(version: "5.12.0", deviceModel: "test"), log, nil, network, anchors: .init()) { _ in }
      connection = ServerConnection(sessions, wire, network, foreground: foreground, log: log, headers: { _ in [] })
      index = DeviceIndex(
        phone, phone, store, session: sessions.state, foreground: foreground, conditions: LiveValue(HashConditions()),
        freeSpace: { .max }
      )
      sync = SyncCoordinator(
        sessions, connection, db, DatabaseServerCache(db), foreground: foreground, zone: LiveValue(TimeZone.gmt), log: log
      )
      let phone = phone
      let originals = DeviceOriginals(phone, phone)
      let staging = Staging(folder.url.appendingPathComponent("staging")) { .max }
      var parts = BackupParts(
        sessions: sessions, connection: connection, facts: DatabaseBackupFacts(db), device: index, originals: originals,
        sync: sync,
        journal: journal, staging: staging, network: LiveValue(DeviceNetwork())
      )
      parts.log = { [logged] text, error in logged.add("\(text): \(error.map { "\($0)" } ?? "")") }
      engine = BackupEngine(parts)
      let endpoint = try #require(ServerURL(api.server.address))
      session = try await sessions.signIn(
        AccountKey(userId: try #require(RemoteId(api.userId)), local: "here"),
        SessionSecret(
          endpoint: endpoint.text, token: api.token, user: .init(name: "", email: ""), origins: [endpoint.origin],
          verified: [endpoint.origin]
        )
      )
      try await scan()
      try await index.choose(session.account, [Phone.recents: .selected])
      try await engine.choose(session.account, BackupSettings(isOn: true))
    }

    func scan() async throws {
      await index.refresh()
      let jobs = try await store.hashQueue(session.account, .local, now: 0, limit: 500, except: [])
      let photos = Dictionary(uniqueKeysWithValues: phone.visible().map { ($0.id, $0) })
      try await store.storeHashes(jobs.compactMap { job in
        photos[job.key.localIdentifier].map {
          (job, .hashed(sha1: CoreBackupTests.sha1($0.content), paired: $0.video.map { CoreBackupTests.sha1($0) }, isLocal: true))
        }
      })
    }

    /// Until the server's own jobs are through with what was sent.
    func runs(_ what: String, until condition: () async throws -> Bool) async throws {
      for _ in 0..<60 {
        _ = try await within(60) { [engine] in try await engine.run(.front, RunBudget()) }
        _ = await sync.sync()
        if try await condition() { return }
        try await Task.sleep(for: .milliseconds(500))
      }
      Issue.record("\(what): \(try await engine.backupStatus()) \(logged.all)")
    }

    func totals() async throws -> BackupTotals { try await engine.backupStatus().totals ?? BackupTotals() }

    func close() async {
      await engine.stop()
      wire.endAll()
      await journal.close()
      await db.close()
    }
  }

  private func with(_ server: Variant, _ body: (Api, Wired) async throws -> Void) async throws {
    let admin = try await Self.login(server, "alice@test.local")
    let email = "backup-\(UUID().uuidString.lowercased())@test.local"
    try await admin.call(
      "POST", "/admin/users", ["email": email, "password": "password", "name": "B", "shouldChangePassword": false])
    let api = try await Self.login(server, email)
    let app = try await Wired(api)
    try await body(api, app)
    await app.close()
  }

  @Test(arguments: variants)
  func whatIsUploadedIsWhatWasOnThePhoneWithAllThatIsSaidOfIt(_ server: Variant) async throws {
    try await with(server) { api, app in
      let large = String(repeating: "0123456789abcdef", count: 10_000)
      app.phone.favorite(app.phone.add("ü \"1\".png", content: "one \(UUID())"))
      app.phone.add("large.png", content: large + UUID().uuidString)
      app.phone.cloudId(app.phone.add("cloud.png", content: "cloud \(UUID())"), .known("icloud-id:x"))
      try await app.scan()
      try await app.runs("backed up") { try await app.totals().backedUp == 3 }
      for photo in app.phone.visible() {
        let id = try #require(try await api.has(photo.content)[0], "\(photo.name)")
        let asset = try await api.asset(id)
        #expect(asset["checksum"] as? String == sha1(photo.content).base64EncodedString())
        #expect(asset["isFavorite"] as? Bool == photo.isFavorite && asset["visibility"] as? String == "timeline")
        #expect((asset["fileCreatedAt"] as? String ?? "").hasPrefix("1970-01-01T00:16:40"), "\(asset["fileCreatedAt"] ?? "")")
        if photo.name == "cloud.png" {
          let metadata = try #require(try await api.call("GET", "/assets/\(id)/metadata") as? [[String: Any]])
          #expect(
            ((metadata.first { $0["key"] as? String == "mobile-app" })?["value"] as? [String: Any])?["iCloudId"] as? String
              == "icloud-id:x")
        } else if photo.name.hasPrefix("ü") {
          #expect(
            asset["originalFileName"] as? String == "ü %221%22.png" || asset["originalFileName"] as? String == "ü \"1\".png")
        }
      }
    }
  }

  @Test(arguments: variants)
  func aLivePhotoIsAPairAndOneWithoutItsVideoIsRepaired(_ server: Variant) async throws {
    try await with(server) { api, app in
      let one = UUID().uuidString, two = UUID().uuidString
      app.phone.add("live.HEIC", content: "still \(one)", video: "moves \(one)")
      try await app.scan()
      try await app.runs("the pair") { try await app.totals().backedUp == 1 }
      let ids = try await api.has("still \(one)", "moves \(one)")
      #expect(try await api.asset(try #require(ids[0]))["livePhotoVideoId"] as? String == ids[1])
      #expect(try await api.asset(try #require(ids[1]))["visibility"] as? String == "hidden")
      // As another client leaves one behind.
      let lame = app.phone.add("lame.HEIC", content: "still \(two)")
      try await app.scan()
      try await app.runs("without") { try await app.totals().backedUp == 2 }
      app.phone.change { $0.photos[lame]?.video = "moves \(two)" }
      app.phone.favorite(lame)
      await app.index.refresh()
      try await app.db.write {
        try $0.execute(
          "UPDATE device_asset SET playback_style = 'livePhoto', paired_checksum = ?2 WHERE id = ?1", lame, sha1("moves \(two)"))
      }
      #expect(try await app.totals().lacksVideo == 1)
      try await app.runs("repaired") { try await app.totals().backedUp == 2 }
      let repaired = try await api.has("still \(two)", "moves \(two)")
      #expect(try await api.asset(try #require(repaired[0]))["livePhotoVideoId"] as? String == repaired[1])
      #expect(try await api.asset(try #require(repaired[1]))["visibility"] as? String == "hidden")
    }
  }

  @Test(arguments: variants)
  func inTheTrashItStaysAndDeletedForGoodItComesBackAndLockedCannotBeChecked(_ server: Variant) async throws {
    try await with(server) { api, app in
      let content = "x \(UUID())"
      app.phone.add("a.png", content: content)
      try await app.scan()
      try await app.runs("backed up") { try await app.totals().backedUp == 1 }
      let id = try #require(try await api.has(content)[0])
      try await api.call("DELETE", "/assets", ["ids": [id], "force": false])
      try await app.runs("in the trash") { try await app.totals().inServerTrash == 1 }
      #expect(try await api.has(content)[0] == id)
      try await api.call("DELETE", "/assets", ["ids": [id], "force": true])
      try await app.runs("back") { try await app.totals().backedUp == 1 }
      let again = try #require(try await api.has(content)[0])
      #expect(again != id)
      try await api.call("PATCH", "/assets", ["ids": [again], "visibility": "locked"])
      try await app.runs("locked") {
        try await app.engine.notBackedUp(after: nil, limit: 9).photos.first?.standing == .backedUpNotCheckable
      }
      guard case let .checked(result) = await app.engine.verify(progress: { _ in }) else { return #expect(Bool(false)) }
      #expect(result.counts == [.backedUpNotCheckable: 1] && !result.resynced, "\(result)")
    }
  }

  @Test(arguments: variants)
  func anEditGoesOnTopOfWhatItReplaces(_ server: Variant) async throws {
    try await with(server) { api, app in
      let first = "x \(UUID())", second = "y \(UUID())"
      let photo = app.phone.add("a.png", content: first)
      try await app.scan()
      try await app.runs("backed up") { try await app.totals().backedUp == 1 }
      app.phone.edit(photo, second)
      try await app.scan()
      try await app.runs("the edit") { try await app.totals().backedUp == 1 }
      let ids = try await api.has(first, second)
      let stack = try await api.asset(try #require(ids[1]))["stack"] as? [String: Any]
      #expect(stack?["primaryAssetId"] as? String == ids[1] && stack?["assetCount"] as? Int == 2, "\(stack ?? [:])")
    }
  }

  @Test(arguments: variants)
  func otherBytesThanWereAnnouncedAreRefusedByGalleryAndNeverFinishedByUs(_ server: Variant) async throws {
    try await with(server) { api, app in
      let content = "x \(UUID())"
      let photo = app.phone.add("a.png", content: content)
      try await app.scan()
      app.phone.change { $0.photos[photo]?.content = String(content.reversed()) }
      _ = try await app.engine.run(.front, RunBudget())
      #expect(try await api.has(content, String(content.reversed())) == [nil, nil], "nothing torn is there")
      // What Gallery does with a body that is whole and not what it was said to be.
      let form = UploadForm(fields: [
          ("deviceAssetId", "a"), ("deviceId", "d"), ("fileCreatedAt", "2024-01-01T00:00:00.000Z"),
          ("fileModifiedAt", "2024-01-01T00:00:00.000Z"),
      ], fileName: "b.png")
      let bytes = Data("other \(UUID())".utf8), body = UploadBody(length: form.length(of: Int64(bytes.count)))
      try body.write(form.head + bytes + form.tail)
      try body.finish()
      let answer = try await BackupServer(connection: app.connection, session: app.session)
        .upload(form, body, sha1: sha1(Data("not these".utf8)), onAnyNetwork: true) { _ in }
      if server.isGallery {
        #expect(answer == .refused(.mismatch, "Checksum mismatch"))
      } else if case .taken = answer {
      } else {
        Issue.record("\(answer)")
      }
    }
  }

  @Test(arguments: variants)
  func aFullQuota(_ server: Variant) async throws {
    try await with(server) { api, app in
      let admin = try await Self.login(server, "alice@test.local")
      try await admin.call("PUT", "/admin/users/\(api.userId)", ["quotaSizeInBytes": 10])
      app.phone.add("a.png", content: "longer than ten bytes \(UUID())")
      try await app.scan()
      #expect(try await app.engine.run(.front, RunBudget()).stop == .blocked(.quotaFull))
      try await admin.call("PUT", "/admin/users/\(api.userId)", ["quotaSizeInBytes": 1_000_000])
      try await app.runs("room") { try await app.totals().backedUp == 1 }
    }
  }

  @Test(arguments: variants.filter(\.isGallery))
  func aDeviceAlbumUploadsOnlyTheSelectedPhotosWithBackupOff(_ server: Variant) async throws {
    try await with(server) { api, app in
      try await app.engine.choose(app.session.account, BackupSettings(isOn: false))
      let contents: [String] = (0..<3).map { _ in UUID().uuidString }
      let members: [String] = contents.indices.map { app.phone.add("\($0).png", content: contents[$0]) }
      let album: String = app.phone.album("Trip", members)
      try await app.scan()

      let timeline: DeviceAlbumTimeline = DeviceAlbumTimeline(viewer: app.session.account.userId, album: album)
      let snapshot: IndexSnapshot = try await app.db.read { try timeline.snapshot($0, version: 1) }
      try #require(snapshot.count == 3)
      let rows: [ViewerRow] = try await DatabaseViewerLibrary(app.db).rows(of: [snapshot.key(0), snapshot.key(2)])
      try #require(try await app.engine.upload(rows.map(\.ref)).count == 2)
      try await app.runs("manual upload") { try await app.engine.manualUploads().isEmpty }

      let ids: [String?] = try await api.has(contents[0], contents[1], contents[2])
      try #require(ids.count == 3)
      #expect(ids[0] != nil && ids[1] == nil && ids[2] != nil)
    }
  }

  /// Device albums to server albums, also on a Gallery from before sync request types and on stock Immich.
  @Test(arguments: variants + [Variant(name: "old", port: 24812)])
  func deviceAlbumsBecomeServerAlbumsAndWhatUploadsGoesIntoThem(_ server: Variant) async throws {
    try await with(server) { api, app in
      let one = UUID().uuidString, account = app.session.account
      let before = app.phone.add("before.png", content: "before \(one)")
      try await app.scan()
      try await app.runs("backed up") { try await app.totals().backedUp == 1 }
      let existing = try #require(try await api.call("POST", "/albums", ["albumName": "Trip \(one)"]) as? [String: Any])["id"]
      let after = app.phone.add("after.png", content: "after \(one)")
      let trip = app.phone.album("Trip \(one)", [before, after]), pets = app.phone.album("Pets \(one)", [after])
      try await app.scan()
      try await app.index.choose(account, [Phone.recents: .none, trip: .selected, pets: .selected])
      try await app.engine.choose(account, BackupSettings(isOn: true, syncAlbums: true))
      let log = FileLog(folder: app.folder.url.appendingPathComponent("albums-log"), redactor: Redactor())
      let albums = LinkedAlbums(app.sessions, app.db, log: log, transport: { [connection = app.connection] in connection.transport($0) }) {}
      _ = await app.sync.sync()
      guard case let .done(result) = await albums.organize() else { Issue.record("organize"); return }
      #expect(result == AlbumSyncResult(created: 1, linked: 1, added: 1), "\(result)")
      func counts() async throws -> [String: Int] {
        let list = try #require(try await api.call("GET", "/albums") as? [[String: Any]])
        return Dictionary(list.map { ($0["albumName"] as? String ?? "", $0["assetCount"] as? Int ?? -1) }) { a, _ in a }
      }
      try await app.runs("into the albums") { try await counts() == ["Trip \(one)": 2, "Pets \(one)": 1] }
      let list = try #require(try await api.call("GET", "/albums") as? [[String: Any]])
      #expect(list.first { $0["albumName"] as? String == "Trip \(one)" }?["id"] as? String == existing as? String)
      // Deleted on the phone: unlinked, and the server album stays as it is.
      app.phone.deleteAlbum(pets)
      try await app.scan()
      let links = try await app.db.read { try $0.query("SELECT album_id FROM device_album_link") { $0.text(0) } }
      #expect(links == [trip])
      #expect(try await counts() == ["Trip \(one)": 2, "Pets \(one)": 1])
    }
  }

  @Test(arguments: variants.filter(\.isGallery))
  func aDuplicateThatWasResolvedIsNotSent(_ server: Variant) async throws {
    try await with(server) { api, app in
      let kept = "kept \(UUID())", gone = "gone \(UUID())"
      let keptPhoto = app.phone.add("kept.png", content: kept)
      let gonePhoto = app.phone.add("gone.png", content: gone)
      try await app.scan()
      try await app.runs("both") { try await app.totals().backedUp == 2 }
      let ids = try await api.has(kept, gone)
      // What resolving writes down: the duplicates page needs machine learning, the table does not.
      let process = Process()
      process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
      let set = ProcessInfo.processInfo.environment["GNA_SET"].map { "-\($0)" } ?? ""
      process.arguments = [
        "docker", "exec", "gna-testserver\(set)-gallery-database-1", "psql", "-U", "postgres", "-d", "immich", "-c",
        "INSERT INTO asset_duplicate_checksum (\"assetId\", \"ownerId\", checksum) VALUES "
          + "('\(try #require(ids[0]))', '\(api.userId)', decode('\(hex(sha1(gone)))', 'hex'))",
      ]
      let pipe = Pipe()
      (process.standardOutput, process.standardError) = (pipe, pipe)
      try process.run()
      let said = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
      process.waitUntilExit()
      try #require(process.terminationStatus == 0, "\(said)")
      try await api.call("DELETE", "/assets", ["ids": [try #require(ids[1])], "force": true])
      try await app.runs("kept instead") { try await app.totals().keptAsDuplicate == 1 }
      #expect(try await api.has(gone)[0] == ids[0])
      _ = (keptPhoto, gonePhoto)
    }
  }
}
