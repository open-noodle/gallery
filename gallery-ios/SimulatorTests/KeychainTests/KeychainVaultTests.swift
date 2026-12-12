import CoreHTTP
import Foundation
import Security
import Testing

/// `KeychainVault` against the simulator's real keychain, in the app's own access group as the app uses it (`KeychainGroup`
/// in the host's Info.plist, one of the two groups its entitlements name). The Mac's `swift test` cannot reach the
/// data-protection keychain with an access group; every package test uses a fake vault.
/// Run: xcodebuild -scheme PhotoLibrary test -only-testing:KeychainTests (see tools/photo-library.sh for the build).
struct KeychainVaultTests {
  /// `$(AppIdentifierPrefix)de.opennoodle.gallery.photo-tests`, as the app's `KeychainGroup`.
  static let group = Bundle.main.object(forInfoDictionaryKey: "KeychainGroup") as? String ?? ""
  /// The second group of the host's entitlements: someone else's in the same keychain.
  static let otherGroup = group + ".other"

  /// Each test its own service, so that tests running side by side never see each other's items.
  let service = "keychain-tests.\(UUID().uuidString)"

  private func vault(_ service: String? = nil, group: String? = Self.group) -> KeychainVault {
    KeychainVault(service: service ?? self.service, group: group)
  }

  /// What the keychain holds of a service in a group, read past the vault.
  private func attributes(_ service: String, _ account: String, group: String = Self.group) -> [String: Any]? {
    let query: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: account, kSecAttrAccessGroup: group,
      kSecUseDataProtectionKeychain: true, kSecAttrSynchronizable: kSecAttrSynchronizableAny, kSecReturnAttributes: true,
      kSecMatchLimit: kSecMatchLimitAll,
    ]
    var found: CFTypeRef?
    guard SecItemCopyMatching(query as CFDictionary, &found) == errSecSuccess, let all = found as? [[String: Any]] else { return nil }
    #expect(all.count == 1, "one item per name")
    return all.first
  }

  private func cleanUp(_ services: String...) {
    for service in services + [self.service] {
      for group in [Self.group, Self.otherGroup] {
        let query: [CFString: Any] = [
          kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccessGroup: group, kSecUseDataProtectionKeychain: true,
        ]
        SecItemDelete(query as CFDictionary)
      }
    }
  }

  @Test func theHostHasItsGroups() throws {
    // Without the host's entitlements every other test would only prove that the keychain refuses.
    #expect(Self.group.hasSuffix(".de.opennoodle.gallery.photo-tests"), "\(Self.group)")
  }

  @Test func whatIsWrittenIsReadBack() throws {
    defer { cleanUp() }
    let vault = vault()
    #expect(try vault.read("token") == nil)
    try vault.write("token", Data("first".utf8))
    #expect(try vault.read("token") == Data("first".utf8))
    // Another vault of the same service and group reads it too: it is the keychain, not memory.
    #expect(try self.vault().read("token") == Data("first".utf8))
    #expect(try vault.read("other") == nil)
  }

  /// A write replaces the value and leaves one item, readable after the first unlock, on this device only, never in iCloud.
  @Test func aWriteReplacesAndIsThisDevicesAlone() throws {
    defer { cleanUp() }
    let vault = vault()
    try vault.write("token", Data("first".utf8))
    try vault.write("token", Data("second".utf8))
    #expect(try vault.read("token") == Data("second".utf8))
    let item = try #require(attributes(service, "token"))
    #expect(item[kSecAttrAccessible as String] as? String == kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
    #expect((item[kSecAttrSynchronizable as String] as? NSNumber)?.boolValue != true)
    #expect(item[kSecAttrAccessGroup as String] as? String == Self.group)
  }

  /// An item an earlier build wrote with another accessibility takes the vault's at its next write: the update path sets it too.
  @Test func anOverwriteTakesTheVaultsAccessibility() throws {
    defer { cleanUp() }
    let add: [CFString: Any] = [
      kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: "token", kSecAttrAccessGroup: Self.group,
      kSecUseDataProtectionKeychain: true, kSecValueData: Data("old".utf8), kSecAttrAccessible: kSecAttrAccessibleWhenUnlocked,
    ]
    #expect(SecItemAdd(add as CFDictionary, nil) == errSecSuccess)
    try vault().write("token", Data("new".utf8))
    #expect(try vault().read("token") == Data("new".utf8))
    let item = try #require(attributes(service, "token"))
    #expect(item[kSecAttrAccessible as String] as? String == kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly as String)
  }

  @Test func aDeleteTakesOneName() throws {
    defer { cleanUp() }
    let vault = vault()
    try vault.write("token", Data("t".utf8))
    try vault.write("cookies", Data("c".utf8))
    try vault.delete("token")
    #expect(try vault.read("token") == nil)
    #expect(try vault.read("cookies") == Data("c".utf8))
    // Deleting what is not there is no failure.
    try vault.delete("token")
  }

  /// A wipe (fresh install, reset, sign-out's clear) takes every item of the app's service in its group, and nothing of another
  /// service (the share extension's grant, `….share`) or of another group of the same service.
  @Test func aWipeTakesEverythingOfTheAppsAndNothingElse() throws {
    let share = service + ".share"
    defer { cleanUp(share) }
    let vault = vault()
    try vault.write("token", Data("t".utf8))
    try vault.write("cookies", Data("c".utf8))
    let shareVault = self.vault(share), otherGroup = self.vault(group: Self.otherGroup)
    try shareVault.write("grant", Data("g".utf8))
    try otherGroup.write("token", Data("o".utf8))
    try vault.wipe()
    #expect(try vault.read("token") == nil)
    #expect(try vault.read("cookies") == nil)
    #expect(try shareVault.read("grant") == Data("g".utf8))
    #expect(try otherGroup.read("token") == Data("o".utf8))
    // Wiping what is empty is no failure.
    try vault.wipe()
  }

  /// A status the vault does not name comes through as itself: here a group the app is not entitled to.
  @Test func aRefusalIsPassedOnWithItsStatus() throws {
    let stranger = vault(group: "ABCDE12345.not.this.app")
    #expect(throws: VaultError.failed(errSecMissingEntitlement)) { try stranger.write("token", Data("t".utf8)) }
    #expect(throws: VaultError.failed(errSecMissingEntitlement)) { try stranger.read("token") }
  }
}
