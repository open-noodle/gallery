import Foundation
import Security
import Testing
@testable import CoreHTTP

/// What the keychain's answers become. The keychain itself is tested on a simulator (SimulatorTests/KeychainTests): the Mac's
/// `swift test` cannot reach the data-protection keychain with an access group, and a locked device or a full disk cannot be
/// made there.
struct KeychainVaultStatusTests {
  let vault = KeychainVault(service: "status-tests", group: nil)

  @Test func successIsNoError() throws {
    try vault.check(errSecSuccess)
  }

  /// Before the first unlock: the start fails and says so, the session stays (iOS may start the app then).
  @Test func aLockedDeviceIsSaid() {
    #expect(throws: VaultError.locked) { try vault.check(errSecInteractionNotAllowed) }
    #expect(startupProblem(VaultError.locked) == .keychain)
  }

  @Test func aFullDiskIsSaid() {
    #expect(throws: VaultError.full) { try vault.check(errSecDiskFull) }
    #expect(startupProblem(VaultError.full) == .storageFull)
  }

  /// Any other status comes through as itself; "not found" is no error only where the vault asks for it (read, delete, wipe).
  @Test(arguments: [errSecMissingEntitlement, errSecItemNotFound, errSecDuplicateItem, errSecAuthFailed, errSecParam])
  func anythingElseKeepsItsStatus(_ status: OSStatus) {
    #expect(throws: VaultError.failed(status)) { try vault.check(status) }
  }
}
