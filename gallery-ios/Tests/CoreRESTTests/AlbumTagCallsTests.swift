import CoreAPI
import CoreHTTP
import CoreModel
import Foundation
import Testing
@testable import CoreREST

/// What tagging albums sends, how the answers are read, and what is kept for while the server does not answer.
struct AlbumTagCallsTests {
  private final class Cache: ServerCache {
    let kept = Shared<[String: String]>([:])
    func read(_ account: AccountKey, _ key: String) async throws -> String? { kept.value["\(account.local) \(key)"] }
    func write(_ account: AccountKey, _ key: String, _ value: String) async throws { kept.change { $0["\(account.local) \(key)"] = value } }
    func clear(_: AccountKey) async throws {}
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

  private struct Refusing: HTTPTransport {
    let error: AppError
    func execute(_: ApiRequest) async throws -> Data { throw error }
  }

  static let me = RemoteId.number(1), album = RemoteId.number(20)
  static let trips = PhotoTag(id: .number(10), value: "Trips"), new = PhotoTag(id: .number(11), value: "New")
  static let session = Session(account: AccountKey(userId: me, local: "me"), generation: 1)
  private let cache = Cache()

  private func calls(_ server: any HTTPTransport, on: Bool = true) -> AlbumTagCalls {
    AlbumTagCalls(ApiCaller(server), cache, Sessions(state: LiveValue(.active(Self.session))), Self.session, isOn: { on })
  }

  private static func answer(_ r: ApiRequest) -> String? {
    switch (r.method, r.path) {
    case ("GET", ["tags"]):
      #"[{"id":"\#(trips.id)","value":"Trips","ownerId":"\#(me)"},{"id":"\#(RemoteId.number(12))","value":"Ben's","ownerId":"\#(RemoteId.number(2))"}]"#
    case ("GET", ["tags", "albums"]): #"[{"tagId":"\#(trips.id)","albumIds":["\#(album)"]}]"#
    case ("PUT", ["tags"]): #"[{"id":"\#(new.id)","value":"New"}]"#
    default: "{}"
    }
  }

  @Test func theUsersTagsComeWithTheirAlbumsAndAreKept() async throws {
    let now = try await calls(PeopleCallsTests.Server(Self.answer)).read()
    #expect(now == AlbumTags([Self.trips], [Self.trips.id: [Self.album]]), "and nobody else's")
    #expect(await calls(Refusing(error: .unreachable)).kept() == now)
    await #expect(throws: AppError.self) { try await calls(Refusing(error: .unreachable)).read() }
    #expect(await calls(Refusing(error: .unreachable)).kept() == now, "what was known stands")
  }

  @Test func aServerThatKnowsNoTagsOnAlbumsHasNoneToShow() async throws {
    _ = try await calls(PeopleCallsTests.Server(Self.answer)).read()
    #expect(try await calls(PeopleCallsTests.Server { $0.path == ["tags"] ? "[]" : nil }).read() == nil)
    #expect(await calls(Refusing(error: .unreachable)).kept() == nil, "nor later, offline")
  }

  @Test func withTagsTurnedOffNothingIsAsked() async throws {
    let server = PeopleCallsTests.Server(Self.answer)
    #expect(try await calls(server, on: false).read() == nil)
    #expect(server.requests.isEmpty)
  }

  @Test func newTagsAreMadeFirstAndOnlyWhatThereIsIsSent() async throws {
    let server = PeopleCallsTests.Server(Self.answer)
    let next = try await calls(server).change(AlbumTags([Self.trips]), Self.album, add: [Self.trips], new: [], remove: [])
    #expect(next.on(Self.album) == [Self.trips])
    #expect(server.requests.map { "\($0.method) \($0.path.joined(separator: "/"))" } == ["PUT tags/albums"])
    _ = try await calls(server).change(next, Self.album, add: [], new: ["New"], remove: [Self.trips.id])
    #expect(server.requests.dropFirst().prefix(3).map { "\($0.method) \($0.path.joined(separator: "/"))" } == ["PUT tags", "PUT tags/albums", "DELETE tags/albums"])
    let sent = try JSONDecoder().decode([String: [String]].self, from: #require(server.requests[2].body))
    #expect(sent == ["albumIds": ["\(Self.album)"], "tagIds": ["\(Self.new.id)"]])
  }
}
