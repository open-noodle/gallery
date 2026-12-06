import CoreAPI
@testable import CoreDB
import CoreGraphics
import CoreHTTP
import CoreModel
import CoreREST
@testable import FeatureSearch
import Foundation
import ImageIO
import Testing
import UniformTypeIdentifiers
@testable import UITimeline

private let testServers = ProcessInfo.processInfo.environment["GNA_TESTSERVERS"].flatMap { Int($0) }

/// Against `gallery-android/tools/testserver.sh`: `GNA_SET=ios-search GNA_PORT_OFFSET=1300 … up gallery immich`, then
/// `GNA_SET=ios-search GNA_TESTSERVERS=1300 swift test --filter SearchFlowServerTests`. A space member searches a space whose
/// photos this device has not synced but one, and opens one of the others in the viewer: its row comes from the server by its
/// id, as does its picture.
@Suite(.serialized, .enabled(if: testServers != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct SearchFlowServerTests {
  static func address(_ port: Int) -> String { "http://127.0.0.1:\(port + (testServers ?? 0))/api" }

  struct Refused: Error, CustomStringConvertible { let description: String }

  /// The server as a user's other client: a transport for the app's calls, and the calls that make the photos.
  struct User: HTTPTransport {
    let address: String
    let token: String
    let id: RemoteId

    func execute(_ request: ApiRequest) async throws -> Data {
      var parts = URLComponents(string: address + "/" + request.path.map {
        $0.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? $0
      }.joined(separator: "/"))
      let items = request.query.flatMap { name, values in values.map { URLQueryItem(name: name, value: $0) } }
      if !items.isEmpty { parts?.queryItems = items }
      var r = URLRequest(url: try #require(parts?.url))
      r.httpMethod = request.method
      r.httpBody = request.body
      if request.body != nil { r.setValue(request.contentType, forHTTPHeaderField: "Content-Type") }
      r.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
      let (data, response) = try await URLSession.shared.data(for: r)
      switch (response as? HTTPURLResponse)?.statusCode ?? 0 {
      case 200..<300: return data
      case 400: throw AppError.validation(String(decoding: data, as: UTF8.self))
      case 401: throw AppError.unauthorized
      case 403: throw AppError.forbidden
      case 404: throw AppError.gone
      default: throw AppError.unreachable
      }
    }

    func json(_ method: String, _ path: String, _ body: [String: Any]? = nil) async throws -> Any? {
      let data = try await execute(ApiRequest(
        method: method, path: path.split(separator: "/").map(String.init),
        body: try body.map { try JSONSerialization.data(withJSONObject: $0) }
      ))
      return data.isEmpty ? nil : parsedJSON(data)
    }

    func upload(_ name: String, at: String) async throws -> RemoteId {
      let boundary = UUID().uuidString
      var body = Data()
      for (field, value) in [("deviceAssetId", name), ("deviceId", "search-e2e"), ("fileCreatedAt", at), ("fileModifiedAt", at)] {
        body += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"\(field)\"\r\n\r\n\(value)\r\n".utf8)
      }
      body += Data("--\(boundary)\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"\(name)\"\r\nContent-Type: image/png\r\n\r\n".utf8)
      body += try png() + Data("\r\n--\(boundary)--\r\n".utf8)
      let data = try await execute(ApiRequest(method: "POST", path: ["assets"], body: body, contentType: "multipart/form-data; boundary=\(boundary)"))
      return try #require(((parsedJSON(data) as? [String: Any])?["id"] as? String).flatMap { RemoteId($0) })
    }
  }

  static func png() throws -> Data {
    var pixels = (0..<64 * 48 * 4).map { _ in UInt8.random(in: 0...255) }
    let image = try pixels.withUnsafeMutableBytes { bytes in
      try #require(CGContext(
        data: bytes.baseAddress, width: 64, height: 48, bitsPerComponent: 8, bytesPerRow: 64 * 4, space: CGColorSpaceCreateDeviceRGB(),
        bitmapInfo: CGImageAlphaInfo.noneSkipLast.rawValue
      )?.makeImage())
    }
    let data = NSMutableData()
    let out = try #require(CGImageDestinationCreateWithData(data, UTType.png.identifier as CFString, 1, nil))
    CGImageDestinationAddImage(out, image, nil)
    #expect(CGImageDestinationFinalize(out))
    return data as Data
  }

  static func login(_ address: String, _ email: String) async throws -> User {
    var r = URLRequest(url: try #require(URL(string: address + "/auth/login")))
    r.httpMethod = "POST"
    r.setValue("application/json", forHTTPHeaderField: "Content-Type")
    r.httpBody = Data(#"{"email":"\#(email)","password":"password"}"#.utf8)
    let (data, _) = try await URLSession.shared.data(for: r)
    let json = try #require(parsedJSON(data) as? [String: Any], "\(String(decoding: data, as: UTF8.self))")
    return User(
      address: address, token: try #require(json["accessToken"] as? String), id: try #require((json["userId"] as? String).flatMap { RemoteId($0) })
    )
  }

  static func newUser(_ address: String, _ name: String) async throws -> User {
    let admin = try await login(address, "alice@test.local"), email = "\(name)-\(UUID().uuidString.lowercased())@test.local"
    _ = try await admin.json("POST", "admin/users", ["email": email, "password": "password", "name": name, "shouldChangePassword": false])
    return try await login(address, email)
  }

  /// The server indexes an upload a moment after it: a search before that would test the server's pace, not the app.
  static func indexed(_ calls: SearchCalls, _ plan: SearchPlan, _ count: Int) async throws {
    for _ in 0..<100 {
      let found = plan.source == .timeline
        ? try await calls.months(plan).reduce(0) { $0 + $1.count } : try await calls.page(plan, 1).results.count
      if found >= count { return }
      try await Task.sleep(for: .milliseconds(200))
    }
  }

  func ports(_ user: User, _ device: Device, _ rows: ServerRows) -> SearchPorts {
    let calls = SearchCalls(ApiCaller(user))
    var ports = SearchPorts(results: calls, options: calls, local: device.timelines, rows: rows)
    ports.zone = { device.zone }
    return ports
  }

  /// Given Anna's three photos in a space Ben is a member of, and only one of them synced on Ben's phone: Ben's search of the
  /// space shows the three under their days, the synced one as his own row, and an unsynced one opens in the viewer, completed
  /// by `GET /assets/{id}` with its name, and its picture comes by its id.
  @Test func aSpacePhotoThisPhoneHasNotSyncedOpensInTheViewer() async throws {
    let address = Self.address(24811)
    let anna = try await Self.newUser(address, "Anna"), ben = try await Self.newUser(address, "Ben")
    let a = try await anna.upload("harbour.png", at: "2024-06-03T10:00:00.000Z")
    let b = try await anna.upload("market.png", at: "2024-06-02T10:00:00.000Z")
    let c = try await anna.upload("lighthouse.png", at: "2023-09-10T10:00:00.000Z")
    let space = try #require((try await anna.json("POST", "shared-spaces", ["name": "Coast"]) as? [String: Any])?["id"] as? String)
    _ = try await anna.json("POST", "shared-spaces/\(space)/members", ["userId": "\(ben.id)", "role": "viewer"])
    _ = try await anna.json("POST", "shared-spaces/\(space)/assets", ["assetIds": ["\(a)", "\(b)", "\(c)"]])

    let device = try await Device(user: ben.id)
    defer { Task { await device.close() } }
    try await device.synced(a, owner: anna.id, name: "harbour.png", at: "2024-06-03T10:00:00Z")
    let rows = ServerRows()
    let feature = await SearchFeature(ports(ben, device, rows))
    let server = await feature.capabilities()
    #expect(server.isGallery && server.hasOptions)
    // What widgets gate on, by the names the server gives them (search spec 6.15).
    #expect(server.features.isSuperset(of: ["searchOptions", "localTakenRange", "search"]))
    let spaceId = try #require(RemoteId(space))
    let source = await feature.timeline(.space(spaceId), SearchState(), on: server, beside: .space(spaceId))
    #expect(source.plan.source == .timeline)
    try await Self.indexed(SearchCalls(ApiCaller(ben)), source.plan, 3)
    let s = try #require(await states(of: source) { $0.count == 3 }.last)
    let mine = try #require(try await device.rowKey(a))
    #expect((0..<3).map { s.key($0) } == [mine, RowKey(server: b), RowKey(server: c)])
    #expect(TimelineIndex(s).starts(.year) == [0, 2] && source.answer.value.total == 3)

    // The grid's picture of an unsynced one, by its id, as Ben.
    let facts = try await rows.facts([RowKey(server: c)]) { _ in [:] }
    #expect(facts[RowKey(server: c)]?.ref.remote == c && facts[RowKey(server: c)]?.owner == anna.id)
    // The server makes it a moment after the upload.
    var thumbnail = Data()
    for _ in 0..<100 where thumbnail.isEmpty {
      thumbnail = (try? await ben.execute(ApiRequest(method: "GET", path: ["assets", "\(c)", "thumbnail"]))) ?? Data()
      if thumbnail.isEmpty { try await Task.sleep(for: .milliseconds(200)) }
    }
    #expect(thumbnail.count > 100)

    // The viewer: at once from the answer, then the whole asset from the server.
    let viewer = ServerRowsLibrary(DatabaseViewerLibrary(device.db), rows: rows, assets: ServerAssetCalls(ApiCaller(ben)), viewer: ben.id)
    var followed: [ViewerRow?] = []
    for try await row in viewer.rows(RowKey(server: c)) { followed.append(row) }
    #expect(followed.count == 2 && followed.first??.name == "" && followed.last??.name == "lighthouse.png")
    #expect(followed.last??.owner == anna.id && followed.last??.width == 64 && followed.last??.ref.row == RowKey(server: c))
    let details = try await viewer.facts(RowKey(server: c))
    #expect(details?.ownerName == "Anna")
    let own = try await viewer.row(mine)
    #expect(own?.name == "harbour.png")
  }

  /// Given stock Immich, which has no months and no spaces: a search of one's own library reads pages, and a photo this phone
  /// has not synced opens in the viewer the same way.
  @Test func stockImmichsPagesOpenInTheViewer() async throws {
    let address = Self.address(24813)
    let anna = try await Self.newUser(address, "Anna")
    let a = try await anna.upload("dune.png", at: "2024-05-01T10:00:00.000Z")
    let b = try await anna.upload("pier.png", at: "2024-04-01T10:00:00.000Z")
    let device = try await Device(user: anna.id)
    defer { Task { await device.close() } }
    let rows = ServerRows()
    let feature = await SearchFeature(ports(anna, device, rows))
    let server = await feature.capabilities()
    // Stock's features cannot be read as ours, so it has none to gate on: every gated widget stays hidden.
    #expect(!server.isGallery && server.features.isEmpty)
    let source = await feature.timeline(.photos(), SearchState(), on: server, beside: .main(.both))
    #expect(source.plan.source == .metadata)
    try await Self.indexed(SearchCalls(ApiCaller(anna)), source.plan, 2)
    let s = try #require(await states(of: source) { $0.count == 2 }.last)
    #expect((0..<2).map { s.key($0) } == [RowKey(server: a), RowKey(server: b)] && source.answer.value.total == 2)
    // The server reads the picture's size a moment after the upload, in its metadata job: until then the asset has none.
    var height = 0
    for _ in 0..<100 where height == 0 {
      let asset = try? parsedJSON(await anna.execute(ApiRequest(method: "GET", path: ["assets", "\(b)"]))) as? [String: Any]
      height = asset?["height"] as? Int ?? 0
      if height == 0 { try await Task.sleep(for: .milliseconds(200)) }
    }
    #expect(height == 48, "the server read the size")
    let viewer = ServerRowsLibrary(DatabaseViewerLibrary(device.db), rows: rows, assets: ServerAssetCalls(ApiCaller(anna)), viewer: anna.id)
    var followed: [ViewerRow?] = []
    for try await row in viewer.rows(RowKey(server: b)) { followed.append(row) }
    #expect(followed.last??.name == "pier.png" && followed.last??.height == 48)
  }
}
