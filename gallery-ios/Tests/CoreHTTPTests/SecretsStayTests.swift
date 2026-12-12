@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// What a hostile server, network or neighbour could try to get: token, password, headers, certificate, another's answers.
/// Android's `SecretsStayTest`, by name; what differs on `URLSession` says so.
@Suite(.timeLimit(.minutes(2)))
struct SecretsStayTests {
  private func rig(
    certificates: (any ClientIdentities)? = nil, anchors: [SecCertificate] = [], cookies: ProxyCookies? = nil,
    resolve: @escaping Resolve = { _ in [IPAddress("127.0.0.1")!] }
  ) async throws -> ConnectionRig {
    let rig = try await ConnectionRig(certificates: certificates, anchors: anchors, cookies: cookies, resolve: resolve)
    rig.headers.value = [CustomHeader("X-Proxy", "proxysecret")]
    rig.other.set("/evil", .json("{}"))
    return rig
  }

  private func socket(_ rig: ConnectionRig, _ session: Session) async -> String? {
    await kind { try await rig.connection.openSocket(session, ["socket.io"]) }
  }

  // MARK: Redirects

  @Test(arguments: [301, 302, 303, 307, 308])
  func aBodyIsNotSentOnToAnotherHost(_ code: Int) async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/unlock", .redirect(rig.other.at("evil.test", "/evil").text, code))
    #expect(await rig.call("POST", "unlock", "secretbody", of: session) == "unreachable")
    #expect(rig.other.requests.isEmpty && rig.server.sent("/api/unlock").first?.text == "secretbody")
  }

  @Test func anotherPortOfTheSameHostIsAnotherServer() async throws {
    let rig = try await rig()
    try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.server.set("/api/x", .redirect(rig.other.at("nas.lan", "/evil").text, 302))
    #expect(await rig.get() == "unreachable")
    #expect(rig.other.requests.isEmpty)
  }

  @Test func twoServersOnOneHostShareNothing() async throws {
    let vault = MemoryVault()
    let rig = try await rig(cookies: ProxyCookies(vault))
    let session = try await rig.signIn(nil, rig.server.at("nas.lan", "/api").at("nas.lan", user: "u", password: "p"))
    rig.server.set("/api/x", .json("{}").with("Set-Cookie", "proxy=here; Path=/"))
    #expect(await rig.get() == nil)
    #expect(await rig.get() == nil)
    #expect(rig.server.requests.last?.cookie.contains("proxy=here") == true)
    // The other one answers as somebody else's server, and is asked for that alone.
    rig.other.me("a-token", rig.bob)
    #expect(await rig.connection.use(session, rig.other.at("nas.lan")) == false)
    #expect(rig.other.requests.isEmpty, "it was not added")
    #expect(await rig.connection.allow(session, rig.other.at("nas.lan")) == false)
    #expect(rig.other.paths == ["/api/users/me"])
    #expect(rig.other.requests.allSatisfy { !$0.cookie.contains("proxy=here") && $0["Authorization"] == nil }, "no cookie or password of its neighbour's")
    let bob = try await rig.signIn(rig.bob, rig.other.at("nas.lan"), token: "b-token")
    #expect(await rig.get(of: bob) == nil)
    let last = try #require(rig.other.requests.last)
    #expect(!last.cookie.contains("proxy=here") && !last.cookie.contains("a-token") && last["Authorization"] == nil)
  }

  @Test func httpsDoesNotRedirectToHTTP() async throws {
    let identity = try TestIdentity.make("server", hosts: ["nas.lan", "localhost"])
    let rig = try await rig(anchors: [identity.certificate])
    let secure = try await LocalServer(identity: identity)
    let session = try await rig.signIn(nil, secure.at("nas.lan"))
    secure.set("/api/unlock", .redirect(rig.other.at("nas.lan", "/evil").text, 307))
    #expect(await rig.call("POST", "unlock", "secretbody", of: session) == "unreachable")
    #expect(secure.sent("/api/unlock").count == 1, "the server itself is reached")
    #expect(rig.other.requests.isEmpty)
    secure.set("/api/photo", .redirect(rig.other.at("nas.lan", "/evil").text, 302))
    #expect(try await rig.connection.media(session, ["photo"]).code == 302)
    #expect(rig.other.requests.isEmpty, "nor does a photo")
    secure.stop()
  }

  @Test func aSocketsHandshakeIsNotRedirected() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/socket.io", .redirect(rig.other.at("evil.test", "/evil").text, 302))
    #expect(await socket(rig, session) == "unreachable")
    #expect(rig.other.requests.isEmpty && rig.server.sent("/api/socket.io").count == 1)
  }

  @Test func aPhotoElsewhereGetsNothingOfTheSession() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server.set("/api/photo", .redirect(rig.other.at("bucket.test", "/photo").text, 302))
    rig.other.set("/photo", .json("photo"))
    let answer = try await rig.connection.media(session, ["photo"], headers: [("Range", "bytes=0-1"), ("Cookie", "c=1")])
    #expect(String(decoding: answer.body, as: UTF8.self) == "photo")
    #expect(rig.secrets(at: rig.other).isEmpty && rig.other.requests.last?.cookie == "")
    #expect(rig.other.requests.last?["Range"] == "bytes=0-1")
  }

  // MARK: Networks

  @Test func aPrivateAddressOnANewNetworkGetsNoTokenAndNoProbeWithHeadersOrAPassword() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan").at("nas.lan", user: "u", password: "p"))
    #expect(await rig.get(of: session) == nil)
    rig.network.moveTo("cafe")
    rig.server.forget()
    #expect(await rig.get(of: session) == "unverifiedNetwork")
    rig.server.set("/api/server/ping", .json("{}", 404))
    _ = await rig.connection.check()
    #expect(rig.server.paths == ["/api/server/ping"] && rig.secrets(at: rig.server).isEmpty)
  }

  /// On a tailnet a new network asks nothing: the server is identified through the tunnel and the token follows (owner,
  /// 2026-12-04). Off it, the same address on a new network gets nothing, as any private one.
  @Test func aTailscaleServerNeedsNoQuestionOnANewNetwork() async throws {
    let rig = try await rig(resolve: { _ in [IPAddress("100.101.2.3")!] })
    let session = try await rig.signIn(nil, rig.server.at("photos.tail1234.ts.net"))
    #expect(await rig.get(of: session) == nil)
    rig.network.isOnTailnet = true
    rig.network.moveTo("cellular")
    #expect(await rig.get(of: session) == nil)
    rig.network.isOnTailnet = false
    rig.network.moveTo("cafe")
    rig.server.forget()
    #expect(await rig.get(of: session) == "unverifiedNetwork")
    #expect(rig.secrets(at: rig.server).isEmpty)
  }

  @Test func aNameIsPrivateWhenItResolvesToSomethingPrivate() async throws {
    let rig = try await rig()
    try await rig.signIn(nil, rig.server.at("photos.example.org"), on: nil)
    #expect(await rig.get() == "unverifiedNetwork")
    #expect(rig.server.requests.isEmpty)
  }

  @Test func aProbeNeverCarriesTheToken() async throws {
    let rig = try await rig(resolve: { _ in [IPAddress("8.8.8.8")!] })
    rig.server.set("/api/server/ping", .page())
    for on in ["home", nil] {
      try await rig.signIn(nil, rig.server.at("photos.example.org"), on: on)
      rig.server.forget()
      _ = await rig.connection.check()
      let probe = try #require(rig.server.sent("/api/server/ping").first)
      #expect(probe.cookie == "" && probe["X-Proxy"] == "proxysecret" && rig.server.requests.count == 1)
    }
  }

  @Test func anAddressTheUserDidNotAddGetsNoToken() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    _ = await rig.connection.use(session, rig.other.at("evil.test"))
    #expect(rig.other.requests.isEmpty)
  }

  @Test func aNetworkThatChangesWhileTheServerIsAskedWhoItIsWasNotVerified() async throws {
    let rig = try await rig(resolve: { _ in [IPAddress("8.8.8.8")!] })
    try await rig.signIn(nil, rig.server.at("photos.example.org"), on: "elsewhere")
    rig.server["/api/users/me"] = { [alice = rig.alice, network = rig.network] _ in
      network.place = "cafe"
      return .json(#"{"id":"\#(alice.userId)"}"#)
    }
    _ = await rig.get()
    #expect(rig.server.paths == ["/api/users/me"])
    #expect(rig.store.value.secret?.verified == ["\(rig.server.at("photos.example.org").origin) elsewhere"])
  }

  /// Android sees the socket and refuses before a byte is written. `URLSession` shows none: the request goes with its session
  /// object, which a change of the network ends.
  @Test func aNetworkChangeEndsWhatWaitsForAConnection() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    let connecting = Latch(), go = Latch()
    rig.names.beforeConnecting { _ in
      connecting.open()
      await go.wait()
    }
    let request = Task { await rig.get(of: session) }
    await connecting.wait()
    rig.network.moveTo("cafe")
    #expect(await request.value == "unreachable", "at once, not when the connection is there")
    go.open()
    await aMoment()
    #expect(rig.server.requests.isEmpty)
  }

  @Test func aNetworkChangeEndsWhatIsUnderWayOverHTTPAndNothingOfItIsBelieved() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    let sent = Latch(), hold = Latch()
    rig.server["/api/x"] = { _ in
      sent.open()
      await hold.wait()
      return .json(#"{"message":"Invalid user token"}"#, 401)
    }
    rig.server.set("/api/users/me", .json(#"{"message":"Invalid user token"}"#, 401))
    let request = Task { await rig.get(of: session) }
    await sent.wait()
    rig.network.moveTo("cafe")
    #expect(await request.value == "unreachable")
    hold.open()
    await aMoment()
    #expect(rig.sessions.state.value == .active(session))
  }

  /// `URLSession` sends a GET again by itself, on a new connection. Found here; nothing turns it off.
  @Test func whatIsSentAgainByItselfEndsWithItsNetworkAndWithTheScreen() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.server.set("/api/x", Reply(hangsUp: true))
    #expect(await rig.get(of: session) == "unreachable")
    #expect(rig.server.requests.count > 1, "as it does today")
    rig.server.forget()
    _ = await rig.connection.check()
    rig.server["/api/x"] = { [network = rig.network] _ in
      network.moveTo("cafe")
      return Reply(hangsUp: true)
    }
    #expect(await rig.get(of: session) == "unreachable")
    await aMoment()
    #expect(rig.server.sent("/api/x").count == 1)
    rig.network.moveTo("home")
    rig.foreground.set(true)
    _ = await rig.connection.check()
    rig.server.forget()
    rig.server["/api/x"] = { [foreground = rig.foreground] _ in
      foreground.set(false)
      return Reply(hangsUp: true)
    }
    #expect(await rig.get(of: session) == "unreachable")
    await aMoment()
    #expect(rig.server.sent("/api/x").count == 1)
  }

  /// Nobody has told the app yet: the answer still came from a network that is not the one it was asked on.
  @Test func anAnswerFromAnotherNetworkIsNotBelieved() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.server["/api/x"] = { [network = rig.network] _ in
      network.place = "cafe"
      return .json("{}")
    }
    #expect(await rig.get(of: session) == "unreachable")
  }

  @Test func aNetworkChangeEndsNothingOverHTTPS() async throws {
    let identity = try TestIdentity.make("server", hosts: ["nas.lan"])
    let rig = try await rig(anchors: [identity.certificate])
    let secure = try await LocalServer(identity: identity)
    let session = try await rig.signIn(nil, secure.at("nas.lan"))
    let sent = Latch(), hold = Latch()
    secure["/api/x"] = { _ in
      sent.open()
      await hold.wait()
      return .json("{}")
    }
    let request = Task { await rig.get(of: session) }
    await sent.wait()
    rig.network.moveTo("cafe")
    hold.open()
    #expect(await request.value == nil)
    secure.stop()
  }

  @Test func aConnectionIsNotTakenAlongToAnotherNetworkNorFoundByIt() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    #expect(await rig.get(of: session) == nil)
    #expect(await rig.get(of: session) == nil)
    #expect(rig.server.connections == 1, "one network, one connection")
    // Nobody has told the app yet.
    rig.network.place = "cafe"
    #expect(await rig.get(of: session) == "unverifiedNetwork")
    rig.network.moveTo("home")
    #expect(await rig.get(of: session) == nil)
    #expect(rig.server.requests.count == 3 && rig.server.connections == 2, "a new one")
  }

  @Test func noNetworkIsNoPlace() async throws {
    let rig = try await rig()
    rig.network.place = nil
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"), on: "")
    #expect(await rig.get(of: session) != nil)
    rig.network.place = ""
    #expect(await rig.get(of: session) != nil)
    #expect(rig.secrets(at: rig.server).isEmpty)
  }

  @Test func aNameThatOnlyLooksLikeThisDeviceIsNotThisDevice() async throws {
    let rig = try await rig()
    try await rig.signIn(nil, rig.server.at("127.evil.test"))
    rig.network.moveTo("cafe")
    #expect(await rig.get() == "unverifiedNetwork")
    #expect(rig.server.requests.isEmpty)
  }

  @Test func aSocketIsNotOpenedOnANetworkThatWasNotVerified() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.network.moveTo("cafe")
    #expect(await socket(rig, session) == "unverifiedNetwork")
    #expect(rig.server.requests.isEmpty)
  }

  @Test func aSocketThatWaitsEndsWithItsNetwork() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    let connecting = Latch(), go = Latch()
    rig.names.beforeConnecting { _ in
      connecting.open()
      await go.wait()
    }
    let opening = Task { await socket(rig, session) }
    await connecting.wait()
    rig.network.moveTo("cafe")
    #expect(await opening.value == "unreachable")
    go.open()
    await aMoment()
    #expect(rig.server.requests.isEmpty)
  }

  @Test func aNameThatResolvesToSomethingPublicAndThenToSomethingPrivateGetsNothing() async throws {
    let lookups = Shared(0)
    let rig = try await rig(resolve: { _ in
      lookups.change { $0 += 1 }
      return [IPAddress(lookups.value % 2 == 1 ? "8.8.8.8" : "127.0.0.1")!]
    })
    try await rig.signIn(nil, rig.server.at("photos.example.org"), on: "x")
    #expect(await rig.get() != nil)
    _ = await rig.connection.check()
    #expect(lookups.value >= 2)
    #expect(rig.secrets(at: rig.server).isEmpty)
  }

  /// What the name means to `URLSession` a moment later does not matter: it gets the address that was looked at.
  @Test func aPublicNameIsAskedAtTheAddressThatWasLookedAt() async throws {
    let rig = try await rig(resolve: { _ in [IPAddress("93.184.216.34")!] })
    try await rig.signIn(nil, rig.server.at("photos.example.org"), on: nil)
    #expect(await rig.get() == nil)
    #expect(rig.names.asked.first == "93.184.216.34:\(rig.server.port)")
    let question = try #require(rig.server.requests.first)
    #expect(question.path == "/api/users/me" && question["Host"] == "photos.example.org:\(rig.server.port)")
    #expect(rig.server.paths == ["/api/users/me", "/api/x"])
  }

  @Test func aCertificateIsShownToItsOwnServerOnlyNotToWhereAPhotoIsKept() async throws {
    let identity = try TestIdentity.make("server", hosts: ["bucket.test", "nas.lan"])
    let user = try TestIdentity.make("alice")
    struct Only: ClientIdentities {
      let user: TestIdentity
      func identity(_ host: String, _: Int) -> SecIdentity? { host == "nas.lan" ? user.identity : nil }
    }
    let rig = try await rig(certificates: Only(user: user), anchors: [identity.certificate])
    let bucket = try await LocalServer(identity: identity, requiresClient: true)
    bucket.set("/photo", .json("photo"))
    let session = try await rig.signIn()
    rig.server.set("/api/photo", .redirect(bucket.at("bucket.test", "/photo").text, 302))
    #expect(await kind { try await rig.connection.media(session, ["photo"]) } != nil)
    #expect(bucket.requests.isEmpty, "it insisted, and was shown none")
    rig.server.set("/api/photo", .redirect(bucket.at("nas.lan", "/photo").text, 302))
    #expect(try await rig.connection.media(session, ["photo"]).code == 200, "its own server is")
    #expect(bucket.requests.last?.certificates == ["alice"])
    bucket.stop()
  }

  // MARK: Sessions

  /// Android holds a request back and refuses it when its turn comes; here it is already with the session object, which ends.
  @Test func aRequestThatWaitedIsNotSentForWhoeverSignedInMeanwhile() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    let hold = Latch()
    rig.server["/api/slow"] = { _ in
      await hold.wait(20)
      return .json("{}")
    }
    let busy = (1...40).map { _ in Task { await rig.get("slow", of: session) } }
    await eventually("busy") { rig.server.sent("/api/slow").count >= 6 }
    await aMoment()
    let late = Task { await rig.call("DELETE", "x", nil, of: session) }
    await aMoment()
    try await rig.sessions.signOut()
    rig.other.me("b-token", rig.bob)
    try await rig.signIn(rig.bob, rig.other.endpoint, token: "b-token")
    hold.open()
    #expect(await late.value == "unauthorized")
    for one in busy { #expect(await one.value == "unauthorized") }
    await aMoment()
    #expect(!(rig.server.requests + rig.other.requests).contains { $0.method == "DELETE" }, "nowhere, with nobody's token")
  }

  @Test func aRequestOfNoSessionIsNotSent() async throws {
    let rig = try await rig()
    try await rig.signIn()
    #expect(await rig.get(of: Session(account: rig.alice, generation: -1)) == "unauthorized")
    #expect(await kind { try await rig.connection.media(Session(account: rig.alice, generation: 99), ["x"]) } == "unauthorized")
    #expect(await socket(rig, Session(account: rig.bob, generation: 1)) == "unauthorized")
    #expect(rig.server.requests.isEmpty)
  }

  @Test func workOfASessionThatEndsWhileTheServerIsAskedWhoItIsIsNotSent() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(on: nil)
    let asked = Latch(), hold = Latch()
    rig.server["/api/users/me"] = { [alice = rig.alice] _ in
      asked.open()
      await hold.wait(3)
      return .json(#"{"id":"\#(alice.userId)"}"#)
    }
    let waiting = Task { await rig.call("POST", "x", "{}", of: session) }
    await asked.wait()
    try await rig.sessions.signOut()
    hold.open()
    #expect(await waiting.value != nil)
    #expect(!rig.server.paths.contains("/api/x"))
  }

  @Test func aLateAnswerAboutOneAccountsServerSaysNothingAboutTheNexts() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(on: nil)
    let asked = Latch(), hold = Latch()
    rig.server["/api/users/me"] = { _ in
      asked.open()
      await hold.wait(2)
      return .json(#"{"message":"Invalid user token"}"#, 401)
    }
    let waiting = Task { await rig.get(of: session) }
    await asked.wait()
    rig.other.me("b-token", rig.bob)
    let bob = try await rig.signIn(rig.bob, rig.other.endpoint, token: "b-token")
    #expect(await rig.get(of: bob) == nil)
    hold.open()
    _ = await waiting.value
    await aMoment()
    #expect(rig.connection.link.value?.notThisServer == false)
  }

  @Test func aKeychainThatFailsWhileAServerIsVerifiedEndsTheSessionInOrder() async throws {
    let rig = try await rig()
    let session = try await rig.signIn(on: nil)
    rig.store.onSave.value = { if $0.secret?.verified.isEmpty == false { throw VaultError.failed(-1) } }
    _ = await rig.get(of: session)
    await eventually("ended") { rig.sessions.state.value == .expired(rig.alice) }
    // The state comes first.
    await eventually("no secret") { rig.store.value.secret == nil }
  }

  @Test func aProxysCookieThatComesAfterSignOutIsNotTheNextUsers() async throws {
    let vault = MemoryVault()
    let jar = ProxyCookies(vault)
    let rig = try await rig(cookies: jar)
    let session = try await rig.signIn()
    let sent = Latch(), hold = Latch()
    rig.server["/api/slow"] = { _ in
      sent.open()
      await hold.wait()
      return .json("{}").with("Set-Cookie", "authelia=alice-proxy; Path=/")
    }
    let waiting = Task { await rig.get("slow", of: session) }
    await sent.wait()
    try await rig.sessions.signOut()
    try jar.clear()
    rig.server.me("b-token", rig.bob)
    let second = try await rig.signIn(rig.bob, token: "b-token")
    hold.open()
    _ = await waiting.value
    await aMoment()
    #expect(await rig.get(of: second) == nil)
    #expect(rig.server.requests.last?.cookie.contains("authelia") == false)
    #expect(vault.names.isEmpty)
  }

  /// The same where the old request outlives the sign-out: sign-in's own, which no session ends.
  @Test func aLateCookieOfARequestNoSessionEndsIsDroppedToo() async throws {
    let jar = ProxyCookies(MemoryVault())
    let rig = try await rig(cookies: jar)
    let sent = Latch(), hold = Latch()
    rig.server["/late"] = { _ in
      sent.open()
      await hold.wait()
      return .json("{}").with("Set-Cookie", "authelia=alice-proxy; Path=/")
    }
    let base = ServerURL(rig.server.base)!, epoch = jar.epoch()
    let waiting = Task { try await rig.wire.send(Outgoing(url: base.with(path: "/late"), scope: RequestScope(server: base, cookies: epoch))) }
    await sent.wait()
    try jar.clear()
    hold.open()
    #expect(try await waiting.value.response.value(forHTTPHeaderField: "Set-Cookie") != nil)
    #expect(jar.epoch().load(base).isEmpty)
  }

  @Test func nothingIsKeptOfAnAnswer() async throws {
    let rig = try await rig()
    let session = try await rig.signIn()
    rig.server["/api/x"] = { request in
      .json(request.cookie.contains("a-token") ? "a" : "b").with("Cache-Control", "private, max-age=86400").with("ETag", "e")
    }
    func get(_ session: Session) async throws -> String {
      String(decoding: try await rig.connection.transport(session).execute(ApiRequest(method: "GET", path: ["x"])), as: UTF8.self)
    }
    #expect(try await get(session) == "a")
    rig.server.me("b-token", rig.bob)
    #expect(try await get(rig.signIn(rig.bob, token: "b-token")) == "b")
    #expect(rig.server.sent("/api/x").count == 2 && rig.server.requests.allSatisfy { $0["If-None-Match"] == nil })
  }
}
