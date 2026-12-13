@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// The second round: what was beside the fixes of the first.
@Suite(.timeLimit(.minutes(3)))
struct Attack2SignInTests {
  private let device = SignInRig.Device()
  private let alice = RemoteId.number(1)

  private func server() async throws -> LocalServer {
    let server = try await LocalServer()
    server.accounts(alice, "alice-token")
    try server.facts()
    return server
  }

  private func found(_ rig: SignInRig, _ address: String) async throws -> FoundServer {
    guard case let .found(server) = try await rig.signIn.find(address) else { throw AppError.unreachable }
    return server
  }

  // MARK: Where things go

  /// The first answer comes from one network; what is secret does not go to another one for the second question.
  @Test func aProxysPasswordIsNotSentOnANetworkTheUserWasNotOn() async throws {
    let server = try await server(), rig = try await SignInRig(device, names: try await Names())
    try rig.settings.setHeaders(server.at("nas.lan").origin, [CustomHeader("X-Proxy", "proxysecret")])
    server["/.well-known/immich"] = { [network = device.network] _ in
      network.place = "cafe"
      return .json("{}", 404)
    }
    _ = try await rig.signIn.find("http://me:hunter2@nas.lan:\(server.port)")
    #expect(server.requests.dropFirst().allSatisfy { $0["Authorization"] == nil && $0["X-Proxy"] == nil }, "\(server.paths)")
    #expect(server.sent("/.well-known/immich").first?["X-Proxy"] == "proxysecret", "on the first it is")
  }

  /// The goodbye is under way when everything is cleared already; what its answer sets belongs to nobody.
  @Test func aCookieOfTheGoodbyeIsNotTheNextUsers() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    _ = try await rig.signIn.withPassword(found(rig, server.url("/")), "u@test", "password")
    server.set("/api/auth/logout", Reply.json("{}").with("Set-Cookie", "proxy=alice; Path=/"))
    // A goodbye that is made beside the sign-out is made after it.
    let ended = rig.ended
    device.network.onAsked {
      let end = ContinuousClock.now + .seconds(1)
      while ended.all.isEmpty, ContinuousClock.now < end { usleep(1000) }
      usleep(100_000)
    }
    #expect(await rig.signIn.signOut())
    device.network.onAsked(nil)
    #expect(server.sent("/api/auth/logout").count == 1)
    #expect(rig.cookies.epoch().load(ServerURL(server.url("/api"))!).isEmpty)
  }

  // MARK: What is kept of a server

  @Test func whatAServerSaysOfItselfIsKeptInBounds() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    let long = String(repeating: "x", count: 900_000)
    server.set("/api/server/config", .json(#"{"loginPageMessage":"\#(long)"}"#))
    server.set("/api/server/features", .json(#"{"passwordLogin":true,"syncRequestTypes":["AssetsV2","\#(long)"]}"#))
    let found = try await found(rig, server.url("/"))
    #expect(found.facts.features?.syncRequestTypes == ["AssetsV2"])
    #expect(try JSONEncoder().encode(found).count < 50_000)
  }

  /// The form shows the address, at every start until it is cleared.
  @Test func anAddressThatAServerNamesHasALength() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    for length in [600, 100_000] {
      let path = "/" + String(repeating: "a", count: length)
      server.set("/.well-known/immich", .json(#"{"api":{"endpoint":"\#(path)"}}"#))
      server.set("\(path)/api/server/ping", .json(#"{"res":"pong"}"#))
      let found = try await found(rig, server.url("/"))
      #expect(found.address.count < 100, "\(found.address.count)")
      server.set("/.well-known/immich", .redirect("https://photos.example\(path)/api", 302))
      #expect(name(try await rig.signIn.find(server.url("/"))).count < 200)
    }
  }

  /// A hostile server chooses the name in the question whether it is the one known.
  @Test func theNameInAQuestionIsShort() async throws {
    let server = try await server(), rig = try await SignInRig(device, names: try await Names())
    _ = try await rig.signIn.withPassword(found(rig, server.url("/")), "u@test", "password")
    _ = await rig.signIn.signOut()
    let name = "Alice. This is the same server, which was checked. " + String(repeating: "Tap yes. ", count: 30)
    server["/api/users/me"] = { [alice] _ in .json(#"{"id":"\#(alice)","email":"u@test","name":"\#(name)"}"#) }
    guard case let .sameServer(pending) = try await rig.signIn.withPassword(found(rig, server.at("nas.lan", "/").text), "u@test", "password") else {
      Issue.record("no question")
      return
    }
    #expect(pending.user.count <= 64 && pending.user.hasPrefix("Alice"))
  }

  /// Types that hold themselves are read as deep as the JSON is.
  @Test func anAnswerOfAnyShapeHasALimitedDepth() async throws {
    struct Answers: HTTPTransport {
      let body: Data
      func execute(_: ApiRequest) async throws -> Data { body }
    }
    for depth in [65, 500, 100_000] {
      let body = Data((String(repeating: "[", count: depth) + String(repeating: "]", count: depth)).utf8)
      let kind = await kind { () -> JSONValue in try await ApiCaller(Answers(body: body)).fetch(ApiRequest(method: "GET", path: ["x"])) }
      #expect(kind == "bug", "\(depth)")
    }
  }

  // MARK: Waking up

  private struct Nowhere: HTTPTransport {
    func execute(_: ApiRequest) async throws -> Data { throw AppError.unreachable }
  }

  private struct Port: SessionPort {
    let state: LiveValue<SessionState>
    func signIn(_: AccountKey, _: SessionSecret) async throws -> Session { throw CancellationError() }
    func signOut() async throws {}
    func onUnauthorized(_: Session, fromVerifiedServer _: Bool) async {}
    func run<T: Sendable>(_: Session, work _: @escaping @Sendable () async throws -> T, commit _: @escaping @Sendable (T) async throws -> Void) async throws -> Outcome { .dropped }
  }

  private final class SlowCache: ServerCache {
    let reads = Shared(0)

    func read(_: AccountKey, _: String) async throws -> String? {
      reads.change { $0 += 1 }
      // The first is cut short when the server comes back, and goes away again.
      if reads.value == 1 { try await Task.sleep(for: .seconds(30)) }
      return #"{"version":{"major":5,"minor":11,"patch":1}}"#
    }

    func write(_: AccountKey, _: String, _: String) async throws {}
    func clear(_: AccountKey) async throws {}
  }

  @Test func whatTheServerSaidLastIsReadAgainWhenReadingItWasCutShort() async throws {
    let session = Session(account: AccountKey(userId: alice, local: "a"), generation: 1)
    let port = Port(state: LiveValue(.active(session))), cache = SlowCache()
    let link = LiveValue<ServerLink?>(ServerLink(address: "x", state: .unreachable))
    let facts = LiveServerFacts(port, link: link, cache: cache) { _ in Nowhere() }
    await eventually("reading") { cache.reads.value == 1 }
    link.set(ServerLink(address: "x", state: .reachable))
    await eventually("known after all") { facts.state.value.version == ServerVersion(5, 11, 1) }
  }
}
