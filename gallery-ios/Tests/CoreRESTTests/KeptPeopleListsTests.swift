@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

/// The last people lists on the device (owner, 2026-12-03): per account, space and filter, and never written for a session that
/// is over.
struct KeptPeopleListsTests {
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
  static let space = RemoteId.number(9)
  static let people = [
    Person(PersonRef(.number(3), space: space), name: "Ann", birthDate: BirthDay(year: 1990, month: 4, day: 21), updatedAt: "u1",
      photos: 12, isFavorite: true),
    Person(PersonRef(.number(4), space: space), name: "", isPet: true),
  ]

  @Test func aListComesBackAsItWasKeptForItsSpaceAndFilterOnly() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    let kept = KeptPeopleLists(cache, Sessions(state: state), Self.anna)
    await kept.keep(KeptPeopleList(Self.people, readAt: 77), Self.space, .all)
    #expect(await kept.list(Self.space, .all) == KeptPeopleList(Self.people, readAt: 77))
    #expect(await kept.list(Self.space, .pets) == nil)
    #expect(await kept.list(nil, .all) == nil, "everybody is another list")
    #expect(await kept.list(.number(10), .all) == nil, "another space is another list")
  }

  @Test func anotherAccountReadsNoneOfIt() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    await KeptPeopleLists(cache, Sessions(state: state), Self.anna).keep(KeptPeopleList(Self.people, readAt: 1), nil, .all)
    state.set(.active(Self.ben))
    #expect(await KeptPeopleLists(cache, Sessions(state: state), Self.ben).list(nil, .all) == nil)
  }

  @Test func nothingIsKeptOnceTheSessionIsOver() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    let kept = KeptPeopleLists(cache, Sessions(state: state), Self.anna)
    state.set(.signedOut)
    await kept.keep(KeptPeopleList(Self.people, readAt: 1), nil, .all)
    #expect(cache.kept.value.isEmpty, "an answer that came after the sign-out")
  }

  @Test func aForgottenOrBrokenListReadsAsNone() async {
    let cache = Cache(), state = LiveValue(SessionState.active(Self.anna))
    let kept = KeptPeopleLists(cache, Sessions(state: state), Self.anna)
    await kept.keep(KeptPeopleList(Self.people, readAt: 1), Self.space, .people)
    await kept.forget(Self.space, .people)
    #expect(await kept.list(Self.space, .people) == nil)
    cache.kept.value = ["anna people/everybody/all": "{\"people\":[{\"ref\":"]
    #expect(await kept.list(nil, .all) == nil)
    cache.kept.value = ["anna people/everybody/all": String(repeating: "[", count: 10_000)]
    #expect(await kept.list(nil, .all) == nil, "too deep to be read at all")
  }
}
