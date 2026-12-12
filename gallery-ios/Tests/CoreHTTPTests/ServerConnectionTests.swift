@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// Android's `ServerConnectionTest`: spec 4.2 (Session, AccountKey), 4.4 rule 9, 4.12; `mobile/lib/routing/auth_guard.dart`.
@Suite(.timeLimit(.minutes(2)))
struct ServerConnectionTests {
  private func staysSignedIn(_ rig: ConnectionRig, _ session: Session, sourceLocation: SourceLocation = #_sourceLocation) async {
    await aMoment()
    #expect(rig.sessions.state.value == .active(session), sourceLocation: sourceLocation)
  }

  private func expired(_ rig: ConnectionRig) async {
    await eventually("expired") { rig.sessions.state.value == .expired(rig.alice) }
  }

  @Test func aRequestGoesToTheSessionsServerWithItsTokenHeadersAndPassword() async throws {
    let rig = try await ConnectionRig()
    rig.headers.value = [CustomHeader("X-Proxy", "p"), CustomHeader("Cookie", "mine=1")]
    try await rig.signIn(nil, rig.server.endpoint.at("127.0.0.1", user: "u", password: "p"))
    #expect(await rig.get() == nil)
    let sent = try #require(rig.server.requests.last)
    #expect(rig.server.paths == ["/api/x"])
    #expect(sent.cookie == "mine=1; immich_access_token=a-token; immich_auth_type=password; immich_is_authenticated=true")
    #expect(["X-Proxy", "Authorization", "x-gallery-app"].map { sent[$0] } == ["p", "Basic dTpw", "1"])
  }

  @Test func signedOutNothingIsSent() async throws {
    let rig = try await ConnectionRig()
    #expect(await rig.get() == "unauthorized")
    #expect(rig.server.requests.isEmpty && rig.other.requests.isEmpty && rig.connection.link.value == nil)
  }

  @Test func workOfAnOlderSessionSendsNothing() async throws {
    let rig = try await ConnectionRig()
    let old = try await rig.signIn()
    try await rig.signIn()
    #expect(await rig.get(of: old) == "unauthorized")
    #expect(rig.server.requests.isEmpty)
  }

  @Test func noRedirectIsFollowed() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.server.set("/api/x", .redirect(rig.other.at("localhost", "/api/x").text, 307))
    #expect(await rig.get() == "unreachable")
    #expect(rig.other.requests.isEmpty, "it is not even asked")
  }

  @Test func aSocketCarriesTheTokenToo() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    _ = await kind { try await rig.connection.openSocket(session, ["socket.io"], query: [("a", ["b"])]) }
    let sent = try #require(rig.server.requests.last)
    #expect(sent.target == "/api/socket.io?a=b" && sent["Upgrade"] == "websocket")
    #expect(sent.cookie.contains("immich_access_token=a-token"))
  }

  // MARK: Identity

  @Test func aNewAddressIsSentNothingUntilItAnsweredAsTheSameUser() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn(on: nil)
    #expect(await rig.get() == nil)
    #expect(rig.server.paths == ["/api/users/me", "/api/x"])
    #expect(await rig.get() == nil)
    #expect(rig.server.requests.count == 3, "once")
    await eventually("kept") { rig.store.value.secret?.verified == [rig.server.endpoint.origin] }
  }

  @Test func manyAtOnceAskOnce() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn(on: nil)
    await withTaskGroup(of: String?.self) { group in
      for _ in 1...20 { group.addTask { await rig.get() } }
      for await error in group { #expect(error == nil) }
    }
    #expect(rig.server.sent("/api/users/me").count == 1)
  }

  static let notTheServer: [Reply] = [
    .json(#"{"id":"\#(RemoteId.number(2))"}"#), .json(#"{"message":"Invalid user token"}"#, 401), .page(), .json(#"{"hello":1}"#), .json("{}", 500),
  ]

  @Test(arguments: notTheServer.indices)
  func anotherUsersServerAnotherMachineAndAPortalGetNothingAndEndNothing(_ index: Int) async throws {
    let rig = try await ConnectionRig()
    rig.server.set("/api/users/me", Self.notTheServer[index])
    let session = try await rig.signIn(on: nil)
    #expect(await rig.get() == "unreachable")
    #expect(Set(rig.server.paths) == ["/api/users/me"])
    await staysSignedIn(rig, session)
  }

  @Test func onANewNetworkAPrivatePlainHTTPAddressIsSentNothingBeforeTheUserSaysYes() async throws {
    let rig = try await ConnectionRig()
    rig.headers.value = [CustomHeader("X-Proxy", "p")]
    let session = try await rig.signIn(nil, rig.server.at("nas.lan").at("nas.lan", user: "u", password: "p"))
    #expect(await rig.get() == nil)
    rig.network.moveTo("friend")
    rig.server.forget()
    #expect(await rig.get() == "unverifiedNetwork")
    #expect(rig.server.requests.isEmpty, "not even who it is")
    let shown = try #require(rig.connection.link.value?.unverifiedNetwork)
    #expect(rig.connection.link.value?.isAvailable == false)
    #expect(await rig.connection.check(), "it answers, though")
    let probe = try #require(rig.server.requests.first)
    #expect(rig.server.paths == ["/api/server/ping"])
    #expect(probe["X-Proxy"] == nil && probe["Authorization"] == nil && probe.cookie == "")
    #expect(await rig.connection.approveNetwork(session, shown))
    #expect(await rig.get() == nil)
    await eventually("kept") { rig.store.value.secret?.verified.contains { $0.hasSuffix(" friend") } == true }
    #expect(rig.connection.link.value?.unverifiedNetwork == nil, "no longer asked")
    rig.network.moveTo("home")
    #expect(await rig.get() == nil, "and home is not forgotten")
  }

  @Test func approvingANetworkWhereAnotherServerAnswersSendsItOneQuestionAndEndsNothing() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.network.moveTo("friend")
    rig.endNow()
    #expect(await rig.connection.approveNetwork(session, UnverifiedNetwork("friend")) == false)
    #expect(!rig.server.paths.contains("/api/x"))
    await staysSignedIn(rig, session)
    #expect(rig.connection.link.value?.notThisServer == true)
    #expect(await rig.get() == "unverifiedNetwork")
    #expect(rig.connection.link.value?.notThisServer == true, "what it was found to be stays said")
    rig.network.moveTo("home")
    rig.server.me("a-token", rig.alice)
    rig.server.set("/api/x", .json("{}"))
    _ = await rig.connection.check()
    #expect(await rig.get() == nil)
  }

  @Test func aPublicPlainHTTPAddressIsAskedWhoItIsOnANewNetworkAndWorks() async throws {
    let rig = try await ConnectionRig(resolve: { _ in [IPAddress("8.8.8.8")!] })
    try await rig.signIn(nil, rig.server.at("photos.example.org"))
    #expect(await rig.get() == nil)
    #expect(rig.server.paths == ["/api/x"])
    rig.network.moveTo("café")
    rig.server.forget()
    #expect(await rig.get() == nil)
    #expect(rig.server.paths == ["/api/users/me", "/api/x"])
  }

  @Test func useMovesToAnAddressOfTheAccountAndToNoOther() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(), there = rig.other.endpoint
    rig.other.me("a-token", rig.alice)
    #expect(await rig.connection.use(session, there) == false, "the user did not add it")
    #expect(rig.other.requests.isEmpty, "so it is not even asked")
    rig.other.me("a-token", rig.bob)
    #expect(await rig.connection.allow(session, there) == false, "another user's is not added")
    #expect(rig.origins.all.isEmpty)
    #expect(await rig.connection.use(session, there) == false)
    rig.other.me("a-token", rig.alice)
    #expect(await rig.connection.allow(session, there))
    #expect(rig.origins.all == [there.origin])
    rig.other.forget()
    rig.other.me("a-token", rig.bob)
    #expect(await rig.connection.use(session, there) == false)
    #expect(await rig.get() == nil)
    #expect(rig.server.paths == ["/api/x"], "the live client stays where it was")
    #expect(Set(rig.other.paths) == ["/api/users/me"])
    rig.other.me("a-token", rig.alice)
    #expect(await rig.connection.use(session, there))
    rig.other.forget()
    #expect(await rig.get() == nil)
    #expect(rig.other.paths == ["/api/x"] && rig.store.value.secret?.endpoint == there.text)
    let secret = try #require(rig.store.value.secret)
    _ = try await rig.sessions.signIn(rig.alice, secret)
    #expect(await rig.connection.use(session, rig.server.endpoint) == false, "an older session moves nothing")
  }

  @Test func aPrivatePlainHTTPAddressOfTheAccountIsNotTriedWhereItWasNeverVerified() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(), there = rig.other.at("nas.lan")
    rig.other.me("a-token", rig.alice)
    #expect(await rig.connection.allow(session, there), "added on this one")
    #expect(rig.origins.all == ["\(there.origin) home"])
    #expect(await rig.connection.use(session, there))
    #expect(await rig.connection.use(session, rig.server.endpoint))
    rig.network.moveTo("friend")
    rig.other.forget()
    #expect(await rig.connection.use(session, there) == false)
    #expect(rig.other.requests.isEmpty)
  }

  @Test func aYesCountsForTheNetworkThatWasShown() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.network.moveTo("friend")
    _ = await rig.get()
    let shown = try #require(rig.connection.link.value?.unverifiedNetwork)
    rig.server.forget()
    // Nobody has told the app yet.
    rig.network.place = "cafe"
    #expect(await rig.connection.approveNetwork(session, shown) == false)
    #expect(rig.server.requests.allSatisfy { $0.cookie == "" }, "not a word of the token")
    _ = await rig.get()
    #expect(rig.connection.link.value?.unverifiedNetwork == UnverifiedNetwork("cafe"), "asked again")
    #expect(await rig.connection.approveNetwork(session, UnverifiedNetwork("cafe")))
  }

  // MARK: 401

  @Test func a401TheServerConfirmsEndsTheSession() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.endNow()
    #expect(await rig.get() == "unauthorized")
    await expired(rig)
    #expect(rig.store.value.secret == nil)
  }

  @Test func a401OfOneRequestAloneEndsNothing() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/x", .json(#"{"message":"Elevated permission is required"}"#, 401))
    #expect(await rig.get() == "unauthorized")
    await eventually("asked") { rig.server.paths.contains("/api/users/me") }
    await staysSignedIn(rig, session)
    rig.endNow()
    _ = await rig.get()
    await expired(rig)
  }

  @Test func aProxys401EndsNothing() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/x", .page(401))
    rig.server.set("/api/users/me", .page(401))
    #expect(await rig.get() == "unreachable")
    rig.server.set("/api/x", .json(#"{"message":"x"}"#, 401))
    rig.server.set("/api/users/me", .json("", 401).with("WWW-Authenticate", "Basic realm=proxy"))
    _ = await rig.connection.check()
    _ = await rig.get()
    await staysSignedIn(rig, session)
  }

  @Test func a401OfAServerThatWasNeverVerifiedEndsNothing() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"), on: nil)
    rig.endNow()
    _ = await rig.get()
    _ = await rig.connection.check()
    rig.foreground.set(true)
    await staysSignedIn(rig, session)
    #expect(rig.secrets(at: rig.server).isEmpty)
  }

  @Test func aLate401ForAnOldTokenNeverEndsANewerSession() async throws {
    let rig = try await ConnectionRig()
    let old = try await rig.signIn()
    let sent = Latch(), hold = Latch()
    rig.server["/api/slow"] = { _ in
      sent.open()
      await hold.wait()
      return .json(#"{"message":"Invalid user token"}"#, 401)
    }
    let late = Task { await rig.get("slow", of: old) }
    await sent.wait()
    rig.server.me("new-token", rig.alice)
    let session = try await rig.signIn(token: "new-token")
    hold.open()
    _ = await late.value
    await staysSignedIn(rig, session)
  }

  @Test func a401OnAnotherNetworkEndsNothingBackHomeItDoes() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.endNow()
    rig.network.moveTo("friend")
    #expect(await rig.get() == "unverifiedNetwork")
    await staysSignedIn(rig, session)
    rig.network.moveTo("home")
    _ = await rig.connection.check()
    _ = await rig.get()
    await expired(rig)
  }

  @Test func aScreenNoticesThatTheSessionWasEndedWhileNoneWasUp() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.foreground.set(true)
    await eventually("asked") { rig.server.paths.contains("/api/users/me") }
    rig.foreground.set(false)
    rig.endNow()
    await aMoment()
    rig.foreground.set(true)
    await expired(rig)
  }

  @Test func aProxysCookieAndTheTokenGoTogether() async throws {
    let rig = try await ConnectionRig(cookies: ProxyCookies(MemoryVault()))
    try await rig.signIn()
    rig.server.set("/api/x", .json("{}").with("Set-Cookie", "CF_Authorization=abc; Path=/"))
    _ = await rig.get()
    _ = await rig.get()
    #expect(
      rig.server.requests.last?.cookie
        == "CF_Authorization=abc; immich_access_token=a-token; immich_auth_type=password; immich_is_authenticated=true"
    )
  }

  // MARK: Reachability

  @Test func aServerThatRefusesFailsTheFirstRequestAndTheNextAtOnceWithoutBeingAsked() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.stop()
    #expect(await rig.get() == "unreachable")
    #expect(rig.connection.link.value?.state == .unreachable)
    rig.network.place = nil
    #expect(await rig.get() == "offline", "without any network it is offline")
    await staysSignedIn(rig, session)
  }

  @Test func aServerThatAcceptsAndNeverAnswersIsKnownToBeGoneWithinFiveSeconds() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    for path in rig.server.answered { rig.server.set(path, .silent) }
    let start = ContinuousClock.now
    #expect(await rig.get() == "unreachable")
    #expect(ContinuousClock.now - start < .seconds(5.5))
    let again = ContinuousClock.now
    #expect(await rig.get() == "unreachable")
    #expect(ContinuousClock.now - again < .milliseconds(200), "at once")
  }

  @Test func aServerThatTricklesIsGivenUpToo() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.server.set("/api/server/ping", .trickling(#"{"res":"pong"}"#))
    rig.server.set("/api/x", .silent)
    let start = ContinuousClock.now
    #expect(await rig.get() == "unreachable")
    #expect(ContinuousClock.now - start < .seconds(5.5))
  }

  /// Reachability's times a quarter of the app's: patience 0.375 s, a probe 0.75 s.
  @Test func aSlowAnswerOfAServerThatIsThereIsWaitedFor() async throws {
    let rig = try await ConnectionRig(timers: SoonerTimers(0.25))
    try await rig.signIn()
    rig.server.set("/api/x", .json("{}").after(0.9))
    #expect(await rig.get() == nil)
    rig.server.set("/api/x", .trickling("{  }", every: 0.3))
    rig.server.set("/api/server/ping", .json("{}", 500))
    #expect(await rig.get() == nil, "one that has begun is not doubted")
  }

  @Test func aCaptivePortalIsNotTheServer() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/x", .page())
    rig.server.set("/api/server/ping", .page())
    #expect(await rig.get() == "unreachable")
    #expect(await rig.connection.check() == false)
    rig.server.set("/api/server/ping", .redirect(rig.other.url("/login"), 302))
    #expect(await rig.connection.check() == false)
    #expect(rig.other.requests.isEmpty, "nothing went to the portal")
    _ = await rig.get()
    #expect(rig.server.sent("/api/x").count == 1, "not asked again")
    rig.server.set("/api/x", .json("{}"))
    rig.server.set("/api/server/ping", .json(#"{"res":"pong"}"#))
    #expect(await rig.connection.check())
    #expect(await rig.get() == nil)
    await staysSignedIn(rig, session)
  }

  @Test func aPageIsNotAnImageEitherAndFailsWhatComesAfterIt() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    rig.server.set("/api/thumbnail", .page())
    #expect(await kind { try await rig.connection.media(session, ["thumbnail"]) } == "unreachable")
    #expect(await rig.get() == "unreachable")
    #expect(rig.server.requests.count == 1)
  }

  @Test func aProxyWithoutItsServerIsUnreachable() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.server.set("/api/x", .json("{}", 502))
    #expect(await rig.get() == "unreachable")
    #expect(await rig.get() == "unreachable")
    #expect(rig.server.requests.count == 1, "not asked again")
  }

  @Test func aBodyAProxyFindsTooLargeIsNotAServerThatIsGone() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.server.set("/api/x", .page(413))
    #expect(await rig.get() == "validation(-)")
    rig.server.set("/api/x", .json("{}"))
    #expect(await rig.get() == nil)
  }

  @Test func cancellingARequestSaysNothingAboutTheServer() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.server.set("/api/x", .silent)
    let request = Task { await rig.get() }
    await eventually("sent") { rig.server.paths.contains("/api/x") }
    request.cancel()
    #expect(await request.value == "CancellationError")
    rig.server.set("/api/x", .json("{}"))
    #expect(await rig.get() == nil)
  }

  @Test func aScreenLearnsThatTheServerIsBack() async throws {
    let rig = try await ConnectionRig()
    rig.foreground.set(true)
    rig.server.set("/api/server/ping", .page())
    try await rig.signIn()
    await eventually("away") { rig.connection.link.value?.state == .unreachable }
    rig.server.set("/api/server/ping", .json(#"{"res":"pong"}"#))
    await eventually("back") { rig.connection.link.value?.state == .reachable }
    #expect(await rig.get() == nil)
  }

  @Test func aScreenThatIsUpNoticesThatTheNetworkTookTheServerAwayAndGaveItBack() async throws {
    let rig = try await ConnectionRig()
    rig.foreground.set(true)
    try await rig.signIn()
    await eventually("there") { rig.connection.link.value?.state == .reachable }
    rig.server.set("/api/server/ping", .page())
    rig.network.moveTo("café")
    await eventually("away") { rig.connection.link.value?.state == .unreachable }
    rig.server.set("/api/server/ping", .json(#"{"res":"pong"}"#))
    let pings = rig.server.sent("/api/server/ping").count
    rig.network.moveTo("home")
    await eventually("back") { rig.connection.link.value?.state == .reachable }
    #expect(rig.server.sent("/api/server/ping").count > pings)
  }

  @Test func whatIsKnownAboutOneServerIsNotHeldAgainstTheNextAccounts() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn()
    rig.server.stop()
    _ = await rig.get()
    rig.other.me("b-token", rig.bob)
    try await rig.signIn(rig.bob, rig.other.endpoint, token: "b-token")
    #expect(await rig.get() == nil)
    #expect(rig.other.paths == ["/api/x"])
  }

  @Test func aServerThatMovesToHTTPSIsFollowedOnlyToTheSameAddress() async throws {
    let identity = try TestIdentity.make("server", hosts: ["nas.lan"])
    let rig = try await ConnectionRig(anchors: [identity.certificate])
    let secure = try await LocalServer(identity: identity)
    secure.me("a-token", rig.alice)
    secure.set("/api/x", .json("{}"))
    try await rig.signIn(nil, rig.server.at("nas.lan"))
    rig.server.set("/api/server/ping", .redirect("https://elsewhere.test/api/server/ping"))
    #expect(await rig.connection.check() == false)
    #expect(rig.store.value.secret?.endpoint == rig.server.at("nas.lan").text)
    rig.server.set("/api/server/ping", .redirect("\(rig.server.at("nas.lan", "/api/server/ping").at("nas.lan", https: true).text)"))
    #expect(await rig.connection.check() == false, "https does not answer there, so nothing moves")
    #expect(rig.store.value.secret?.endpoint == rig.server.at("nas.lan").text)
    secure.stop()
  }

  /// Reachability's times a quarter of the app's, and so the answer's: past patience and a silent probe.
  @Test func anUploadIsNotGivenUpBecauseTheLineIsFull() async throws {
    let rig = try await ConnectionRig(timers: SoonerTimers(0.25))
    try await rig.signIn()
    rig.server.set("/api/server/ping", .silent)
    rig.server.set("/api/assets", .json("{}").after(1.5))
    #expect(await rig.call("POST", "assets", String(repeating: "x", count: 200_000)) == nil)
  }

  @Test func theLinkNamesTheServerWithoutItsPassword() async throws {
    let rig = try await ConnectionRig()
    try await rig.signIn(nil, rig.server.endpoint.at("127.0.0.1", user: "u", password: "pw"))
    #expect(rig.connection.link.value?.address == "http://127.0.0.1:\(rig.server.port)")
  }

  /// The system calls it "no network" when the user has not let the app use the local one.
  @Test func aServerTheUserHasNotLetTheAppReachSaysSo() async throws {
    let denied = Shared(true)
    let rig = try await ConnectionRig(denied: { _ in denied.value })
    #expect(await rig.connection.isDenied(rig.server.endpoint, ServerUnavailable(error: .unreachable, why: "", cause: .notConnectedToInternet)))
    #expect(await rig.connection.isDenied(rig.server.endpoint, ServerUnavailable(error: .unreachable, why: "", cause: .cannotConnectToHost)) == false)
    denied.value = false
    #expect(await rig.connection.isDenied(rig.server.endpoint, ServerUnavailable(error: .unreachable, why: "", cause: .notConnectedToInternet)) == false)
    #expect(await systemLocalNetworkDenied(rig.server.endpoint) == false)
  }
}
