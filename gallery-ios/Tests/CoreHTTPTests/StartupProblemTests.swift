import CoreAPI
@testable import CoreHTTP
import Foundation
import Testing

/// Why the app could not start, so that the failure screen can say what to try (B14).
struct StartupProblemTests {
  @Test func theKeychainsRefusalsAreTheKeychains() {
    // -34018: a build without its keychain entitlement; -25291: no keychain available.
    #expect(startupProblem(VaultError.failed(-34018)) == .keychain)
    #expect(startupProblem(VaultError.failed(-25291)) == .keychain)
    #expect(startupProblem(VaultError.locked) == .keychain)
    #expect(startupProblem(VaultError.full) == .storageFull)
  }

  @Test func aFullDiskIsSaidAsSuch() {
    #expect(startupProblem(CocoaError(.fileWriteOutOfSpace)) == .storageFull)
    #expect(startupProblem(POSIXError(.ENOSPC)) == .storageFull)
  }

  @Test func anythingElseIsNotGuessed() {
    #expect(startupProblem(CocoaError(.fileReadCorruptFile)) == .other)
    #expect(startupProblem(CancellationError()) == .other)
  }
}
