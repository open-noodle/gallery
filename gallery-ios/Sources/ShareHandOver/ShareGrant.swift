import CoreAPI
import CoreHTTP
import CoreModel
import Foundation

/// What the app tells the share extension about who is signed in (31.1). Without it the extension asks to sign in first.
/// Nothing in it lets anybody act as the account.
public struct ShareGrant: Codable, Hashable, Sendable {
  public let account: AccountKey
  public let generation: Int64
  /// The address uploads go to, ending in `/api`, without a user name or password.
  public let endpoint: String
  /// As the user knows the server and the account.
  public let server: String
  public let user: String
  /// The app's, so the server sees one device.
  public let deviceId: String
  /// The app's own choice of language, if it made one.
  public let language: String?

  public init(
    account: AccountKey, generation: Int64, endpoint: String, server: String, user: String, deviceId: String, language: String?
  ) {
    self.account = account
    self.generation = generation
    self.endpoint = endpoint
    self.server = server
    self.user = user
    self.deviceId = deviceId
    self.language = language
  }
}

/// What lets the extension upload by itself: an API key of this device that may do nothing but upload (`asset.upload`), and
/// the custom headers of the server's address. Never the account's token, which stays in the app's own keychain group.
public struct ShareKey: Codable, Hashable, Sendable {
  public let id: String
  public let secret: String
  public let headers: [CustomHeader]

  public init(id: String, secret: String, headers: [CustomHeader]) {
    self.id = id
    self.secret = secret
    self.headers = headers
  }
}

/// Where both are kept: the grant as a file of the app group, the key in the app group's keychain group, which the share
/// extension can read without a keychain entitlement of its own (the app's own group stays the app's).
public struct ShareGrants: Sendable {
  private let file: URL
  private let vault: any SecretVault
  private static let keyName = "share-key"

  public init(file: URL, vault: any SecretVault) {
    self.file = file
    self.vault = vault
  }

  public func grant() -> ShareGrant? {
    guard let data = try? Data(contentsOf: file), data.count <= 64 * 1024, isShallowJSON(data) else { return nil }
    return try? JSONDecoder().decode(ShareGrant.self, from: data)
  }

  /// Only one for the grant's own session counts.
  public func key(for grant: ShareGrant) -> ShareKey? {
    guard let data = try? vault.read(Self.keyName), isShallowJSON(data),
          let kept = try? JSONDecoder().decode(Kept.self, from: data), kept.account == grant.account,
          kept.generation == grant.generation
    else { return nil }
    return kept.key
  }

  /// The key of whatever session it was, to take it back on the server.
  public func anyKey() -> (AccountKey, ShareKey)? {
    guard let data = try? vault.read(Self.keyName), isShallowJSON(data), let kept = try? JSONDecoder().decode(Kept.self, from: data)
    else { return nil }
    return (kept.account, kept.key)
  }

  /// The key first: a grant is never there with another session's key.
  public func write(_ grant: ShareGrant, key: ShareKey?) throws {
    try? FileManager.default.removeItem(at: file)
    if let key {
      try vault.write(Self.keyName, JSONEncoder().encode(Kept(account: grant.account, generation: grant.generation, key: key)))
    } else {
      try vault.delete(Self.keyName)
    }
    try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
    try JSONEncoder().encode(grant).write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
  }

  /// The grant first: without it the extension uses no key.
  public func clear() throws {
    if FileManager.default.fileExists(atPath: file.path) { try FileManager.default.removeItem(at: file) }
    try vault.delete(Self.keyName)
  }

  private struct Kept: Codable {
    let account: AccountKey
    let generation: Int64
    let key: ShareKey
  }
}
