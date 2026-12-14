@testable import CoreAPI
@testable import CoreDB
@testable import CoreHTTP
import CoreGraphics
import CoreModel
@testable import CoreSync
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers

let testServers = ProcessInfo.processInfo.environment["GNA_TESTSERVERS"].flatMap { Int($0) }
private let testSet = ProcessInfo.processInfo.environment["GNA_SET"]

/// Against the servers of `gallery-android/tools/testserver.sh up`, with a set and a port offset of its own:
/// `GNA_SET=ios-s6 GNA_PORT_OFFSET=1100 … up`, then `GNA_SET=ios-s6 GNA_TESTSERVERS=1100 swift test`. The truth is what the
/// server answers to the same user, not what was sent to it.
@Suite(.serialized, .enabled(if: testServers != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct SyncEndToEndTests {
  struct Variant: Sendable, CustomTestStringConvertible {
    let name: String
    let port: Int
    var address: String { "http://127.0.0.1:\(port + (testServers ?? 0))/api" }
    var isGallery: Bool { name != "immich" }
    var testDescription: String { name }
  }

  static let variants = [Variant(name: "gallery", port: 24811), Variant(name: "old", port: 24812), Variant(name: "immich", port: 24813)]

  struct Refused: Error, CustomStringConvertible { let description: String }

  // MARK: The server, as another client of a user would use it

  struct Api: Sendable {
    let server: Variant
    var token: String?
    var userId = ""

    @discardableResult
    func call(_ method: String, _ path: String, _ body: J? = nil) async throws -> J {
      var request = URLRequest(url: try #require(URL(string: server.address + path)))
      request.httpMethod = method
      if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
      if let body {
        request.httpBody = Data(body.json.utf8)
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
      }
      let (data, response) = try await URLSession.shared.data(for: request)
      let code = (response as? HTTPURLResponse)?.statusCode ?? 0
      guard (200..<300).contains(code) else { throw Refused(description: "\(method) \(path) \(code) \(String(decoding: data, as: UTF8.self))") }
      return data.isEmpty ? .null : try J(parsing: data)
    }

    func upload(_ name: String, at: String = "2024-03-01T10:00:00.000Z") async throws -> String {
      let boundary = UUID().uuidString
      var body = Data()
      for (field, value) in [("deviceAssetId", name), ("deviceId", "e2e"), ("fileCreatedAt", at), ("fileModifiedAt", at)] {
        body += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(field)\"\r\n\r\n\(value)\r\n".utf8)
      }
      body += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"\(name).png\"\r\nContent-Type: image/png\r\n\r\n".utf8)
      body += try SyncEndToEndTests.png(64, 48) + Data("\r\n--\(boundary)--\r\n".utf8)
      var request = URLRequest(url: try #require(URL(string: server.address + "/assets")))
      request.httpMethod = "POST"
      request.httpBody = body
      request.setValue("Bearer \(token ?? "")", forHTTPHeaderField: "Authorization")
      request.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
      let (data, _) = try await URLSession.shared.data(for: request)
      return try #require(try J(parsing: data)["id"]?.string, "\(String(decoding: data, as: UTF8.self))")
    }
  }

  static func png(_ width: Int, _ height: Int) throws -> Data {
    var pixels = (0..<width * height * 4).map { _ in UInt8.random(in: 0...255) }
    let image = try pixels.withUnsafeMutableBytes { bytes in
      let context = CGContext(
        data: bytes.baseAddress, width: width, height: height, bitsPerComponent: 8, bytesPerRow: width * 4,
        space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
      )
      return try #require(context?.makeImage())
    }
    let data = NSMutableData()
    let destination = try #require(CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil))
    CGImageDestinationAddImage(destination, image, nil)
    #expect(CGImageDestinationFinalize(destination))
    return data as Data
  }

  func login(_ server: Variant, _ email: String) async throws -> Api {
    let answer = try await Api(server: server).call("POST", "/auth/login", ["email": J(email), "password": "password"])
    return Api(server: server, token: answer["accessToken"]?.string, userId: answer["userId"]?.string ?? "")
  }

  func admin(_ server: Variant) async throws -> Api { try await login(server, "alice@test.local") }

  func newUser(_ server: Variant, _ name: String) async throws -> Api {
    let email = "\(name)-\(UUID().uuidString.lowercased())@test.local"
    try await admin(server).call(
      "POST", "/admin/users", ["email": J(email), "password": "password", "name": J(name), "shouldChangePassword": false]
    )
    return try await login(server, email)
  }

  @discardableResult
  private func docker(_ arguments: String...) async throws -> String {
    let process = Process()
    process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
    process.arguments = ["docker"] + arguments
    let pipe = Pipe()
    process.standardOutput = pipe
    process.standardError = pipe
    try process.run()
    let output = String(decoding: pipe.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
    process.waitUntilExit()
    guard process.terminationStatus == 0 else { throw Refused(description: output) }
    return output.trimmingCharacters(in: .whitespacesAndNewlines)
  }

  private func container(_ server: Variant, _ service: String) -> String {
    "gna-testserver\(testSet.map { "-\($0)" } ?? "")-\(server.name)-\(service)-1"
  }

  @discardableResult
  private func database(_ server: Variant, _ sql: String) async throws -> String {
    try await docker("exec", container(server, "database"), "psql", "-U", "postgres", "-d", "immich", "-tAc", sql)
  }

  private func restart(_ server: Variant) async throws {
    try await docker("restart", "-t", "1", container(server, "server"))
    // The identity provider lives in the server's network, which a restart replaces: without its own restart it is left in
    // the old one, and every OAuth test after this one finds no provider (as `testserver.sh start` does).
    try await docker("restart", "-t", "1", container(server, "idp"))
    for _ in 1...600 {
      if (try? await Api(server: server).call("GET", "/server/ping")) != nil { return }
      try await Task.sleep(for: .milliseconds(200))
    }
    throw Refused(description: "the server did not come back")
  }

  private func waits(_ what: String, _ condition: () async throws -> Bool) async throws {
    for _ in 1...600 {
      if try await condition() { return }
      try await Task.sleep(for: .milliseconds(200))
    }
    throw Refused(description: "never: \(what)")
  }

  // MARK: The app of a user

  /// Signed in with a session of its own, so that what `user` does elsewhere is another device.
  func app(_ user: Api, _ folder: Folder, faults: Faults = Faults()) async throws -> Rig {
    let rig = try await Rig(folder.url, user.server.address, user: nil, faults: faults)
    let token = try #require(try await own(user).token)
    try await Rig.signIn(rig.sessions, user.userId, user.server.address, token: token)
    // The rig's session is of its own start: it is opened again with what that sign-in stored.
    let stored = rig.store.value
    await rig.close()
    return try await Rig(folder.url, user.server.address, stored: stored, faults: faults)
  }

  private func own(_ user: Api) async throws -> Api {
    try await login(user.server, try #require(try await user.call("GET", "/users/me")["email"]?.string))
  }

  func syncs(_ rig: Rig, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    let result = try await rig.sync()
    #expect(result == .complete(held: []), sourceLocation: sourceLocation)
  }

  /// Until the server has read what was uploaded, which it does when it gets to it.
  func settles(_ rig: Rig) async throws {
    for _ in 1...90 {
      try await Task.sleep(for: .seconds(1))
      try await syncs(rig)
      let exifs = Set(try await rig.rows("remote_exif").compactMap { $0["asset_id"]?.string })
      if try await assets(rig).keys.allSatisfy(exifs.contains) { return }
    }
    throw Refused(description: "the server never read the photos")
  }

  func assets(_ rig: Rig) async throws -> [String: J] {
    Dictionary(try await rig.rows("remote_asset").map { ($0["id"]?.string ?? "", $0) }) { $1 }
  }

  private func timeline(_ rig: Rig) async throws -> Set<String> {
    try await rig.db.read { [account = rig.session.account] sql in
      let snapshot = try MainTimeline(account: account).snapshot(sql, version: 1)
      let ids = Dictionary(uniqueKeysWithValues: try sql.query("SELECT row_key, id FROM remote_asset") { ($0.long(0), "\($0.id(1))") })
      return Set(snapshot.keysLow.compactMap { ids[$0] })
    }
  }

  // MARK: The same by the server's account

  private func buckets(_ user: Api, _ query: String) async throws -> Set<String> {
    var all: Set<String> = []
    for bucket in try await user.call("GET", "/timeline/buckets?\(query)").items {
      let name = (bucket["timeBucket"]?.string ?? "").addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
      all.formUnion(try await user.call("GET", "/timeline/bucket?\(query)&timeBucket=\(name)")["id"]?.items.compactMap(\.string) ?? [])
    }
    return all
  }

  private func millis(_ time: J?) -> String { time?.string.flatMap { parseTime($0) }.map { "\($0)" } ?? "null" }

  private func check(_ user: Api, _ rig: Rig, sourceLocation: SourceLocation = #_sourceLocation) async throws {
    let server = user.server
    let query = "visibility=timeline&withPartners=true&withStacked=true" + (server.isGallery ? "&withSharedSpaces=true" : "")
    let (there, here) = (try await buckets(user, query), try await timeline(rig))
    #expect(there == here && !here.isEmpty, "\(server.name): the timeline", sourceLocation: sourceLocation)
    let exifs = Dictionary(try await rig.rows("remote_exif").map { ($0["asset_id"]?.string ?? "", $0) }) { $1 }
    let albums = try await user.call("GET", "/albums").items + user.call("GET", "/albums?shared=true").items
    #expect(
      Dictionary(albums.map { ($0["id"]?.plain, $0["albumName"]?.plain) }) { $1 }
        == Dictionary(try await rig.rows("remote_album").map { ($0["id"]?.plain, $0["name"]?.plain) }) { $1 },
      "\(server.name): albums", sourceLocation: sourceLocation
    )
    for (id, row) in try await assets(rig) {
      guard let asset = try? await user.call("GET", "/assets/\(id)") else { continue }
      func same(_ what: String, _ theirs: String?, _ ours: String?) {
        #expect(theirs == ours, "\(server.name): \(what) of \(row["name"]?.plain ?? "")", sourceLocation: sourceLocation)
      }
      for (theirs, ours) in [
        ("originalFileName", "name"), ("checksum", "checksum"), ("ownerId", "owner_id"), ("isFavorite", "is_favorite"),
        ("visibility", "visibility"), ("width", "width"), ("height", "height"),
      ] { same(theirs, asset[theirs]?.plain, row[ours]?.plain) }
      same("taken", millis(asset["fileCreatedAt"]), row["created_at"]?.plain)
      same("wall clock", millis(asset["localDateTime"]), row["local_date_time"]?.plain)
      same("trash", asset["isTrashed"]?.plain, "\(row["deleted_at"]?.isNull == false)")
      same("stack", asset["stack"]?["id"]?.plain ?? "null", row["stack_id"]?.plain)
      let exif = try #require(exifs[id])
      guard let info = asset["exifInfo"], !info.isNull else { continue }
      for (theirs, ours) in [("description", "description"), ("city", "city"), ("make", "make"), ("rating", "rating"), ("fileSizeInByte", "file_size")] {
        same(theirs, info[theirs]?.plain ?? "null", exif[ours]?.plain)
      }
    }
    let stacks = try await user.call("GET", "/stacks").items
    #expect(
      Dictionary(stacks.map { ($0["id"]?.plain, $0["primaryAssetId"]?.plain) }) { $1 }
        == Dictionary(try await rig.rows("stack").filter { $0["owner_id"]?.string == user.userId }.map { ($0["id"]?.plain, $0["primary_asset_id"]?.plain) }) { $1 },
      "\(server.name): stacks", sourceLocation: sourceLocation
    )
    if server.isGallery { try await checkSpaces(user, rig, sourceLocation: sourceLocation) }
  }

  private func checkSpaces(_ user: Api, _ rig: Rig, sourceLocation: SourceLocation) async throws {
    let name = user.server.name
    let spaces = try await user.call("GET", "/shared-spaces").items
    #expect(
      Dictionary(spaces.map { ($0["id"]?.plain, $0["name"]?.plain) }) { $1 }
        == Dictionary(try await rig.rows("shared_space").map { ($0["id"]?.plain, $0["name"]?.plain) }) { $1 },
      "\(name): spaces", sourceLocation: sourceLocation
    )
    let known = try await assets(rig).filter { $0.value["visibility"] == "timeline" && $0.value["deleted_at"]?.isNull == true }
    for space in spaces {
      let id = space["id"]?.plain ?? ""
      let mine: (String) async throws -> [J] = { table in try await rig.rows(table).filter { $0["space_id"]?.string == id } }
      let members = try await user.call("GET", "/shared-spaces/\(id)/members").items
      #expect(
        Dictionary(members.map { ($0["userId"]?.plain, $0["role"]?.plain) }) { $1 }
          == Dictionary(try await mine("shared_space_member").map { ($0["user_id"]?.plain, $0["role"]?.plain) }) { $1 },
        "\(name): members", sourceLocation: sourceLocation
      )
      let albums = Set(try await user.call("GET", "/shared-spaces/\(id)/albums").items.compactMap { ($0["id"] ?? $0["albumId"])?.string })
      let links = Set(try await mine("shared_space_album_link").compactMap { $0["album_id"]?.string })
      #expect(albums == links, "\(name): albums of a space", sourceLocation: sourceLocation)
      let direct = try await mine("shared_space_asset").compactMap { $0["asset_id"]?.string }
      let byAlbum = try await rig.rows("shared_space_album_asset").filter { albums.contains($0["album_id"]?.string ?? "") }.compactMap { $0["asset_id"]?.string }
      let libraries = Set(try await mine("shared_space_library").compactMap { $0["library_id"]?.string })
      let byLibrary = known.filter { libraries.contains($0.value["library_id"]?.string ?? "") }.keys
      let there = try await buckets(user, "visibility=timeline&spaceId=\(id)")
      #expect(there == Set(direct + byAlbum + byLibrary).filter { known[$0] != nil }, "\(name): photos of a space", sourceLocation: sourceLocation)
    }
  }

  // MARK: Given

  private struct Home: Sendable {
    let me: Api
    let peer: Api
    let mine: [String]
    let theirs: [String]
    let album: String
    var space = ""
    var spaceAlbum = ""

    func partner() async throws {
      try await peer.call("POST", "/partners", ["sharedWithId": J(me.userId)])
      try await me.call("PUT", "/partners/\(peer.userId)", ["inTimeline": true])
    }
  }

  private func home(_ server: Variant) async throws -> Home {
    let (me, peer) = (try await newUser(server, "me"), try await newUser(server, "peer"))
    var mine: [String] = [], theirs: [String] = []
    for i in 1...5 { mine.append(try await me.upload("mine \(i)", at: "2024-03-0\(i)T10:00:00.000Z")) }
    for i in 1...4 { theirs.append(try await peer.upload("theirs \(i)", at: "2024-04-0\(i)T23:30:00.000Z")) }
    let album = try await me.call("POST", "/albums", ["albumName": "Holiday", "assetIds": J([mine[0], mine[1]])])["id"]?.string
    var home = Home(me: me, peer: peer, mine: mine, theirs: theirs, album: try #require(album))
    try await me.call("PUT", "/assets", ["ids": J([mine[1]]), "isFavorite": true])
    try await me.call("PUT", "/assets", ["ids": J([mine[2]]), "visibility": "archive", "description": "Ünï 🙂", "rating": 4])
    try await me.call("POST", "/stacks", ["assetIds": J([mine[3], mine[4]])])
    let trashed = try await me.upload("in the trash")
    try await me.call("DELETE", "/assets", ["ids": J([trashed]), "force": false])
    if server.isGallery {
      home.space = try #require(try await peer.call("POST", "/shared-spaces", ["name": "Family"])["id"]?.string)
      try await peer.call("POST", "/shared-spaces/\(home.space)/members", ["userId": J(me.userId), "role": "editor"])
      try await peer.call("POST", "/shared-spaces/\(home.space)/assets", ["assetIds": J([theirs[0]])])
      home.spaceAlbum = try #require(
        try await peer.call("POST", "/albums", ["albumName": "Space album", "assetIds": J([theirs[1]])])["id"]?.string
      )
      try await peer.call("PUT", "/shared-spaces/\(home.space)/albums/\(home.spaceAlbum)")
    }
    return home
  }

  // MARK: Tests

  @Test(arguments: variants) func everythingAUserHasAndWhatChangesAboutIt(_ server: Variant) async throws {
    let home = try await home(server)
    let (me, peer) = (home.me, home.peer)
    let folder = Folder()
    let rig = try await app(me, folder)
    try await settles(rig)
    try await check(me, rig)
    try await syncs(rig)
    try await check(me, rig)

    try await me.call("PUT", "/assets", ["ids": J([home.mine[0]]), "isFavorite": true, "dateTimeOriginal": "2020-05-06T07:08:09.000+02:00"])
    try await me.call("PUT", "/assets", ["ids": J([home.mine[2]]), "visibility": "timeline"])
    try await me.call("DELETE", "/assets", ["ids": J([home.mine[1]]), "force": true])
    try await me.call("PATCH", "/albums/\(home.album)", ["albumName": "Renamed"])
    try await me.call("DELETE", "/albums/\(home.album)/assets", ["ids": J([home.mine[0]])])
    try await me.call("PUT", "/albums/\(home.album)/assets", ["ids": J([home.mine[3]])])
    _ = try await me.upload("later")
    try await home.partner()
    try await settles(rig)
    try await check(me, rig)
    var here = try await assets(rig)
    #expect(home.theirs.allSatisfy { here[$0] != nil }, "a partner's photos")
    #expect(here[home.mine[1]] == nil, "deleted for good")

    if server.isGallery {
      // Favorites are per viewer.
      if server.name == "gallery" { try await me.call("PUT", "/assets/favorites", ["ids": J([home.theirs[2]]), "isFavorite": true]) }
      try await peer.call("POST", "/shared-spaces/\(home.space)/assets", ["assetIds": J([home.theirs[3]])])
      try await peer.call("DELETE", "/shared-spaces/\(home.space)/albums/\(home.spaceAlbum)")
      try await syncs(rig)
      try await check(me, rig)
    }

    try await peer.call("DELETE", "/partners/\(me.userId)")
    try await me.call("DELETE", "/albums/\(home.album)")
    try await syncs(rig)
    try await check(me, rig)
    if server.isGallery {
      here = try await assets(rig)
      #expect(Set(home.theirs.filter { here[$0] != nil }) == [home.theirs[0], home.theirs[3]], "what only the partner path showed is gone")
      try await peer.call("DELETE", "/shared-spaces/\(home.space)/members/\(me.userId)")
      try await syncs(rig)
      try await check(me, rig)
    }
    here = try await assets(rig)
    #expect(home.theirs.filter { here[$0] != nil } == [])
    await rig.close()
  }

  @Test(arguments: variants) func twoUsersOfOneServerSeeTheirOwn(_ server: Variant) async throws {
    let home = try await home(server)
    try await home.partner()
    if server.name == "gallery" { try await home.me.call("PUT", "/assets/favorites", ["ids": J([home.theirs[0]]), "isFavorite": true]) }
    let (one, two) = (Folder(), Folder())
    let (mine, theirs) = (try await app(home.me, one), try await app(home.peer, two))
    for rig in [mine, theirs] { try await settles(rig) }
    try await check(home.me, mine)
    try await check(home.peer, theirs)
    if server.name == "gallery" {
      #expect(try await assets(mine)[home.theirs[0]]?["is_favorite"] == true)
      #expect(try await assets(theirs)[home.theirs[0]]?["is_favorite"] == false)
    }
    // The same phone, the other user: nothing of the first is left.
    #expect(try await !assets(mine).isEmpty)
    try await Rig.signIn(mine.sessions, home.peer.userId, server.address, token: try #require(try await own(home.peer).token))
    #expect(try await assets(mine).isEmpty)
    await mine.close()
    await theirs.close()
  }

  @Test(arguments: variants) func theServerRestartsInTheMiddleOfAStream(_ server: Variant) async throws {
    let home = try await home(server)
    try await home.partner()
    let restarts = Shared(0)
    let folder = Folder()
    let rig = try await app(home.me, folder, faults: Faults(at: {
      guard $0 == "written AssetV2", restarts.value == 0 else { return }
      restarts.value = 1
      try await restart(server)
    }))
    // Whether the acknowledgement reaches the new process or not, nothing is lost.
    _ = try? await rig.sync()
    #expect(restarts.value == 1)
    _ = await rig.connection.check()
    try await settles(rig)
    try await check(home.me, rig)
    await rig.close()
  }

  @Test(arguments: variants) func killedInTheMiddleAndStartedAgain(_ server: Variant) async throws {
    let home = try await home(server)
    try await home.partner()
    let (folder, copy) = (Folder(), Folder())
    let rig = try await app(home.me, folder, faults: Faults(at: { if $0 == "written PartnerAssetV2" { throw Refused(description: "killed") } }))
    #expect(await failure { try await rig.sync() } is Refused)
    for file in ["core.sqlite", "core.sqlite-wal"] {
      try FileManager.default.copyItem(at: folder.url.appendingPathComponent(file), to: copy.url.appendingPathComponent(file))
    }
    await rig.close()
    let after = try await Rig(copy.url, server.address, stored: rig.store.value)
    try await settles(after)
    try await check(home.me, after)
    await after.close()
  }

  @Test(arguments: variants) func theServerAsksForAReset(_ server: Variant) async throws {
    let home = try await home(server)
    let folder = Folder()
    let rig = try await app(home.me, folder)
    try await settles(rig)
    let before = Set(try await assets(rig).keys)
    // Deleted a month ago, and the server has forgotten that it did.
    try await home.me.call("DELETE", "/assets", ["ids": J([home.mine[0]]), "force": true])
    let audit = "asset_audit WHERE \"assetId\" = '\(home.mine[0])'"
    try await waits("deleted") { try await database(server, "SELECT count(*) FROM \(audit)") != "0" }
    try await database(server, "DELETE FROM \(audit)")
    try await syncs(rig)
    #expect(try await Set(assets(rig).keys) == before, "nothing says it is gone")
    try await database(server, "UPDATE session SET \"isPendingSyncReset\" = true WHERE \"userId\" = '\(home.me.userId)'")
    let seen = Shared<[Int]>([])
    let watching = Rig.Watching(rig, seen)
    rig.onStep.value = { if $0.hasPrefix("written") { await watching.look() } }
    try await syncs(rig)
    #expect(seen.value.count > 2 && seen.value.dropLast().allSatisfy { $0 >= before.count }, "\(seen.value)")
    #expect(try await assets(rig)[home.mine[0]] == nil)
    try await check(home.me, rig)
    await rig.close()
  }

  @Test(arguments: variants) func eventsBringAnUploadAnAlbumAndTheConfig(_ server: Variant) async throws {
    let home = try await home(server)
    let folder = Folder()
    let rig = try await app(home.me, folder)
    let changes = Shared(0)
    let coordinator = SyncCoordinator(
      rig.sessions, rig.connection, rig.db, rig.cache, foreground: rig.foreground, zone: LiveValue(.gmt), log: rig.log,
      onServerChanged: { changes.change { $0 += 1 } }
    )
    rig.foreground.set(true)
    try await waits("synced") { coordinator.status.value.completedAt != nil && !coordinator.status.value.isRunning }
    try await waits("connected") { changes.value == 1 }
    try await Task.sleep(for: .seconds(3))
    let uploaded = try await home.me.upload("by another device")
    try await waits("the upload") { try await assets(rig)[uploaded] != nil }
    try await home.me.call("PATCH", "/albums/\(home.album)", ["albumName": "By another device"])
    try await home.me.call("DELETE", "/assets", ["ids": J([home.mine[0]]), "force": false])
    try await waits("the trash") { try await assets(rig)[home.mine[0]]?["deleted_at"]?.isNull == false }
    try await settles(rig)
    try await check(home.me, rig)
    let alice = try await admin(server)
    try await alice.call("PUT", "/system-config", try await alice.call("GET", "/system-config"))
    try await waits("the config") { changes.value > 1 }
    // Off the air, then back.
    try await restart(server)
    let later = try await home.me.upload("after the restart")
    try await waits("back") { try await assets(rig)[later] != nil }
    await coordinator.stop()
    await rig.close()
  }

  @Test(arguments: variants.filter(\.isGallery)) func aLibraryLinkedToASpace(_ server: Variant) async throws {
    let home = try await home(server)
    let path = "/e2e-\(UUID().uuidString)"
    let files = Folder()
    for i in 1...3 { try Self.png(32, 32).write(to: files.url.appendingPathComponent("library \(i).png")) }
    try await docker("cp", files.url.path, "\(container(server, "server")):\(path)")
    let alice = try await admin(server)
    let library = try #require(
      try await alice.call("POST", "/libraries", ["ownerId": J(alice.userId), "name": "Library", "importPaths": J([path])])["id"]?.string
    )
    try await alice.call("POST", "/libraries/\(library)/scan")
    try await waits("scanned") { try await alice.call("GET", "/libraries/\(library)/statistics")["total"] == 3 }
    let space = try #require(try await alice.call("POST", "/shared-spaces", ["name": "With a library"])["id"]?.string)
    try await alice.call("POST", "/shared-spaces/\(space)/members", ["userId": J(home.me.userId), "role": "viewer"])
    try await alice.call("PUT", "/shared-spaces/\(space)/libraries", ["libraryId": J(library)])
    let folder = Folder()
    let rig = try await app(home.me, folder)
    try await settles(rig)
    try await check(home.me, rig)
    #expect(try await assets(rig).values.filter { $0["library_id"]?.string == library }.count == 3)
    try await alice.call("DELETE", "/shared-spaces/\(space)/libraries/\(library)")
    try await syncs(rig)
    try await check(home.me, rig)
    #expect(try await assets(rig).values.filter { $0["library_id"]?.string == library }.isEmpty)
    await rig.close()
  }
}

extension Rig {
  /// Counts the photos that are here, at each step it is told of.
  struct Watching: Sendable {
    let rig: Rig
    let seen: Shared<[Int]>

    init(_ rig: Rig, _ seen: Shared<[Int]>) {
      self.rig = rig
      self.seen = seen
    }

    func look() async {
      let count = (try? await rig.rows("remote_asset").count) ?? -1
      seen.change { $0.append(count) }
    }
  }
}
