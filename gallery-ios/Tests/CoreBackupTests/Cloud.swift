@testable import CoreHTTP
import CoreModel
import CryptoKit
import Foundation
import Synchronization

func sha1(_ data: Data) -> Data { Data(Insecure.SHA1.hash(data: data)) }
func hex(_ data: Data) -> String { data.map { String(format: "%02x", $0) }.joined() }

/// As much of a server as a backup talks to, with its rules: one asset per owner and bytes, the checksum looked up before the
/// body is taken, resolved duplicates (Gallery), bytes compared with the checksum that came with them (Gallery), quota, stacks,
/// videos of Live Photos. What it was asked is in `events`.
final class Cloud: Sendable {
  struct Asset: Sendable {
    let id: RemoteId
    let owner: String
    let sha1: Data
    let name: String
    var fields: [String: String]
    var isTrashed = false
    var visibility = "timeline"
    var video: RemoteId?
    var stack: RemoteId?
    var library: RemoteId?
    var size = 0
    /// The last change, which a sync brings.
    var isSeen = true
  }

  /// As Immich has them: made by name (two may share one), photos only ever added here.
  struct Album: Sendable {
    let id: RemoteId
    let owner: String
    let name: String
    let createdAt: Int64
    var assets: [RemoteId] = []
  }

  enum Event: Hashable, Sendable {
    case albumMade(String)
    /// What a request put into an album, of what it asked.
    case addedToAlbum(RemoteId, added: [RemoteId], asked: Int)
    /// What a request put into a space: all it asked, or nothing.
    case addedToSpace(RemoteId, [RemoteId])
    case checked(String, wanted: Bool)
    /// A whole body came. `isCreated` is false for a duplicate.
    case uploaded(String, isCreated: Bool, name: String)
    case rejected(String)
    case stacked([RemoteId])
    case attached(RemoteId, to: RemoteId)
    case deleted
  }

  struct State: Sendable {
    var assets: [RemoteId: Asset] = [:]
    var order: [RemoteId] = []
    var albums: [RemoteId: Album] = [:]
    var albumOrder: [RemoteId] = []
    /// Who may add to each, and what is in it.
    var spaces: [RemoteId: (editors: Set<String>, assets: [RemoteId])] = [:]
    /// Of one owner's bytes, the asset that is kept instead.
    var tombstones: [String: RemoteId] = [:]
    var quotas: [String: Int64] = [:]
    var ended = Set<String>()
    /// By stack, its cover.
    var covers: [RemoteId: RemoteId] = [:]
    var events: [Event] = []
    var tokens: [String] = []
    var types: [String]? = [".jpg", ".heic", ".mov", ".png", ".mp4"]
    var next: UInt64 = 1
    /// Uploads that are answered now, and the most there were.
    var open = 0, most = 0
  }

  let server: LocalServer
  let isGallery: Bool
  let state = Mutex(State())
  /// Instead of handling a request; nil to handle it.
  let before = Shared<@Sendable (Received) async -> Reply?>({ _ in nil })
  /// In the place of the answer, once the request was handled.
  let after = Shared<@Sendable (Received, Reply) async -> Reply>({ $1 })

  init(isGallery: Bool = true) async throws {
    self.isGallery = isGallery
    server = try await LocalServer()
    for path in [
      "/api/users/me", "/api/server/media-types", "/api/assets/bulk-upload-check", "/api/assets", "/api/stacks",
      "/api/server/ping", "/api/albums", "/api/trash/restore/assets",
    ] { route(path) }
  }

  // Albums

  /// As another client of `user` makes it.
  @discardableResult
  func album(_ user: String, _ name: String) -> Album {
    let album = state.withLock { Self.album(&$0, user, name) }
    route("/api/albums/\(album.id)/assets")
    return album
  }

  private static func album(_ state: inout State, _ user: String, _ name: String) -> Album {
    state.next += 1
    let album = Album(id: .number(state.next), owner: user, name: name, createdAt: 1_700_000_000_000 + Int64(state.next) * 1000)
    state.albums[album.id] = album
    state.albumOrder.append(album.id)
    return album
  }

  func albums(of user: String) -> [Album] {
    state.withLock { state in state.albumOrder.compactMap { state.albums[$0] }.filter { $0.owner == user } }
  }

  /// By name, the names of the photos in it.
  func albumContents(_ user: String) -> [String: [String]] {
    state.withLock { state in
      var out: [String: [String]] = [:]
      for id in state.albumOrder {
        guard let album = state.albums[id], album.owner == user else { continue }
        out[album.name, default: []] += album.assets.compactMap { state.assets[$0]?.name }
      }
      return out
    }
  }

  // Spaces

  /// One that `editors` may add their own photos to.
  func space(_ editors: Set<String>) -> RemoteId {
    let id = state.withLock { state in
      state.next += 1
      state.spaces[.number(state.next)] = (editors, [])
      return RemoteId.number(state.next)
    }
    route("/api/shared-spaces/\(id)/assets")
    return id
  }

  /// By name, the photos in it.
  func spaceContents(_ id: RemoteId) -> [String] {
    state.withLock { state in (state.spaces[id]?.assets ?? []).compactMap { state.assets[$0]?.name } }
  }

  /// As the server does it: a member who may not add is refused (403), and so is all of a request with one photo that is not
  /// the user's to share (400). What is there already is no refusal.
  private func spaceAssets(_ user: String, _ request: Received) -> Reply {
    let parts = request.path.split(separator: "/")
    guard request.method == "POST", parts.count == 4, let id = RemoteId(String(parts[2])) else {
      return Self.error("Cannot \(request.method) \(request.path)", 404)
    }
    let ids = (request.json["assetIds"] as? [String] ?? []).compactMap { RemoteId($0) }
    return state.withLock { state in
      guard let space = state.spaces[id], space.editors.contains(user) else { return Self.error("Forbidden", 403) }
      guard ids.allSatisfy({ state.assets[$0]?.owner == user }) else { return Self.error("Not found or no asset.share access") }
      for asset in ids where !space.assets.contains(asset) { state.spaces[id]?.assets.append(asset) }
      state.events.append(.addedToSpace(id, ids))
      return Reply(code: 204)
    }
  }

  /// As the user does it on the web.
  func deleteAlbum(_ id: RemoteId) {
    state.withLock { state in
      state.albums[id] = nil
      state.albumOrder.removeAll { $0 == id }
    }
  }

  private static func time(_ millis: Int64) -> String {
    let format = ISO8601DateFormatter()
    format.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return format.string(from: Date(timeIntervalSince1970: Double(millis) / 1000))
  }

  private func albums(_ user: String, _ request: Received) -> Reply {
    if request.method == "POST" {
      guard let name = request.json["albumName"] as? String else { return Self.error("albumName must be a string") }
      let album = state.withLock { state in
        let album = Self.album(&state, user, name)
        state.events.append(.albumMade(name))
        return album
      }
      route("/api/albums/\(album.id)/assets")
      return json(Self.albumJSON(album), 201)
    }
    // Every album the user owns or that is shared with them; here only those they own.
    return json(albums(of: user).map(Self.albumJSON))
  }

  private static func albumJSON(_ album: Album) -> [String: Any] {
    [
      // As Gallery 5.2 to 5.11 and Immich 3.4.2 answer: the owner only among the album's users, no `ownerId`.
      "id": "\(album.id)", "albumUsers": [["user": ["id": "\(id(album.owner))", "name": album.owner], "role": "owner"]],
      "albumName": album.name, "description": "",
      "createdAt": time(album.createdAt), "updatedAt": time(album.createdAt), "albumThumbnailAssetId": NSNull(),
      "isActivityEnabled": true, "order": "desc", "assetCount": album.assets.count,
    ]
  }

  private func albumAssets(_ user: String, _ request: Received) -> Reply {
    let parts = request.path.split(separator: "/")
    guard request.method == "PUT", parts.count == 4, let id = RemoteId(String(parts[2])) else {
      if request.method == "DELETE" { state.withLock { $0.events.append(.deleted) } }
      return Self.error("Cannot \(request.method) \(request.path)", 404)
    }
    let ids = (request.json["ids"] as? [String] ?? []).compactMap { RemoteId($0) }
    return state.withLock { state in
      guard let album = state.albums[id], album.owner == user else {
        return Self.error("Not found or no album.addAsset access")
      }
      var added: [RemoteId] = []
      let results = ids.map { asset -> [String: Any] in
        if state.albums[id]?.assets.contains(asset) == true { return ["id": "\(asset)", "success": false, "error": "duplicate"] }
        guard state.assets[asset]?.owner == user else { return ["id": "\(asset)", "success": false, "error": "no_permission"] }
        state.albums[id]?.assets.append(asset)
        added.append(asset)
        return ["id": "\(asset)", "success": true]
      }
      state.events.append(.addedToAlbum(id, added: added, asked: ids.count))
      return (try? JSONSerialization.data(withJSONObject: results)).map { Reply.json(String(decoding: $0, as: UTF8.self)) }
        ?? Self.error("")
    }
  }

  func stop() { server.stop() }

  private func route(_ path: String) {
    server[path] = { [weak self] request in
      guard let self else { return Reply(hangsUp: true) }
      if let reply = await before.value(request) { return reply }
      return await after.value(request, handle(request))
    }
  }

  static func id(_ user: String) -> RemoteId { .number(UInt64(user.utf8.reduce(0) { $0 * 31 + Int($1) } & 0xFFFF) + 0x10000) }
  static func token(_ user: String, _ n: Int) -> String { "token-\(user)-\(n)" }

  // What others do to it

  func change<T: Sendable>(_ body: @Sendable (inout State) -> T) -> T { state.withLock { body(&$0) } }
  var events: [Event] { state.withLock { $0.events } }
  func forget() { state.withLock { $0.events = [] } }

  func of(_ user: String) -> [Asset] {
    state.withLock { state in state.order.compactMap { state.assets[$0] }.filter { $0.owner == user } }
  }
  func named(_ name: String) -> Asset? { state.withLock { state in state.assets.values.first { $0.name == name } } }
  /// What a timeline shows.
  func shown(_ user: String) -> [String] { of(user).filter { $0.visibility != "hidden" && !$0.isTrashed }.map(\.name) }
  var uploads: [String] {
    events.compactMap { if case let .uploaded(_, _, name) = $0 { name } else { nil } }
  }

  var checks: [String] { events.compactMap { if case let .checked(sha1, _) = $0 { sha1 } else { nil } } }

  @discardableResult
  func store(_ user: String, _ bytes: String, name: String = "x.jpg", _ change: @Sendable (inout Asset) -> Void = { _ in })
    -> Asset
  {
    let asset = state.withLock { state in
      Self.store(&state, user, sha1(Data(bytes.utf8)), bytes.utf8.count, name, [:], change)
    }
    route("/api/assets/\(asset.id)")
    return asset
  }

  private static func store(
    _ state: inout State, _ user: String, _ sha1: Data, _ size: Int, _ name: String, _ fields: [String: String],
    _ change: (inout Asset) -> Void
  ) -> Asset {
    state.next += 1
    var asset = Asset(id: .number(state.next), owner: user, sha1: sha1, name: name, fields: fields)
    asset.visibility = fields["visibility"] ?? "timeline"
    asset.video = fields["livePhotoVideoId"].flatMap { RemoteId($0) }
    asset.size = size
    change(&asset)
    state.assets[asset.id] = asset
    state.order.append(asset.id)
    return asset
  }

  func edit(_ id: RemoteId, _ body: @Sendable (inout Asset) -> Void) {
    state.withLock { state in if state.assets[id] != nil { body(&state.assets[id]!) } }
  }

  func delete(_ id: RemoteId) {
    state.withLock { state in
      state.assets[id] = nil
      state.order.removeAll { $0 == id }
      state.tombstones = state.tombstones.filter { $0.value != id }
      for key in state.assets.keys where state.assets[key]?.video == id { state.assets[key]?.video = nil }
    }
  }

  /// The user resolved two duplicates: `kept` stays, and the bytes of `gone` are known as its.
  func resolve(kept: RemoteId, gone: Asset) {
    delete(gone.id)
    state.withLock { $0.tombstones[gone.owner + hex(gone.sha1)] = kept }
  }

  /// The names in each stack, its cover first, the others sorted.
  var stacks: [[String]] {
    state.withLock { state in
      state.covers.map { stack, cover in
        [state.assets[cover]?.name ?? "?"]
          + state.assets.values.filter { $0.stack == stack && $0.id != cover }.map(\.name).sorted()
      }.sorted { $0[0] < $1[0] }
    }
  }

  func used(_ user: String) -> Int64 { of(user).reduce(0) { $0 + Int64($1.size) } }

  private static func find(_ state: State, _ owner: String, _ sha1: String, isGallery: Bool) -> (RemoteId, Bool)? {
    if let asset = state.assets.values.first(where: { $0.owner == owner && hex($0.sha1) == sha1 }) {
      return (asset.id, asset.isTrashed)
    }
    if isGallery, let id = state.tombstones[owner + sha1] { return (id, false) }
    return nil
  }

  // Requests

  private func user(_ request: Received) -> String? {
    guard let at = request.cookie.range(of: "immich_access_token=") else { return nil }
    let token = String(request.cookie[at.upperBound...].prefix { $0 != ";" })
    let parts = token.split(separator: "-")
    return state.withLock { state in
      state.tokens.append(token)
      return parts.count == 3 && !state.ended.contains(token) ? String(parts[1]) : nil
    }
  }

  private static func error(_ message: String, _ code: Int = 400) -> Reply {
    .json(#"{"message":"\#(message)","statusCode":\#(code)}"#, code)
  }

  private func json(_ value: Any, _ code: Int = 200) -> Reply {
    .json((try? JSONSerialization.data(withJSONObject: value)).map { String(decoding: $0, as: UTF8.self) } ?? "{}", code)
  }

  private func handle(_ request: Received) async -> Reply {
    if request.path == "/api/server/ping" { return json(["res": "pong"]) }
    guard let user = user(request) else { return Self.error("Invalid user token", 401) }
    switch request.path {
    case "/api/users/me":
      let quota = state.withLock { $0.quotas[user] }
      return json([
        "id": "\(Self.id(user))", "email": "", "name": user, "quotaSizeInBytes": quota.map { $0 as Any } ?? NSNull(),
        "quotaUsageInBytes": used(user),
      ])
    case "/api/server/media-types":
      guard let types = state.withLock({ $0.types }) else { return Self.error("Cannot GET /api/server/media-types", 404) }
      return json(["image": types.filter { $0 != ".mov" }, "video": types.filter { $0 == ".mov" }, "sidecar": [".xmp"]])
    case "/api/assets/bulk-upload-check": return check(user, request)
    case "/api/assets": return await upload(user, request)
    case "/api/stacks": return stack(user, request)
    case "/api/trash/restore/assets": return restore(user, request)
    case "/api/albums": return albums(user, request)
    case let path where path.hasPrefix("/api/albums/"): return albumAssets(user, request)
    case let path where path.hasPrefix("/api/shared-spaces/"): return spaceAssets(user, request)
    default: return asset(user, request)
    }
  }

  private func check(_ user: String, _ request: Received) -> Reply {
    let asked = request.json["assets"] as? [[String: String]] ?? []
    let results = asked.map { asked -> [String: Any] in
      // Hex or base64, as Immich takes both (`fromChecksum`).
      let given = asked["checksum"] ?? "", id = asked["id"] ?? ""
      let sha1 = given.count == 28 ? Data(base64Encoded: given).map(hex) ?? given : given
      return state.withLock { state in
        let found = Self.find(state, user, sha1, isGallery: isGallery)
        state.events.append(.checked(sha1, wanted: found == nil))
        guard let found else { return ["id": id, "action": "accept"] }
        return ["id": id, "action": "reject", "reason": "duplicate", "assetId": "\(found.0)", "isTrashed": found.1]
      }
    }
    return json(["results": results])
  }

  private func asset(_ user: String, _ request: Received) -> Reply {
    if request.method == "DELETE" { state.withLock { $0.events.append(.deleted) } }
    guard let id = RemoteId(String(request.path.split(separator: "/").last ?? "")),
          let asset = state.withLock({ $0.assets[id] }), asset.owner == user, asset.visibility != "locked"
    else { return Self.error("Not found or no asset.read access") }
    if request.method == "PATCH" {
      guard let video = (request.json["livePhotoVideoId"] as? String).flatMap({ RemoteId($0) }),
            let found = state.withLock({ $0.assets[video] }), found.owner == user
      else { return Self.error("Not found or no asset.update access") }
      guard found.name.lowercased().hasSuffix(".mov") else { return Self.error("Live photo video must be a video") }
      state.withLock { state in
        state.assets[id]?.video = video
        state.assets[video]?.visibility = "hidden"
        state.events.append(.attached(video, to: id))
      }
    }
    return json([
      "id": "\(id)", "ownerId": "\(Self.id(asset.owner))", "checksum": asset.sha1.base64EncodedString(),
      "isTrashed": asset.isTrashed,
      "livePhotoVideoId": asset.video.map { "\($0)" as Any } ?? NSNull(),
    ])
  }

  private func upload(_ user: String, _ request: Received) async -> Reply {
    state.withLock { state in
      state.open += 1
      state.most = max(state.most, state.open)
    }
    defer { state.withLock { $0.open -= 1 } }
    guard let form = Form(request) else {
      state.withLock { $0.events.append(.rejected("no form")) }
      return Self.error("Unexpected end of form")
    }
    let said = request["x-immich-checksum"] ?? ""
    let bytes = sha1(form.file), name = form.fileName
    let (reply, made) = state.withLock { state -> (Reply, RemoteId?) in
      func duplicate(_ id: RemoteId, _ sha1: String) -> (Reply, RemoteId?) {
        state.events.append(.uploaded(sha1, isCreated: false, name: name))
        return (.json(#"{"id":"\#(id)","status":"duplicate"}"#), nil)
      }
      func reject(_ why: String) -> (Reply, RemoteId?) {
        state.events.append(.rejected(why))
        return (Self.error(why), nil)
      }
      if let found = Self.find(state, user, said, isGallery: isGallery) { return duplicate(found.0, said) }
      if let types = state.types, !types.contains(where: { name.lowercased().hasSuffix($0) }) {
        return reject("Unsupported file type \(name)")
      }
      if form.file.isEmpty { return reject("File is empty") }
      if isGallery, !said.isEmpty, said != hex(bytes) { return reject("Checksum mismatch") }
      let used = state.assets.values.filter { $0.owner == user }.reduce(Int64(0)) { $0 + Int64($1.size) }
      if let quota = state.quotas[user], quota < used + Int64(form.file.count) { return reject("Quota has been exceeded!") }
      if let found = Self.find(state, user, hex(bytes), isGallery: isGallery) { return duplicate(found.0, hex(bytes)) }
      if let video = form.fields["livePhotoVideoId"], state.assets[RemoteId(video) ?? .number(0)]?.owner != user {
        return reject("Not found or no asset.update access")
      }
      let asset = Self.store(&state, user, bytes, form.file.count, name, form.fields) { _ in }
      state.events.append(.uploaded(hex(bytes), isCreated: true, name: name))
      return (.json(#"{"id":"\#(asset.id)","status":"created"}"#, 201), asset.id)
    }
    if let made { route("/api/assets/\(made)") }
    return reply
  }

  /// What is not the user's, or not in the trash, is left as it is.
  private func restore(_ user: String, _ request: Received) -> Reply {
    let ids = (request.json["ids"] as? [String] ?? []).compactMap { RemoteId($0) }
    return state.withLock { state in
      var count = 0
      for id in ids where state.assets[id]?.owner == user && state.assets[id]?.isTrashed == true {
        state.assets[id]?.isTrashed = false
        count += 1
      }
      return .json(#"{"count":\#(count)}"#)
    }
  }

  private func stack(_ user: String, _ request: Received) -> Reply {
    let ids = (request.json["assetIds"] as? [String] ?? []).compactMap { RemoteId($0) }
    return state.withLock { state in
      guard ids.count >= 2, Set(ids).count == ids.count, ids.allSatisfy({ state.assets[$0]?.owner == user }) else {
        return Self.error("Not found or no asset.update access")
      }
      state.next += 1
      let taken = Set(state.covers.filter { ids.contains($0.value) }.keys)
      let all = ids + state.order.filter { id in state.assets[id]?.stack.map { taken.contains($0) } == true }
      for stack in taken { state.covers[stack] = nil }
      for id in all { state.assets[id]?.stack = .number(state.next) }
      state.covers[.number(state.next)] = ids[0]
      state.events.append(.stacked(ids))
      return .json("{}", 201)
    }
  }
}

/// The parts of a form, which has to end as one.
struct Form {
  var fields: [String: String] = [:]
  var order: [String] = []
  var fileName = ""
  var file = Data()

  init?(_ request: Received) {
    guard let type = request["Content-Type"], let at = type.range(of: "boundary=") else { return nil }
    let boundary = Data("--\(type[at.upperBound...])".utf8)
    guard request.body.suffix(boundary.count + 4) == boundary + Data("--\r\n".utf8) else { return nil }
    var rest = request.body[...]
    var parts: [Data] = []
    while let found = rest.range(of: boundary) {
      parts.append(Data(rest[rest.startIndex..<found.lowerBound]))
      rest = rest[found.upperBound...]
    }
    for part in parts.dropFirst() {
      guard let head = part.range(of: Data("\r\n\r\n".utf8)) else { return nil }
      let text = String(decoding: part[part.startIndex..<head.lowerBound], as: UTF8.self)
      let content = Data(part[head.upperBound...].dropLast(2))
      guard let name = Self.parameter("name", text) else { return nil }
      if name == "assetData" {
        fileName = Self.parameter("filename", text) ?? ""
        file = content
      } else {
        fields[name] = String(decoding: content, as: UTF8.self)
        order.append(name)
      }
    }
  }

  private static func parameter(_ name: String, _ text: String) -> String? {
    guard let at = text.range(of: " \(name)=\"") else { return nil }
    return String(text[at.upperBound...].prefix { $0 != "\"" })
  }
}
