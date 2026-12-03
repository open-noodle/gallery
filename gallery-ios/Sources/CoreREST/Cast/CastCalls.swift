import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// A session of the server's for a receiver alone (37.2): its token goes in the links the receiver opens itself.
public struct ReceiverSession: Hashable, Sendable {
  public let token: String
  /// Nil when the server did not say.
  public let expires: Date?
}

/// What casting asks of the server: the calls the Flutter app makes (`SessionsAPIRepository.createSession`,
/// `AssetApiRepository.getAssetMIMEType`), nothing more.
public struct CastCalls: Sendable {
  private let caller: ApiCaller

  public init(_ caller: ApiCaller) { self.caller = caller }

  /// 15 minutes, named as Flutter names it, so that it is the same row in the user's list of devices.
  public func receiverSession() async throws -> ReceiverSession {
    let body = try caller.encode(JSONValue.object([
      "deviceType": .string("Cast"), "deviceOS": .string("Google Cast"), "duration": .int(15 * 60),
    ]))
    let made: WireSession = try await caller.fetch(ApiRequest(method: "POST", path: ["sessions"], body: body))
    guard let token = made.token, !token.isEmpty else { throw AppError.bug(UndecodableAnswer()) }
    let expires = made.expiresAt.flatMap(serverMillis).map { Date(timeIntervalSince1970: Double($0) / 1000) }
    return ReceiverSession(token: token, expires: expires)
  }

  /// The original's type, which the receiver is told; nil when the server has none.
  public func mediaType(_ id: RemoteId) async -> String? {
    let read: WireAssetType? = try? await caller.fetch(ApiRequest(method: "GET", path: ["assets", id.description]))
    return read?.originalMimeType.flatMap { $0.isEmpty ? nil : $0 }
  }
}

private struct WireSession: Decodable {
  let token: String?
  let expiresAt: String?
}

private struct WireAssetType: Decodable {
  let originalMimeType: String?
}
