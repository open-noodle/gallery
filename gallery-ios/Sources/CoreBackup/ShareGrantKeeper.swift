import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import ShareHandOver

/// Keeps the share extension's grant true to the session (31.1). Where the extension may send by itself (https, no client
/// certificate, no proxy cookies, no password in the address) it also gets an API key of this device that may only upload;
/// the account's token never leaves the app's keychain group. A key of an earlier session of this device is taken back on the
/// server whenever a new one is made, also one that a sign-out could not take back because the token was already gone.
/// An upload key shows in the user's list of API keys, named for this device ("Gallery uploads from iPad 1a2b3c4d"), and
/// outlives a sign-out on the server until this device signs in again: on, the owner agreed (31, 2026-12-11). Where no key can
/// be made the extension hands what was shared over and the app sends it.
public enum ShareUploadKeys {
  public static let isOn = true
}

public actor ShareGrantKeeper {
  public struct Parts: Sendable {
    let grants: ShareGrants
    let engine: BackupEngine
    let secret: @Sendable () -> SessionSecret?
    /// What the app's own background session may send to.
    let canSend: @Sendable (Session) -> Bool
    let headers: @Sendable (ServerURL) -> [CustomHeader]
    let language: @Sendable () -> String?
    /// The key's name on the server, without this install's part.
    let name: String
    /// Whether an upload key is made on the server at all (`ShareUploadKeys.isOn`).
    let makesKeys: Bool

    public init(
      grants: ShareGrants, engine: BackupEngine, secret: @escaping @Sendable () -> SessionSecret?,
      canSend: @escaping @Sendable (Session) -> Bool, headers: @escaping @Sendable (ServerURL) -> [CustomHeader],
      language: @escaping @Sendable () -> String?, name: String, makesKeys: Bool = ShareUploadKeys.isOn
    ) {
      self.makesKeys = makesKeys
      self.grants = grants
      self.engine = engine
      self.secret = secret
      self.canSend = canSend
      self.headers = headers
      self.language = language
      self.name = name
    }
  }

  private let parts: Parts

  public init(_ parts: Parts) { self.parts = parts }

  /// At every start and return to the app, and after a sign-in.
  public func refresh() async {
    do {
      try await keep()
    } catch {
      parts.engine.parts.log("the share extension's grant", error)
    }
  }

  private func keep() async throws {
    let sessions = parts.engine.parts.sessions
    guard case let .active(session) = sessions.state.value, let secret = parts.secret(),
          let endpoint = ServerURL(secret.endpoint)
    else { return try parts.grants.clear() }
    let device = try await parts.engine.parts.journal.deviceId()
    let grant = ShareGrant(
      account: session.account, generation: session.generation, endpoint: endpoint.clean.text, server: endpoint.forDisplay,
      user: secret.user.email.isEmpty ? secret.user.name : secret.user.email, deviceId: device, language: parts.language()
    )
    let headers = parts.headers(endpoint)
    guard parts.makesKeys, parts.canSend(session), ShareSender.canSend(secret.endpoint) else {
      if parts.grants.grant() != grant || parts.grants.key(for: grant) != nil { try parts.grants.write(grant, key: nil) }
      return
    }
    if let key = parts.grants.key(for: grant), parts.grants.grant() == grant {
      if key.headers != headers { try parts.grants.write(grant, key: ShareKey(id: key.id, secret: key.secret, headers: headers)) }
      return
    }
    let name = "\(parts.name) \(device.prefix(8))"
    let transport = parts.engine.parts.connection.transport(session)
    var made: ShareKey?
    do {
      try await takeBack(name, transport)
      made = try await make(name, headers, transport)
    } catch let error as AppError {
      // An older server, or one that lets nobody make keys: the extension hands over and the app sends.
      parts.engine.parts.log("an upload key", error)
    }
    guard sessions.state.value == .active(session) else { return }
    try parts.grants.write(grant, key: made)
  }

  /// Every key this install made before.
  private func takeBack(_ name: String, _ transport: any HTTPTransport) async throws {
    let keys = parsedJSON(try await transport.execute(ApiRequest(method: "GET", path: ["api-keys"]))) as? [Any] ?? []
    for case let key as [String: Any] in keys where key["name"] as? String == name {
      guard let id = key["id"] as? String, RemoteId(id) != nil else { continue }
      _ = try await transport.execute(ApiRequest(method: "DELETE", path: ["api-keys", id]))
    }
  }

  private func make(_ name: String, _ headers: [CustomHeader], _ transport: any HTTPTransport) async throws -> ShareKey? {
    let body = try JSONSerialization.data(withJSONObject: ["name": name, "permissions": ["asset.upload"]])
    let answer = parsedJSON(try await transport.execute(ApiRequest(method: "POST", path: ["api-keys"], body: body))) as? [String: Any]
    guard let secret = answer?["secret"] as? String, !secret.isEmpty,
          let id = (answer?["apiKey"] as? [String: Any])?["id"] as? String, RemoteId(id) != nil
    else { return nil }
    return ShareKey(id: id, secret: secret, headers: headers)
  }
}
