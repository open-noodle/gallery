@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization
import Testing

/// What a server, or a machine that answers instead of it, could do with its answers.
@Suite(.timeLimit(.minutes(4)))
struct AttackServerTests {
  private let folder = Folder()
  private func wire() -> Wire { Wire(ClientIdentity(version: "1", deviceModel: "m"), FileLog(folder: folder.url, redactor: Redactor()), nil, FakeNetwork(), anchors: .init()) { _ in } }

  // MARK: Size

  @Test func anAnswerThatNeverEndsIsCutOff() async throws {
    let sent = Shared(0)
    let server = try await RawServer(RawServer.endless(sent))
    let wire = wire(), url = server.endpoint
    await #expect(throws: ServerUnavailable.self) { try await wire.send(Outgoing(url: url, limit: 4_000_000)) }
    await eventually("the connection ended") { !server.ended.all.isEmpty }
    #expect(sent.value < 60_000_000)
  }

  @Test func aSmallQuestionTakesNoLargeAnswer() async throws {
    let sent = Shared(0)
    let server = try await RawServer(RawServer.endless(sent))
    let typed = try #require(ServerAddress.parse(server.endpoint.text))
    let found = try await Discovery(wire(), localNetworkDenied: { _ in false }, headers: { _ in [] }).resolve(typed)
    #expect("\(found)" == "unreachable" && sent.value < 60_000_000)
    sent.value = 0
    let sign = SignInTransport(wire(), FakeNetwork(), server.endpoint, headers: [], token: nil, cookies: nil, guardian: .none)
    #expect(await kind { try await sign.execute(ApiRequest(method: "GET", path: ["server", "config"])) } == "unreachable")
    #expect(sent.value < 60_000_000)
  }

  @Test func aDecompressionBombIsCutOff() async throws {
    let packed = try bomb(40_000_000)
    let server = try await RawServer { connection, _ in
      let head = "HTTP/1.1 200 X\r\nContent-Type: application/json\r\nContent-Encoding: gzip\r\nContent-Length: \(packed.count)\r\n\r\n"
      _ = await connection.write(Data(head.utf8) + packed)
      _ = await connection.read()
    }
    let wire = wire(), url = server.endpoint
    await #expect(throws: ServerUnavailable.self) { try await wire.send(Outgoing(url: url, limit: 8_000_000)) }
    #expect(try await wire.send(Outgoing(url: url, limit: 80_000_000)).body.count == 40_000_000)
  }

  @Test func everyAnswerOfASessionHasALimit() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    let packed = try bomb(Outgoing.media + 10_000_000)
    let reply = Reply(headers: [("Content-Type", "application/json"), ("Content-Encoding", "gzip")], body: packed)
    rig.server.set("/api/x", reply)
    #expect(await rig.get(of: session) == "unreachable")
    _ = await rig.connection.check()
    #expect(await kind { try await rig.connection.media(session, ["x"]) } == "unreachable")
    _ = await rig.connection.check()
    rig.server.set("/api/users/me", reply)
    rig.server.set("/api/x", .json("{}", 401))
    _ = await rig.get(of: session)
    await eventually("asked") { !rig.server.sent("/api/users/me").isEmpty }
    await aMoment()
    #expect(rig.sessions.state.value == .active(session))
  }

  @Test(arguments: [
    String(repeating: "[", count: 200_000), String(repeating: #"{"a":"#, count: 100_000), "", "null", "true", "\"id\"", "[]", "{", "\u{FEFF}{}",
    "{\"id\":null}", #"{"id":1e400}"#, #"{"id":["x"]}"#, "\u{0}", #"{"res":{"res":"pong"}}"#, #"{"message":{"a":1},"id":{}}"#, "\u{FFFD}\u{FFFE}",
  ])
  func jsonOfAnyOtherFormIsNoAnswer(_ body: String) async throws {
    for code in [200, 401, 404] {
      let rig = try await ConnectionRig()
      let session = try await rig.signIn(on: nil)
      rig.server.set("/api/users/me", .json(body, code))
      _ = await rig.get(of: session)
      _ = await rig.connection.check()
      #expect(!rig.server.paths.contains("/api/x") && rig.sessions.state.value == .active(session))
      rig.server.set("/api/server/ping", .json(body, code))
      rig.server.set("/.well-known/immich", .json(body, code))
      let found = try await Discovery(rig.wire, headers: { _ in [] }).resolve(ServerAddress.parse(rig.server.base)!)
      #expect("\(found)" == "notAServer")
    }
  }

  // MARK: Headers made of what a server or the user says

  @Test(arguments: [
    "a\r\nX-Injected: 1", "a\nX-Injected: 1", "a\r\n\r\nGET /evil HTTP/1.1\r\nHost: x\r\n\r\n", "a; immich_is_authenticated=x", "a\u{0}b",
    "a\u{85}X-Injected: 1", "\u{E4}", "a b", "a\"b", "a,b",
  ])
  func aTokenMakesNoHeaderButItsOwn(_ token: String) async throws {
    let server = try await LocalServer()
    let base = server.endpoint, wire = wire()
    _ = try? await wire.send(Outgoing(url: base.appending(["x"]), scope: RequestScope(server: base, token: token), deadline: 5))
    for request in server.requests {
      #expect(request["X-Injected"] == nil && request.path == "/api/x")
      #expect(request.cookie.filter { $0 == ";" }.count <= 2, "\(request.cookie)")
    }
    #expect(server.requests.count <= 1)
  }

  @Test(arguments: ["Host", "Content-Length", "Transfer-Encoding", "Connection", "Expect", "Upgrade", "TE", "Trailer"])
  func aHeaderOfTheUsersDoesNotSplitARequest(_ name: String) async throws {
    let server = try await LocalServer()
    server.set("/api/x", .json("{}"))
    let base = server.endpoint, wire = wire()
    for value in ["chunked", "3", "close", "evil.test"] {
      let scope = RequestScope(server: base, headers: [CustomHeader(name, value)], token: "t")
      let body = Data("0\r\n\r\nGET /evil HTTP/1.1\r\n\r\n".utf8)
      _ = try? await wire.send(Outgoing(url: base.appending(["x"]), method: "POST", body: body, scope: scope, deadline: 3))
    }
    #expect(!server.paths.contains("/evil"), "\(server.paths)")
  }

  // MARK: Cookies

  @Test func aPagesCookieIsNotKept() async throws {
    let jar = ProxyCookies(MemoryVault())
    let rig = try await ConnectionRig(cookies: jar)
    let session = try await rig.signIn()
    rig.server.set("/api/x", Reply.page().with("Set-Cookie", "portal=1; Path=/"))
    _ = await rig.get(of: session)
    #expect(jar.epoch().load(ServerURL(rig.server.base)!).isEmpty)
  }

  @Test(arguments: [
    #"a="x; immich_access_token=evil"; Path=/"#, "a=x\u{0}; Path=/", "Immich_Access_Token=evil; Path=/", " immich_access_token=evil; Path=/",
    "a=b, immich_access_token=evil; Path=/", "immich_access_token\t=evil; Path=/", "=immich_access_token=evil; Path=/",
    "a=x\"; immich_access_token=evil", "%69mmich_access_token=evil; Path=/", "a=b; Path=/; immich_access_token=evil",
  ])
  func aCookieIsNotTakenForTheToken(_ set: String) async throws {
    let rig = try await ConnectionRig(cookies: ProxyCookies(MemoryVault()))
    let session = try await rig.signIn()
    rig.server.set("/api/x", Reply.json("{}").with("Set-Cookie", set))
    _ = await rig.get(of: session)
    _ = await rig.get(of: session)
    let cookie = try #require(rig.server.requests.last?.cookie)
    let pairs = cookie.split(separator: ";").map { $0.trimmingCharacters(in: .whitespaces) }
    #expect(pairs.filter { $0.contains("immich_access_token") && $0 != "immich_access_token=a-token" && !$0.hasPrefix("%") }.isEmpty, "\(cookie)")
    #expect(pairs.filter { $0 == "immich_access_token=a-token" }.count == 1)
  }

  @Test func cookiesDoNotGrowWithoutEnd() async throws {
    let vault = MemoryVault()
    let rig = try await ConnectionRig(cookies: ProxyCookies(vault))
    let session = try await rig.signIn()
    rig.server["/api/x"] = { _ in .json("{}").with("Set-Cookie", "c\(UUID().uuidString)=\(String(repeating: "x", count: 30_000)); Path=/") }
    for _ in 1...6 { _ = await rig.get(of: session) }
    #expect((vault[ProxyCookies.name]?.count ?? 0) < 20_000)
    #expect((rig.server.requests.last?.cookie.count ?? 0) < 20_000)
  }

  // MARK: TLS

  struct Always: ClientIdentities {
    let user: TestIdentity
    func identity(_: String, _: Int) -> SecIdentity? { user.identity }
  }

  @Test func theUsersCertificateIsNotShownToAMachineThatCannotProveItsName() async throws {
    let shown = Events()
    let user = try TestIdentity.make("alice")
    let rig = try await ConnectionRig(certificates: Always(user: user))
    let secure = try await LocalServer(identity: try TestIdentity.make("server", hosts: ["nas.lan"]), requiresClient: true, onClient: { shown.add("shown") })
    let wire = rig.wire, url = secure.at("nas.lan")
    await #expect(throws: ServerUnavailable.self) { try await wire.send(Outgoing(url: url)) }
    await aMoment()
    #expect(secure.requests.isEmpty && shown.all.isEmpty)
    secure.stop()
  }

  @Test(arguments: [tls_protocol_version_t.TLSv10, .TLSv11])
  func anOldTLSIsNotSpoken(_ version: tls_protocol_version_t) async throws {
    let identity = try TestIdentity.make("server", hosts: ["nas.lan"])
    let rig = try await ConnectionRig(anchors: [identity.certificate])
    let secure = try await LocalServer(identity: identity, newestTLS: version)
    let wire = rig.wire, url = secure.at("nas.lan")
    await #expect(throws: ServerUnavailable.self) { try await wire.send(Outgoing(url: url)) }
    #expect(secure.requests.isEmpty)
    secure.stop()
  }

  /// What one answer says about later connections (RFC 6797, RFC 7838) moves no request to another machine.
  @Test func neitherHSTSNorAltSvcSendsARequestElsewhere() async throws {
    let identity = try TestIdentity.make("server", hosts: ["nas.lan"])
    let rig = try await ConnectionRig(anchors: [identity.certificate])
    let secure = try await LocalServer(identity: identity)
    secure.set("/x", Reply.json("{}")
      .with("Strict-Transport-Security", "max-age=1000; includeSubDomains")
      .with("Alt-Svc", "h2=\"evil.test:\(rig.other.port)\", h3=\":\(rig.other.port)\"; ma=1000"))
    let safe = secure.at("nas.lan", "/x")
    for _ in 1...3 { _ = try await rig.wire.send(Outgoing(url: safe, scope: RequestScope(server: safe, token: "t"))) }
    rig.server.set("/x", .json("{}"))
    let plain = rig.server.at("nas.lan", "/x")
    let answer = try await rig.wire.send(Outgoing(url: plain, scope: RequestScope(server: plain, token: "t"), deadline: 5))
    #expect(answer.code == 200 && !answer.isForeign, "one server's word does not cut off its neighbour on another port")
    #expect(rig.other.requests.isEmpty && !rig.names.asked.contains { $0.hasPrefix("evil.test") })
    secure.stop()
  }

  // MARK: Media

  @Test func aChainOfRedirectsDoesNotLeaveHTTPSOnceItIsThere() async throws {
    let identity = try TestIdentity.make("bucket", hosts: ["bucket.test"])
    let rig = try await ConnectionRig(anchors: [identity.certificate])
    let bucket = try await LocalServer(identity: identity)
    let session = try await rig.signIn()
    rig.server.set("/api/photo", .redirect(bucket.at("bucket.test", "/a").text, 302))
    bucket.set("/a", .redirect(rig.other.at("bucket.test", "/b").text, 302))
    rig.other.set("/b", .json("photo"))
    #expect(try await rig.connection.media(session, ["photo"]).code == 302)
    #expect(rig.other.requests.isEmpty && bucket.sent("/a").count == 1)
    bucket.stop()
  }

  @Test func whatAnotherHostAnswersSaysNothingAboutTheServerOrTheSession() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/photo", .redirect(rig.other.at("bucket.test", "/photo").text, 302))
    for (name, reply) in [("busy", Reply.json("{}", 503)), ("page", .page()), ("401", .json(#"{"message":"x"}"#, 401)), ("gone", Reply(hangsUp: true))] {
      rig.other.set("/photo", reply)
      _ = try? await rig.connection.media(session, ["photo"])
      #expect(await rig.get(of: session) == nil, "\(name): the server is there")
      _ = await rig.connection.check()
    }
    await aMoment()
    #expect(rig.server.sent("/api/users/me").isEmpty, "nor is the token doubted")
  }

  @Test func aRedirectThatGoesInCirclesEnds() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/photo", .redirect("/api/photo", 302))
    _ = try await rig.connection.media(session, ["photo"])
    #expect(rig.server.sent("/api/photo").count <= 6)
    #expect(rig.server.sent("/api/photo").dropFirst().allSatisfy { $0.cookie == "" })
  }

  // MARK: The two guards of an origin

  @Test func wireSendsACredentialToItsOwnOriginOnly() async throws {
    let rig = try await ConnectionRig()
    let here = rig.server.at("nas.lan").at("nas.lan", user: "u", password: "p")
    let scope = RequestScope(server: here, headers: [CustomHeader("X-Proxy", "proxysecret")], token: "a-token", cookies: ProxyCookies(MemoryVault()).epoch())
    for there in [rig.other.at("nas.lan", "/x"), rig.server.at("evil.test", "/x"), rig.other.at("evil.test", "/x")] {
      _ = try? await rig.wire.send(Outgoing(url: there, method: "POST", body: Data("b".utf8), scope: scope))
      _ = await kind { try await rig.wire.socket(Outgoing(url: there, scope: scope)).open() }
    }
    #expect(rig.secrets(at: rig.server).isEmpty && rig.secrets(at: rig.other).isEmpty)
    #expect(rig.server.requests.count + rig.other.requests.count == 6, "all were sent")
    _ = try await rig.wire.send(Outgoing(url: rig.server.at("nas.lan", "/x"), scope: scope))
    #expect(rig.secrets(at: rig.server) == ["token on /x", "header on /x", "password on /x"], "its own gets them")
  }

  /// Nothing in the app asks it to; `Wire` would drop what is not for where it goes.
  @Test func discoveryHandsNothingOverForAnotherOrigin() async throws {
    let rig = try await ConnectionRig()
    let asked = Events()
    let discovery = Discovery(rig.wire) { server in
      asked.add(server.origin)
      return [CustomHeader("X-Proxy", "proxysecret")]
    }
    let base = rig.server.at("nas.lan").at("nas.lan", user: "u", password: "p")
    for there in [rig.other.at("nas.lan", "/x"), rig.server.at("evil.test", "/x")] { _ = try? await discovery.get(there, base) }
    #expect(asked.all.isEmpty, "not even asked for")
    #expect(rig.secrets(at: rig.server).isEmpty && rig.secrets(at: rig.other).isEmpty)
    _ = try? await discovery.get(rig.server.at("nas.lan", "/x"), base)
    #expect(rig.secrets(at: rig.server) == ["header on /x", "password on /x"])
  }
}
