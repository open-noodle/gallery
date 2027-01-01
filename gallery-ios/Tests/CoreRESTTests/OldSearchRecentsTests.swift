@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

/// The recent searches earlier versions kept: erased for the account signed in, and never written for a session that is over.
struct OldSearchRecentsTests {
  private final class Cache: ServerCache {
    let kept = Shared<[String: String]>([:])
    func read(_ account: AccountKey, _ key: String) async throws -> String? { kept.value["\(account.local) \(key)"] }
    func write(_ account: AccountKey, _ key: String, _ value: String) async throws { kept.change { $0["\(account.local) \(key)"] = value } }
    func clear(_ account: AccountKey) async throws { kept.change { $0 = $0.filter { !$0.key.hasPrefix("\(account.local) ") } } }
  }

  private struct Sessions: SessionPort {
    let state: LiveValue<SessionState>
    func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
    func signOut() async throws {}
    func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
    func run<T: Sendable>(
      _ session: Session, work: @escaping @Sendable () async throws -> T, commit: @escaping @Sendable (T) async throws -> Void
    ) async throws -> Outcome {
      let done = try await work()
      guard state.value == .active(session) else { return .dropped }
      try await commit(done)
      return .committed
    }
  }

  static let anna = Session(account: AccountKey(userId: .number(1), local: "anna"), generation: 1)

  static let old = "{\"searches\":[{\"filters\":{},\"query\":{}}]}"

  @Test func whatWasKeptIsErasedForTheAccountSignedInOnly() async throws {
    let cache = Cache(), sessions = Sessions(state: LiveValue(.active(Self.anna)))
    cache.kept.value = ["anna search/recents": Self.old, "anna people": "kept", "ben search/recents": Self.old]
    try await OldSearchRecents.erase(cache, sessions, Self.anna)
    #expect(cache.kept.value == ["anna search/recents": "", "anna people": "kept", "ben search/recents": Self.old])
  }

  @Test func nothingIsWrittenWhereNothingWasKept() async throws {
    let cache = Cache(), sessions = Sessions(state: LiveValue(.active(Self.anna)))
    try await OldSearchRecents.erase(cache, sessions, Self.anna)
    #expect(cache.kept.value.isEmpty)
  }

  @Test func nothingIsWrittenOnceTheSessionIsOver() async throws {
    let cache = Cache(), sessions = Sessions(state: LiveValue(.signedOut))
    cache.kept.value = ["anna search/recents": Self.old]
    try await OldSearchRecents.erase(cache, sessions, Self.anna)
    #expect(cache.kept.value == ["anna search/recents": Self.old])
  }
}
