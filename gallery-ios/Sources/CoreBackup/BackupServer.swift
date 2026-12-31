import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// What the server says about some bytes before they are sent.
enum CheckAnswer: Hashable, Sendable {
  case wanted
  /// It has `id`, which need not have these bytes: Gallery keeps one of several duplicates, and says so for the others.
  case has(RemoteId, isTrashed: Bool)
  case refused(String?)
}

/// What the server says about an asset by its id.
enum AssetAnswer: Hashable, Sendable {
  case found(owner: RemoteId?, sha1: Data?, isTrashed: Bool, video: RemoteId?)
  /// It does not exist, or it is in the locked folder. The server does not say which.
  case unreadable
}

/// How an upload ended, as far as the server is concerned.
enum ServerAnswer: Hashable, Sendable {
  /// `isCreated` is false when the server had it, or has something else that it keeps instead.
  case taken(RemoteId, isCreated: Bool)
  /// The server does not have it and does not want it.
  case refused(Refusal, String?)
  /// No answer that says anything. The server may have it.
  case unknown
}

enum Refusal: String, CaseIterable, Sendable { case quota, mismatch, tooLarge, rejected, unauthorized }

/// The server's side of a backup, for one session. Fails with `AppError`.
struct BackupServer: Sendable {
  let connection: ServerConnection
  let session: Session

  private var transport: any HTTPTransport { connection.transport(session) }

  /// In the order of `sha1s`; nil where the server gave no answer.
  func check(_ sha1s: [Data]) async throws -> [CheckAnswer?] {
    let asked = sha1s.map { ["id": $0.hex, "checksum": $0.hex] }
    let answer = try await call("POST", ["assets", "bulk-upload-check"], ["assets": asked])
    guard let results = (answer as? [String: Any])?["results"] as? [Any] else { throw undecodable }
    let byId = Dictionary(results.compactMap { $0 as? [String: Any] }.compactMap { result in
      (result["id"] as? String).map { ($0, result) }
    }) { first, _ in first }
    return sha1s.map { sha1 in
      guard let result = byId[sha1.hex] else { return nil }
      if result["action"] as? String == "accept" { return .wanted }
      guard let id = (result["assetId"] as? String).flatMap({ RemoteId($0) }) else {
        return .refused(result["reason"] as? String)
      }
      return .has(id, isTrashed: result["isTrashed"] as? Bool ?? false)
    }
  }

  func asset(_ id: RemoteId) async throws -> AssetAnswer {
    do {
      guard let asset = try await call("GET", ["assets", "\(id)"]) as? [String: Any] else { throw undecodable }
      return .found(
        owner: (asset["ownerId"] as? String).flatMap { RemoteId($0) },
        sha1: (asset["checksum"] as? String).flatMap { Data(base64Encoded: $0) }.flatMap { $0.count == 20 ? $0 : nil },
        isTrashed: asset["isTrashed"] as? Bool ?? false, video: (asset["livePhotoVideoId"] as? String).flatMap { RemoteId($0) }
      )
    } catch AppError.validation, AppError.gone, AppError.forbidden {
      // "Not found or no asset.read access" is a 400.
      return .unreadable
    }
  }

  /// The first is the cover. A stack whose cover is among them comes along whole.
  func stack(_ assets: [RemoteId]) async throws {
    _ = try await call("POST", ["stacks"], ["assetIds": assets.map(\.description)])
  }

  /// Into an album. The server answers for each photo (added, there already, not allowed); whatever it says, there is nothing
  /// more to do for it. An album that is gone or not the user's is a 400.
  func add(_ assets: [RemoteId], toAlbum album: RemoteId) async throws {
    _ = try await call("PUT", ["albums", "\(album)", "assets"], ["ids": assets.map(\.description)])
  }

  /// Into a space, as its page adds them. All or nothing: one photo the user may not share there refuses all (400); what is
  /// there already is no refusal. Not a member, or a viewer: 403.
  func add(_ assets: [RemoteId], toSpace space: RemoteId) async throws {
    _ = try await call("POST", ["shared-spaces", "\(space)", "assets"], ["assetIds": assets.map(\.description)])
  }

  /// Out of the trash, as the trash's own restore does. What is not in it, or not the user's, is left as it is.
  func restore(_ assets: [RemoteId]) async throws {
    _ = try await call("POST", ["trash", "restore", "assets"], ["ids": assets.map(\.description)])
  }

  /// The owner may.
  func attach(video: RemoteId, to photo: RemoteId) async throws {
    _ = try await call("PATCH", ["assets", "\(photo)"], ["livePhotoVideoId": "\(video)"])
  }

  /// The file extensions it takes, lower case with the dot. Nil: it does not say, so all.
  func mediaTypes() async throws -> Set<String>? {
    let types: [String: Any]?
    do {
      types = try await call("GET", ["server", "media-types"]) as? [String: Any]
    } catch AppError.unsupported, AppError.gone {
      return nil
    }
    guard let types else { throw undecodable }
    guard let images = types["image"] as? [Any], let videos = types["video"] as? [Any] else { return nil }
    return Set((images + videos).compactMap { ($0 as? String)?.lowercased() })
  }

  /// What the account has left. Nil where there is no limit.
  func room() async throws -> Int64? {
    guard let me = try await call("GET", ["users", "me"]) as? [String: Any] else { throw undecodable }
    guard let quota = (me["quotaSizeInBytes"] as? NSNumber)?.int64Value else { return nil }
    return quota - ((me["quotaUsageInBytes"] as? NSNumber)?.int64Value ?? 0)
  }

  /// `isWhole` says afterwards whether the whole form went out.
  func upload(
    _ form: UploadForm, _ body: UploadBody, sha1: Data, onAnyNetwork: Bool, onSent: @escaping @Sendable (Int64) -> Void
  ) async throws -> ServerAnswer {
    // The server looks it up before it reads the body, and Gallery compares it with the bytes that came.
    let answer = try await connection.upload(
      session, ["assets"], headers: [("x-immich-checksum", sha1.hex), ("Content-Type", form.contentType)], body,
      onAnyNetwork: onAnyNetwork,
      onSent: onSent
    )
    return Self.read(answer.code, answer.body, isWhole: body.taken == body.length)
  }

  static func read(_ code: Int, _ body: Data, isWhole: Bool) -> ServerAnswer {
    let json = parsedJSON(body) as? [String: Any]
    let sent = json?["message"]
    let message = sent as? String ?? (sent as? [Any]).map { $0.compactMap { $0 as? String }.joined(separator: "\n") }
    switch code {
    case 200, 201:
      guard let id = (json?["id"] as? String).flatMap({ RemoteId($0) }) else { return .unknown }
      // Whoever answers before all of it was sent has it from somewhere else.
      return .taken(id, isCreated: code == 201 && json?["status"] as? String != "duplicate" && isWhole)
    case 401: return .refused(.unauthorized, message)
    case 413: return .refused(.tooLarge, message)
    case 507: return .refused(.quota, message)
    case 400 where (message ?? "").hasPrefix("Quota "): return .refused(.quota, message)
    case 400 where message == "Checksum mismatch": return .refused(.mismatch, message)
    // 408 and 429 are no opinion about the photo. What is no JSON may be a proxy's.
    case 400...499 where code != 408 && code != 429 && json != nil: return .refused(.rejected, message)
    default: return .unknown
    }
  }

  private func call(_ method: String, _ path: [String], _ body: [String: Any]? = nil) async throws -> Any? {
    let data = try body.map { try JSONSerialization.data(withJSONObject: $0) }
    return parsedJSON(try await transport.execute(ApiRequest(method: method, path: path, body: data)))
  }

  private var undecodable: AppError { .bug(UndecodableAnswer()) }
}

struct UndecodableAnswer: Error {}

extension Data {
  var hex: String { map { String(format: "%02x", $0) }.joined() }
}
