@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

/// Recent searches kept per account (search spec 6.7): one list for every page, never written for a session that is over, and
/// what cannot be read is none.
struct KeptSearchRecentsTests {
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
  static let ben = Session(account: AccountKey(userId: .number(2), local: "ben"), generation: 2)

  static var dogs: SearchRecents {
    var recents = SearchRecents(), state = SearchState()
    state.submit("dogs")
    recents.record(state)
    recents.opened(.album(.number(5)))
    return recents
  }

  @Test func theyComeBackAsTheyWereKept() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    let kept = KeptSearchRecents(cache, Sessions(state: state), Self.anna)
    #expect(await kept.read() == SearchRecents())
    await kept.keep(Self.dogs)
    #expect(await kept.read() == Self.dogs)
  }

  @Test func anotherAccountReadsNoneOfThem() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    await KeptSearchRecents(cache, Sessions(state: state), Self.anna).keep(Self.dogs)
    state.set(.active(Self.ben))
    #expect(await KeptSearchRecents(cache, Sessions(state: state), Self.ben).read() == SearchRecents())
  }

  @Test func nothingIsKeptOnceTheSessionIsOver() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    let kept = KeptSearchRecents(cache, Sessions(state: state), Self.anna)
    state.set(.signedOut)
    await kept.keep(Self.dogs)
    #expect(cache.kept.value.isEmpty)
  }

  @Test func brokenOrTooDeepReadsAsNone() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    let kept = KeptSearchRecents(cache, Sessions(state: state), Self.anna)
    cache.kept.value = ["anna search/recents": "{\"searches\":["]
    #expect(await kept.read() == SearchRecents())
    cache.kept.value = ["anna search/recents": String(repeating: "[", count: 10_000)]
    #expect(await kept.read() == SearchRecents())
  }
}
