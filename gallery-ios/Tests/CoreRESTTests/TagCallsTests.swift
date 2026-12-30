@testable import CoreREST
import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Testing

/// The Tags page's calls on this server, an older one and stock Immich, and what stays on the phone of their answers.
struct TagCallsTests {
  typealias Server = PeopleCallsTests.Server
  static let a = "11111111-1111-1111-1111-111111111111", b = "22222222-2222-2222-2222-222222222222"
  static let p = "33333333-3333-3333-3333-333333333333", q = "44444444-4444-4444-4444-444444444444"
  static let session = Session(account: AccountKey(userId: .number(1), local: "anna"), generation: 1)

  private final class Cache: ServerCache {
    let kept = Shared<[String: String]>([:])
    func read(_ account: AccountKey, _ key: String) async throws -> String? { kept.value["\(account.local) \(key)"] }
    func write(_ account: AccountKey, _ key: String, _ value: String) async throws { kept.change { $0["\(account.local) \(key)"] = value } }
    func clear(_: AccountKey) async throws {}
  }

  private struct Sessions: SessionPort {
    let state = LiveValue(SessionState.active(TagCallsTests.session))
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

  private func calls(
    _ server: some HTTPTransport, _ cache: Cache = Cache(), _ sessions: Sessions = Sessions(), isGallery: Bool? = true
  ) -> TagCalls { TagCalls(ApiCaller(server), cache, sessions, Self.session, isGallery: { isGallery }) }

  private struct Refusing: HTTPTransport {
    let error: AppError
    func execute(_: ApiRequest) async throws -> Data { throw error }
  }

  @Test func theListComesInOneCallAndStaysOnThePhone() async throws {
    let server = Server { _ in
      #"[{"value":"Trips","tagIds":["\#(Self.a)","\#(Self.b)"],"assetCount":3,"coverAssetId":"\#(Self.p)"},{"value":"Trips/Ski","tagIds":["\#(Self.b)"],"assetCount":0},7]"#
    }
    let cache = Cache(), list = try await calls(server, cache).read()
    #expect(list["Trips"] == TagEntry("Trips", ids: [RemoteId(Self.a)!, RemoteId(Self.b)!], count: 3, cover: RemoteId(Self.p)))
    #expect(list["Trips/Ski"]?.count == 0 && server.requests.map(\.path) == [["tags", "overview"]])
    #expect(await calls(Refusing(error: .offline), cache).kept() == list)
    await #expect(throws: AppError.self) { try await calls(Refusing(error: .offline), cache).read() }
  }

  /// `overview` is no tag's id there: the names, each once however many people have it, without counts and covers.
  @Test func aServerWithoutTheCallListsTheNames() async throws {
    let server = Server { r in
      r.path == ["tags"] ? #"[{"id":"\#(Self.a)","value":"Trips"},{"id":"\#(Self.b)","value":"Trips"}]"# : nil
    }
    let list = try await calls(server).read()
    #expect(list.all == [TagEntry("Trips", ids: [RemoteId(Self.a)!, RemoteId(Self.b)!])])
  }

  @Test func aTagsPhotosAreAskedAsTheWebAsksThemByYearAndKept() async throws {
    let server = Server { r in
      if r.path == ["timeline", "buckets"] { return #"[{"timeBucket":"2024-01-01","count":1},{"timeBucket":"2020-01-01","count":2}]"# }
      return PeopleCallsTests.value(r, "timeBucket") == ["2024-01-01"] ? #"{"id":["\#(Self.p)"]}"# : #"{"id":["\#(Self.q)","\#(Self.p)"]}"#
    }
    let cache = Cache(), ids = [RemoteId(Self.a)!, RemoteId(Self.b)!]
    let photos = try await calls(server, cache).photos("Trips", ids: ids)
    #expect(photos == [RemoteId(Self.p)!, RemoteId(Self.q)!])
    #expect(server.requests.count == 3)
    for r in server.requests {
      #expect(PeopleCallsTests.value(r, "tagIds") == [Self.a, Self.b] && PeopleCallsTests.value(r, "withSharedSpaces") == ["true"])
      #expect(PeopleCallsTests.value(r, "visibility") == nil && PeopleCallsTests.value(r, "bucketSize") == ["year"])
    }
    #expect(await calls(Refusing(error: .offline), cache).keptPhotos("Trips") == photos)
    #expect(await calls(Refusing(error: .offline), cache).keptPhotos("Trips/Ski") == nil)
  }

  @Test func anOlderServerThatWantsAVisibilityGetsOne() async throws {
    struct Older: HTTPTransport {
      func execute(_ r: ApiRequest) async throws -> Data {
        guard PeopleCallsTests.value(r, "visibility") == ["timeline"] else { throw AppError.validation("withSharedSpaces is only supported…") }
        return Data((r.path.last == "buckets" ? #"[{"timeBucket":"2024-01-01","count":1}]"# : #"{"id":["\#(TagCallsTests.p)"]}"#).utf8)
      }
    }
    #expect(try await calls(Older()).photos("Trips", ids: [RemoteId(Self.a)!]) == [RemoteId(Self.p)!])
  }

  /// It ignores `tagIds`, and would answer with the whole library.
  @Test func stockImmichIsAskedForOneTagAtATimeAndAnUnknownServerNotAtAll() async throws {
    let server = Server { r in r.path.last == "buckets" ? #"[{"timeBucket":"2024-01-01","count":1}]"# : #"{"id":["\#(Self.p)"]}"# }
    #expect(try await calls(server, isGallery: false).photos("Trips", ids: [RemoteId(Self.a)!, RemoteId(Self.b)!]) == [RemoteId(Self.p)!])
    #expect(server.requests.count == 4)
    for r in server.requests {
      #expect(PeopleCallsTests.value(r, "tagId")?.count == 1 && PeopleCallsTests.value(r, "tagIds") == nil)
      #expect(PeopleCallsTests.value(r, "withSharedSpaces") == nil)
    }
    let unknown = Server { _ in "[]" }
    await #expect(throws: AppError.self) { try await calls(unknown, isGallery: nil).photos("Trips", ids: [RemoteId(Self.a)!]) }
    #expect(unknown.requests.isEmpty)
  }

  @Test func nothingIsKeptOnceTheSessionIsOver() async throws {
    let cache = Cache(), sessions = Sessions()
    sessions.state.set(.signedOut)
    _ = try await calls(Server { _ in "[]" }, cache, sessions).read()
    #expect(cache.kept.value.isEmpty)
  }
}
