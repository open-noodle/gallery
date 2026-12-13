import CoreAPI
import Foundation
import Security

public enum VaultError: Error, Equatable {
  /// The device has not been unlocked since it started.
  case locked
  case full
  case failed(Int32)
}

/// What the user can be told of an error that stopped the start.
public func startupProblem(_ error: any Error) -> StartupProblem {
  switch error {
  case VaultError.full: return .storageFull
  case is VaultError: return .keychain
  case let error as CocoaError where error.code == .fileWriteOutOfSpace: return .storageFull
  case let error as POSIXError where error.code == .ENOSPC: return .storageFull
  default: return .other
  }
}

/// Where secrets are kept. A write replaces the whole value in one step.
public protocol SecretVault: Sendable {
  func read(_ name: String) throws -> Data?
  func write(_ name: String, _ value: Data) throws
  func delete(_ name: String) throws
  /// Everything of this app's.
  func wipe() throws
}

/// The keychain: on this device only, readable once it was unlocked after a start, because backup runs while it is locked.
public struct KeychainVault: SecretVault {
  private let service: String
  /// Shared with the extensions; nil for the app alone.
  private let group: String?

  public init(service: String, group: String?) {
    self.service = service
    self.group = group
  }

  private func query(_ name: String? = nil) -> [CFString: Any] {
    var query: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecUseDataProtectionKeychain: true, kSecAttrSynchronizable: false,
    ]
    if let name { query[kSecAttrAccount] = name }
    if let group { query[kSecAttrAccessGroup] = group }
    return query
  }

  public func read(_ name: String) throws -> Data? {
    var query = query(name)
    query[kSecReturnData] = true
    var found: CFTypeRef?
    let status = SecItemCopyMatching(query as CFDictionary, &found)
    if status == errSecItemNotFound { return nil }
    try check(status)
    return found as? Data
  }

  public func write(_ name: String, _ value: Data) throws {
    let change = [kSecValueData: value, kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly] as [CFString: Any]
    let status = SecItemUpdate(query(name) as CFDictionary, change as CFDictionary)
    if status != errSecItemNotFound { return try check(status) }
    try check(SecItemAdd(query(name).merging(change) { $1 } as CFDictionary, nil))
  }

  public func delete(_ name: String) throws { try remove(query(name)) }
  public func wipe() throws { try remove(query()) }

  private func remove(_ query: [CFString: Any]) throws {
    let status = SecItemDelete(query as CFDictionary)
    if status != errSecItemNotFound { try check(status) }
  }

  /// Internal for KeychainVaultStatusTests: a locked device or a full disk cannot be made in a test.
  func check(_ status: OSStatus) throws {
    switch status {
    case errSecSuccess: return
    case errSecInteractionNotAllowed: throw VaultError.locked
    case errSecDiskFull: throw VaultError.full
    default: throw VaultError.failed(status)
    }
  }
}

/// The keychain outlives the app. A token without the marker beside the database belongs to an installation that is gone, and
/// the server would send an empty database only what changed since.
public enum InstallMarker {
  public static func check(_ marker: URL, _ vault: any SecretVault) throws {
    let files = FileManager.default
    guard !files.fileExists(atPath: marker.path) else { return }
    try vault.wipe()
    try files.createDirectory(at: marker.deletingLastPathComponent(), withIntermediateDirectories: true)
    try Data().write(to: marker, options: storageOptions)
  }

  /// Everything of the app, as after installing it. What cannot be removed stops nothing else; the first failure is thrown.
  public static func clear(_ vault: any SecretVault, folders: [URL]) throws {
    var failure: (any Error)?
    func attempt(_ work: () throws -> Void) {
      do { try work() } catch { failure = failure ?? error }
    }
    attempt { try vault.wipe() }
    for folder in folders {
      let inside = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? []
      for file in inside { attempt { try FileManager.default.removeItem(at: file) } }
    }
    if let failure { throw failure }
  }
}

/// Readable by background runs on a locked device, and replaced as a whole.
let storageOptions: Data.WritingOptions = [.atomic, .completeFileProtectionUntilFirstUserAuthentication]

/// One secret value. What cannot be read counts as not there.
public struct SealedValue<Value: Codable & Sendable>: Sendable {
  private let vault: any SecretVault
  private let name: String
  private let onProblem: @Sendable (any Error) -> Void

  public init(_ vault: any SecretVault, _ name: String, onProblem: @escaping @Sendable (any Error) -> Void = { _ in }) {
    self.vault = vault
    self.name = name
    self.onProblem = onProblem
  }

  /// Fails only while the device is locked, which says nothing about what is there.
  func readOrLocked() throws -> Value? {
    do {
      return try vault.read(name).map { try JSONDecoder().decode(Value.self, from: $0) }
    } catch VaultError.locked {
      throw VaultError.locked
    } catch {
      // The text of a decoding error quotes what it read, so only its kind is passed on.
      onProblem(error is DecodingError ? Unreadable(name: name) : error)
      return nil
    }
  }

  func read() -> Value? { (try? readOrLocked()) ?? nil }
  func write(_ value: Value) throws { try vault.write(name, JSONEncoder().encode(value)) }
  func delete() throws { try vault.delete(name) }
}

struct Unreadable: Error, CustomStringConvertible {
  let name: String
  var description: String { "unreadable \(name)" }
}
