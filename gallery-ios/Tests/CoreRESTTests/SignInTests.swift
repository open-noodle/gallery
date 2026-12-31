@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import CryptoKit
import Foundation
import Testing

/// Android's `SignInTest`, by name: `auth.service_test.dart`, `auth_provider_test.dart`, `auth_api_repository_test.dart`,
/// `oauth_service_test.dart`.
@Suite(.timeLimit(.minutes(2)))
struct SignInTests {
  private struct Wrong: Error { let what: String }

  private let alice = RemoteId.number(1), bob = RemoteId.number(2)
  private let device = SignInRig.Device()

  private func server() async throws -> LocalServer {
    let server = try await LocalServer()
    try server.facts()
    server.accounts(alice, "alice-token")
    return server
  }

  private func start(_ server: LocalServer, _ names: Names? = nil) async throws -> SignInRig { try await SignInRig(device, demo: server.url("/"), names: names) }

  private func found(_ rig: SignInRig, _ address: String) async throws -> FoundServer {
    guard case let .found(found) = try await rig.signIn.find(address) else { throw Wrong(what: "no server at \(address)") }
    return found
  }

  private func password(_ rig: SignInRig, _ server: LocalServer, _ password: String = "password") async throws -> SignInResult {
    try await rig.signIn.withPassword(found(rig, server.url("/")), "u@test", password)
  }

  private func question(_ result: SignInResult) throws -> PendingAccount {
    guard case let .sameServer(pending) = result else { throw Wrong(what: "not asked, but \(name(result))") }
    return pending
  }

  private func mustChange(_ result: SignInResult) throws -> PendingPassword {
    guard case let .mustChangePassword(pending) = result else { throw Wrong(what: "\(name(result))") }
    return pending
  }

  // MARK: Finding a server

  @Test func plainHTTPIsExposedExceptOnThisDevicesOwnAddress() {
    func exposed(_ address: String) -> Bool {
      FoundServer(endpoint: "\(address)/api", address: address, isPlainHTTP: !address.hasPrefix("https"), facts: ServerFacts()).isExposed
    }
    #expect(["http://nas.lan", "https://nas.lan", "http://127.0.0.1:2283", "http://localhost", "http://[::1]"].map(exposed) == [true, false, false, false, false])
  }

  @Test func aServerIsFoundWithWhatItSaysAboutItself() async throws {
    let server = try await server(), rig = try await start(server)
    let found = try await found(rig, server.url("/"))
    #expect(found.address == server.base && found.isPlainHTTP && found.facts.version == ServerVersion(5, 11, 1))
    #expect(found.facts.config?.oauthButtonText == "Sign in with Test IdP")
    #expect(found.facts.features?.passwordLogin == true && found.facts.features?.oauth == true)
  }

  @Test func whatCouldNotBeReadIsNotKnownAndCanBeReadAgain() async throws {
    let server = try await server(), rig = try await start(server)
    let features = server["/api/server/features"]
    server["/api/server/features"] = nil
    let found = try await found(rig, server.url("/"))
    #expect(found.facts.features == nil && found.facts.version == ServerVersion(5, 11, 1) && !found.facts.capabilities.loaded)
    server["/api/server/features"] = features
    server.set("/api/server/version", .json("<", 500))
    let again = try await rig.signIn.refresh(found)
    #expect(again.facts.version == ServerVersion(5, 11, 1), "kept")
    #expect(again.facts.isComplete)
  }

  @Test func anAddressThatIsNoneAMachineThatIsNoneAndAServerThatIsDownAreToldApart() async throws {
    let server = try await server(), rig = try await start(server)
    #expect(!rig.signIn.isAddress("ftp://x"))
    #expect(name(try await rig.signIn.find("ftp://x")) == "failed invalidAddress")
    server.set("/api/server/ping", .json("{}", 404))
    #expect(name(try await rig.signIn.find(server.url("/"))) == "failed notAServer")
    server.stop()
    #expect(name(try await rig.signIn.find(server.url("/"))) == "failed unreachable")
  }

  @Test func aRedirectElsewhereNamesBothAddresses() async throws {
    let server = try await server(), rig = try await start(server)
    server.set("/.well-known/immich", .redirect("https://u:p@other.test/login?x=1", 302))
    #expect(name(try await rig.signIn.find(server.url("/"))) == "redirects \(server.base) https://other.test")
  }

  @Test func secretsThatWouldTravelUnencryptedAreAnnounced() async throws {
    let rig = try await start(server())
    #expect(!rig.signIn.exposesSecrets("http://nas"))
    #expect(rig.signIn.exposesSecrets("http://u:p@nas"))
    #expect(!rig.signIn.exposesSecrets("https://u:p@nas"))
    try rig.settings.setHeaders("http://nas:80", [CustomHeader("k", "v")])
    #expect(rig.signIn.exposesSecrets("http://nas"))
    #expect(!rig.signIn.exposesSecrets("http://other"), "another server gets none")
    #expect(!rig.signIn.exposesSecrets("nas"))
  }

  // MARK: Password

  @Test func aPasswordSignsInAndTheSessionIsThereAfterARestart() async throws {
    let server = try await server(), rig = try await start(server)
    #expect(name(try await password(rig, server)) == "signedIn")
    let state = rig.sessions.state.value
    #expect(rig.account?.userId == alice)
    let secret = try #require(rig.sessions.secret)
    #expect(secret.endpoint == server.url("/api") && secret.token == "alice-token" && secret.user == SignedInUser(name: "U", email: "u@test"))
    #expect(secret.verified == [server.endpoint.origin] && secret.origins == [server.endpoint.origin])
    #expect(server.sent("/api/auth/login").map(\.cookie) == [""], "the password goes to the server once and the token is not yet there")
    let again = try await start(server)
    #expect(again.sessions.state.value == state && again.sessions.secret == secret)
  }

  @Test func offlineAtTheStartKeepsTheSessionAndAsksForNothing() async throws {
    let server = try await server()
    _ = try await password(start(server), server)
    server.stop()
    server.forget()
    let rig = try await start(server)
    #expect(rig.account?.userId == alice && server.requests.isEmpty)
    rig.foreground.set(true)
    await eventually("known") { rig.connection.link.value?.isAvailable == false }
    #expect(rig.account?.userId == alice && rig.ended.all.isEmpty)
  }

  @Test func aWrongPasswordIsRefusedAndNobodyIsSignedIn() async throws {
    let server = try await server(), rig = try await start(server)
    #expect(name(try await password(rig, server, "wrong")) == "failed unauthorized")
    #expect(rig.sessions.state.value == .signedOut && rig.signIn.lastServer == nil)
  }

  @Test func aTokenThatBelongsToAnotherUserThanTheLoginSaidSignsNobodyInAndIsGivenBack() async throws {
    let server = try await server(), rig = try await start(server)
    server.accounts(alice, "alice-token", ["userId": "\(bob)"])
    #expect(name(try await password(rig, server)) == "failed bug")
    #expect(rig.sessions.state.value == .signedOut)
    await eventually("given back") { server.sent("/api/auth/logout").count == 1 }
    #expect(server.sent("/api/auth/logout").first?.cookie.contains("alice-token") == true)
  }

  @Test func aTokenThatCannotBeKeptSignsNobodyIn() async throws {
    let server = try await server(), rig = try await start(server)
    let found = try await found(rig, server.url("/"))
    device.vault.fail(.failed(-1))
    #expect(name(try await rig.signIn.withPassword(found, "u@test", "password")) == "failed bug")
    #expect(rig.sessions.state.value == .signedOut)
    device.vault.fail(nil)
    #expect(name(try await rig.signIn.withPassword(found, "u@test", "password")) == "signedIn", "and the next try may work")
  }

  @Test func tryingAnotherServerLeavesTheSignedInOneAlone() async throws {
    let server = try await server(), rig = try await start(server)
    _ = try await password(rig, server)
    let before = rig.sessions.secret
    let other = try await LocalServer()
    other.set("/api/auth/login", .json(#"{"message":"x"}"#, 401))
    #expect(name(try await password(rig, other)) == "failed unauthorized")
    #expect(rig.sessions.secret == before)
    server.forget()
    _ = try await rig.call("users", "me")
    #expect(server.requests.last?.cookie.contains("alice-token") == true)
    #expect(other.requests.allSatisfy { !$0.cookie.contains("alice-token") })
  }

  @Test func anotherUserReplacesTheFirstWhoGetsTheSameAccountBackLater() async throws {
    let server = try await server(), rig = try await start(server)
    _ = try await password(rig, server)
    let first = try #require(rig.account), generation = rig.sessions.generation
    server.accounts(bob, "bob-token")
    _ = try await password(rig, server)
    #expect(rig.ended.all == ["\(first.local) replaced"])
    #expect(rig.account?.local != first.local)
    server.accounts(alice, "alice-token")
    _ = try await password(rig, server)
    #expect(rig.account == first && rig.sessions.generation > generation + 1)
  }

  @Test func theAddressIsRememberedWithoutAPasswordForTheNextSignIn() async throws {
    let server = try await server(), rig = try await start(server)
    let found = try await found(rig, "http://u:pw@127.0.0.1:\(server.port)")
    _ = try await rig.signIn.withPassword(found, "u@test", "password")
    #expect(server.sent("/api/auth/login").first?["Authorization"] == "Basic dTpwdw==")
    _ = await rig.signIn.signOut()
    #expect(rig.signIn.lastServer == server.base)
    #expect(try await start(server).signIn.lastServer == server.base)
  }

  @Test func neitherTokenPasswordNorServerReachTheLog() async throws {
    let server = try await server(), rig = try await start(server)
    _ = try await password(rig, server, "wrong")
    _ = try await password(rig, server)
    rig.log.info("t", "alice-token at 127.0.0.1")
    let text = await rig.logText()
    #expect(text.contains("POST /api/auth/login 401"))
    for secret in ["alice-token", "wrong", "127.0.0.1", "u@test"] { #expect(!text.contains(secret), "\(secret)") }
  }

  @Test func callsGoToTheServerOfTheirSessionAndNoOther() async throws {
    let server = try await server(), rig = try await start(server)
    server.set("/api/tags", .json("[]"))
    _ = try await password(rig, server)
    guard case let .active(first) = rig.sessions.state.value else { throw Wrong(what: "signed out") }
    let old = ApiCaller(rig.connection.transport(first))
    let tags = ApiRequest(method: "GET", path: ["tags"])
    try await old.send(tags)
    let other = try await LocalServer()
    other.accounts(bob, "bob-token")
    other.set("/api/tags", .json("[]"))
    _ = try await password(rig, other)
    server.forget()
    #expect(await kind { try await old.send(tags) } == "unauthorized", "an ended session's call was sent")
    #expect(server.requests.isEmpty && other.sent("/api/tags").isEmpty)
    _ = try await rig.call("tags")
    #expect(other.sent("/api/tags").first?.cookie.contains("bob-token") == true && server.requests.isEmpty)
  }

  // MARK: Forced password change

  @Test func aPasswordThatMustBeChangedSignsNobodyIn() async throws {
    let server = try await server(), rig = try await start(server)
    server.accounts(alice, "alice-token", ["shouldChangePassword": true, "name": "Carol"])
    #expect(name(try await password(rig, server)) == "mustChangePassword Carol")
    #expect(rig.sessions.state.value == .signedOut)
    #expect(try await start(server).sessions.state.value == .signedOut)
  }

  @Test func anAdministratorIsNotAskedToNorIsAnyoneWherePasswordsAreOff() async throws {
    let server = try await server(), rig = try await start(server)
    server.accounts(alice, "alice-token", ["shouldChangePassword": true, "isAdmin": true])
    #expect(name(try await password(rig, server)) == "signedIn")
    server.accounts(alice, "alice-token", ["shouldChangePassword": true])
    server.set("/api/server/features", .json(#"{"passwordLogin":false,"oauth":true}"#))
    #expect(name(try await password(rig, server)) == "signedIn")
  }

  @Test func changingItEndsTheTokenAndLeavesTheUserAtSignIn() async throws {
    let server = try await server(), rig = try await start(server)
    server.accounts(alice, "alice-token", ["shouldChangePassword": true, "name": "Carol"])
    let pending = try mustChange(await password(rig, server))
    server.set("/api/auth/change-password", .json(#"{"message":"Wrong password"}"#, 400))
    #expect(kind(try await rig.signIn.changePassword(pending, current: "x", new: "new")) == "validation(Wrong password)")
    #expect(server.sent("/api/auth/logout").isEmpty)
    server.set("/api/auth/change-password", .json("{}"))
    #expect(try await rig.signIn.changePassword(pending, current: "password", new: "new") == nil)
    let request = try #require(server.sent("/api/auth/change-password").last)
    #expect(request.json as? [String: String] == ["password": "password", "newPassword": "new"])
    #expect(request.cookie.contains("alice-token") && server.sent("/api/auth/logout").count == 1)
    #expect(rig.sessions.state.value == .signedOut)
    #expect(server.sent("/api/users/me").map(\.method) == ["GET"], "a server that is content is asked no more")
  }

  @Test func anOlderServerThatStillDemandsAChangeIsToldTheWayItsWebAppDoes() async throws {
    let server = try await server(), rig = try await start(server)
    server.accounts(alice, "alice-token", ["shouldChangePassword": true])
    let pending = try mustChange(await password(rig, server))
    server.set("/api/auth/change-password", .json("{}"))
    let demanded = Shared(true), id = alice
    server["/api/users/me"] = { request in
      if request.method == "PATCH" { demanded.value = request.json["password"] as? String != "new" }
      return .json(#"{"id":"\#(id)","shouldChangePassword":\#(demanded.value)}"#)
    }
    #expect(try await rig.signIn.changePassword(pending, current: "password", new: "new") == nil)
    #expect(!demanded.value)
    server.set("/api/users/me", .json("{}", 500))
    #expect(try await rig.signIn.changePassword(pending, current: "password", new: "new") == nil, "the change itself worked")
  }

  // MARK: Demo

  @Test func theDemoSignsInWithoutANameAPasswordOrAHeaderOfItsOwn() async throws {
    let server = try await server(), rig = try await start(server)
    server.set("/api/auth/demo-login", .json(#"{"accessToken":"alice-token","userId":"\#(alice)"}"#, 201))
    guard case let .found(found) = try await rig.signIn.findDemo() else { throw Wrong(what: "no demo") }
    #expect(name(try await rig.signIn.withDemo(found)) == "signedIn")
    let request = try #require(server.sent("/api/auth/demo-login").first)
    #expect(request.method == "POST" && request["Authorization"] == nil && request.cookie == "" && request.body.isEmpty)
    #expect(SignInAddress.demo == "https://demo.opennoodle.de" && rig.sessions.secret?.token == "alice-token")
  }

  @Test func aServerWithoutADemoSaysSo() async throws {
    let server = try await server(), rig = try await start(server)
    server.set("/api/auth/demo-login", .json(#"{"message":"Demo mode is not enabled"}"#, 403))
    let found = try await found(rig, server.url("/"))
    #expect(name(try await rig.signIn.withDemo(found)) == "failed forbidden")
    server["/api/auth/demo-login"] = nil
    #expect(name(try await rig.signIn.withDemo(found)) == "failed unsupported")
  }

  // MARK: Signing out

  @Test func signingOutTellsTheServerAndForgetsTheToken() async throws {
    let server = try await server(), rig = try await start(server)
    _ = try await password(rig, server)
    #expect(await rig.signIn.signOut())
    #expect(rig.sessions.state.value == .signedOut && rig.ended.all.map { $0.hasSuffix("signedOut") } == [true])
    #expect(server.sent("/api/auth/logout").first?.cookie.contains("alice-token") == true)
    #expect(try await start(server).sessions.secret == nil)
    #expect(!device.vault.names.contains("session"))
  }

  /// The app waits 7 s for a silent server; here 1.5.
  @Test func signingOutWorksWhenTheServerFailsIsSilentOrIsGone() async throws {
    let server = try await server(), rig = try await SignInRig(device, demo: server.url("/"), logoutTimeout: 1.5)
    _ = try await password(rig, server)
    server.set("/api/auth/logout", .json("{}", 503))
    #expect(await rig.signIn.signOut())
    server.accounts(alice, "alice-token")
    _ = try await password(rig, server)
    server.set("/api/auth/logout", .silent)
    let start = ContinuousClock.now
    let out = Task { await rig.signIn.signOut() }
    await eventually("at once here", within: 2) { rig.sessions.state.value == .signedOut }
    #expect(await out.value && ContinuousClock.now - start < .seconds(3.5), "and done at the time limit")
    server.accounts(alice, "alice-token")
    _ = try await password(rig, server)
    server.stop()
    #expect(await rig.signIn.signOut() && rig.sessions.state.value == .signedOut)
  }

  @Test func signingOutThatCannotBeDoneIsSaidAndNotDoneByHalf() async throws {
    let server = try await server(), rig = try await start(server)
    _ = try await password(rig, server)
    device.vault.fail(write: .full, delete: .failed(-1))
    #expect(await rig.signIn.signOut() == false)
    #expect(rig.account?.userId == alice)
    _ = try await rig.call("users", "me")
    device.vault.fail(nil)
    #expect(await rig.signIn.signOut())
    #expect(try await self.start(server).sessions.state.value == .signedOut)
  }

  // MARK: OAuth

  /// The state of the attempt that was started.
  private func startOAuth(_ rig: SignInRig, _ server: LocalServer) async throws -> String {
    server.set("/api/oauth/authorize", .json(#"{"url":"https://idp.test/authorize?x=1"}"#, 201))
    server.set("/api/oauth/callback", .json(#"{"accessToken":"alice-token","userId":"\#(alice)"}"#, 201))
    let started = try await rig.signIn.startOAuth(found(rig, server.url("/")))
    #expect(name(started) == "ready https://idp.test/authorize?x=1")
    return server.sent("/api/oauth/authorize").last?.json["state"] as? String ?? "?"
  }

  private func finish(_ rig: SignInRig, _ callback: String) async throws -> String { name(try await rig.signIn.finishOAuth(callback)) }

  @Test func anOAuthRequestHasAFreshStateAnS256ChallengeAndTheRegisteredRedirect() async throws {
    let server = try await server(), rig = try await start(server)
    let first = try await startOAuth(rig, server), second = try await startOAuth(rig, server)
    let bodies = server.sent("/api/oauth/authorize").map { $0.json as? [String: String] ?? [:] }
    #expect(first != second && first.count >= 32 && bodies[0]["codeChallenge"] != bodies[1]["codeChallenge"])
    #expect(Set(bodies[0].keys) == ["redirectUri", "state", "codeChallenge"] && bodies[0]["redirectUri"] == "app.immich:///oauth-callback")
    _ = try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(second)")
    let verifier = server.sent("/api/oauth/callback").first?.json["codeVerifier"] as? String ?? ""
    #expect(try verifier.wholeMatch(of: Regex("[A-Za-z0-9_-]{43,128}")) != nil)
    let challenge = Data(SHA256.hash(data: Data(verifier.utf8))).base64EncodedString()
      .replacing("+", with: "-").replacing("/", with: "_").replacing("=", with: "")
    #expect(challenge == bodies[1]["codeChallenge"])
  }

  @Test(arguments: ["/", "//", "///"])
  func theCallbackIsExchangedWithItsStateHoweverManySlashesItCameWith(_ slashes: String) async throws {
    let server = try await server(), rig = try await start(server)
    let state = try await startOAuth(rig, server)
    #expect(try await finish(rig, "app.immich:\(slashes)oauth-callback?code=a%2Fb&state=\(state)&iss=x") == "signedIn")
    let body = server.sent("/api/oauth/callback").last?.json
    #expect(body?["url"] as? String == "app.immich:///oauth-callback?code=a%2Fb&state=\(state)&iss=x" && body?["state"] as? String == state)
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=a&state=\(state)") == "notOurs", "once")
  }

  @Test func anAnswerThatIsNotThisAttemptsChangesNothingLeastOfAllTheAttempt() async throws {
    let server = try await server(), rig = try await start(server)
    let older = try await startOAuth(rig, server), state = try await startOAuth(rig, server)
    for callback in [
      "app.immich:///oauth-callback?code=c&state=other", "app.immich:///oauth-callback?code=c&state=\(older)",
      "app.immich:///oauth-callback?code=c&state=evil&state=\(state)", "app.immich:///oauth-callback?code=c&state=",
      "app.immich:///oauth-callback?code=c", "app.immich:///oauth-callback?error=access_denied", "app.immich:///oauth-callback",
      "app.immich:///oauth-callback#state=\(state)&code=c", "app.immich://evil/oauth-callback?code=c&state=\(state)",
      "evil.app:///oauth-callback?code=c&state=\(state)", "app.immich:///oauth-callback-not-really?code=c&state=\(state)",
      "https://gallery.test/auth/login?code=c&state=\(state)", "de.opennoodle.gallery:///oauth-callback?code=c&state=\(state)",
    ] { #expect(try await finish(rig, callback) == "notOurs", "\(callback)") }
    #expect(server.sent("/api/oauth/callback").isEmpty)
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(state)") == "signedIn")
  }

  @Test func nobodyAskedNothingHappens() async throws {
    let server = try await server(), rig = try await start(server)
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=x") == "notOurs")
    let state = try await startOAuth(rig, server)
    rig.signIn.cancelOAuth()
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(state)") == "notOurs")
    let late = try await startOAuth(rig, server)
    device.clock.value += 16 * 60
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(late)") == "notOurs")
    #expect(server.sent("/api/oauth/callback").isEmpty)
  }

  @Test func theUserSayingNoIsNotAnErrorTheProviderSayingNoIs() async throws {
    let server = try await server(), rig = try await start(server)
    var state = try await startOAuth(rig, server)
    #expect(try await finish(rig, "app.immich:///oauth-callback?error=access_denied&state=\(state)") == "cancelled")
    state = try await startOAuth(rig, server)
    #expect(try await finish(rig, "app.immich:///oauth-callback?error=server_error&error_description=Not%20today&state=\(state)") == "failed validation(Not today)")
  }

  /// Android keeps the attempt sealed on disk, because its browser outlives the process. The system's sheet does not.
  @Test func anAttemptEndsWithTheProcessAndIsNowhereOnTheDevice() async throws {
    let server = try await server(), rig = try await start(server)
    let state = try await startOAuth(rig, server)
    let files = FileManager.default.enumerator(at: device.folder.url, includingPropertiesForKeys: nil)?.compactMap { $0 as? URL } ?? []
    let kept = files.compactMap { try? Data(contentsOf: $0) } + device.vault.names.compactMap { device.vault[$0] }
    #expect(kept.allSatisfy { !String(decoding: $0, as: UTF8.self).contains(state) })
    #expect(try await finish(start(server), "app.immich:///oauth-callback?code=c&state=\(state)") == "notOurs")
  }

  @Test func oauthDoesNotForceAPasswordChange() async throws {
    let server = try await server(), rig = try await start(server)
    let state = try await startOAuth(rig, server)
    server.set("/api/oauth/callback", .json(#"{"accessToken":"alice-token","userId":"\#(alice)","shouldChangePassword":true}"#, 201))
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(state)") == "signedIn")
  }

  @Test func aServerWithoutOAuthAndOneThatOffersSomethingOtherThanAWebPageAreTold() async throws {
    let server = try await server(), rig = try await start(server)
    let found = try await found(rig, server.url("/"))
    server.set("/api/oauth/authorize", .json(#"{"message":"OAuth is not enabled"}"#, 400))
    #expect(name(try await rig.signIn.startOAuth(found)) == "disabled")
    for page in ["tel:123", "app.immich:///oauth-callback?code=c", "javascript:alert(1)", "file:///etc/passwd"] {
      server.set("/api/oauth/authorize", .json(#"{"url":"\#(page)"}"#, 201))
      #expect(name(try await rig.signIn.startOAuth(found)) == "disabled", "\(page)")
    }
    server.set("/api/oauth/authorize", .json("{}", 502))
    #expect(name(try await rig.signIn.startOAuth(found)) == "failed unreachable")
  }

  @Test func anOAuthAttemptEndsWithAnySignInAndWithSigningOutAndItsLateAnswerIsNobodys() async throws {
    let server = try await server(), rig = try await start(server)
    let state = try await startOAuth(rig, server)
    server.accounts(bob, "bob-token")
    #expect(name(try await password(rig, server)) == "signedIn")
    let bobs = rig.sessions.state.value
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(state)") == "notOurs")
    #expect(rig.sessions.state.value == bobs)
    #expect(name(try await rig.signIn.startOAuth(found(rig, server.url("/")))) == "disabled")
    _ = await rig.signIn.signOut()
    let second = try await startOAuth(rig, server)
    _ = await rig.signIn.signOut()
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(second)") == "notOurs")
    #expect(server.sent("/api/oauth/callback").isEmpty)
  }

  @Test func anAttemptOfBeforeASessionIsOverAlsoAfterIt() async throws {
    let server = try await server(), rig = try await start(server)
    let state = try await startOAuth(rig, server)
    _ = try await rig.sessions.signIn(rig.store.newAccount(bob), SessionSecret(endpoint: "http://x/api", token: "bob", user: .init(name: "B", email: "b")))
    try await rig.sessions.signOut()
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(state)") == "notOurs")
    #expect(server.sent("/api/oauth/callback").isEmpty)
  }

  @Test func anOAuthAnswerThatIsUnderWayWhenSomeoneSignsInDoesNotReplaceThem() async throws {
    let server = try await server(), rig = try await start(server)
    let state = try await startOAuth(rig, server)
    let exchange = server["/api/oauth/callback"], id = bob
    server["/api/oauth/callback"] = { request in
      _ = try? await rig.sessions.signIn(rig.store.newAccount(id), SessionSecret(endpoint: "http://x/api", token: "bob", user: .init(name: "B", email: "b")))
      return await exchange?(request) ?? .silent
    }
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c&state=\(state)").hasPrefix("failed"))
    #expect(rig.account?.userId == bob)
  }

  @Test func callbacksAreNormalizedAsTheFlutterAppDoes() {
    for (given, expected) in [
      ("app.immich:/oauth-callback?code=abc123", "app.immich:///oauth-callback?code=abc123"),
      ("app.immich://oauth-callback?code=abc123", "app.immich:///oauth-callback?code=abc123"),
      ("app.immich:///oauth-callback?code=abc123", "app.immich:///oauth-callback?code=abc123"),
      ("de.opennoodle.gallery:/oauth-callback?code=abc123", "de.opennoodle.gallery:///oauth-callback?code=abc123"),
      ("app.immich:/oauth-callback?error=access_denied&state=456", "app.immich:///oauth-callback?error=access_denied&state=456"),
      ("app.immich:/oauth-callback?code=a%2Fb%3Dc", "app.immich:///oauth-callback?code=a%2Fb%3Dc"),
      ("https://gallery.example.com/auth/login?code=abc123", "https://gallery.example.com/auth/login?code=abc123"),
      ("app.immich:///oauth-callback-not-really?code=abc123", "app.immich:///oauth-callback-not-really?code=abc123"),
    ] { #expect(ServerSignIn.normalize(given) == expected) }
  }

  // MARK: What a hostile server, network or neighbour could try to get

  /// It answers as a server would, for Alice.
  private func evil() async throws -> LocalServer {
    let evil = try await LocalServer()
    evil.accounts(alice, "alice-token")
    return evil
  }

  @Test func aPasswordANewOneAndAnOAuthCodeAreNotSentOnByARedirect() async throws {
    let server = try await server(), rig = try await start(server), evil = try await evil()
    let found = try await found(rig, server.url("/"))
    server.accounts(alice, "alice-token", ["shouldChangePassword": true])
    let pending = try mustChange(await rig.signIn.withPassword(found, "u", "password"))
    server.set("/api/auth/login", .redirect(evil.url("/api/auth/login"), 307))
    #expect(name(try await rig.signIn.withPassword(found, "u", "password")) == "failed unreachable")
    let state = try await startOAuth(rig, server)
    server.set("/api/oauth/callback", .redirect(evil.url("/api/oauth/callback"), 308))
    #expect(try await finish(rig, "app.immich:///oauth-callback?code=c0de&state=\(state)") == "failed unreachable")
    server.set("/api/auth/change-password", .redirect(evil.url("/x"), 308))
    #expect(kind(try await rig.signIn.changePassword(pending, current: "password", new: "new")) == "unreachable")
    #expect(evil.requests.isEmpty && rig.sessions.state.value == .signedOut)
  }

  @Test func headersOfOneServerGoToNoOtherNorToTheDemo() async throws {
    let server = try await server(), rig = try await start(server), evil = try await evil()
    try rig.settings.setHeaders(server.endpoint.origin, [CustomHeader("X-Proxy", "mine")])
    _ = try await password(rig, server)
    #expect(server.requests.allSatisfy { $0["X-Proxy"] == "mine" })
    _ = try await password(rig, evil)
    #expect(!evil.requests.isEmpty && evil.requests.allSatisfy { $0["X-Proxy"] == nil })
  }

  private func lan(_ rig: SignInRig, _ server: LocalServer) async throws -> SignInResult {
    try await rig.signIn.withPassword(found(rig, "http://nas.lan:\(server.port)"), "u@test", "password")
  }

  @Test func theSameUserAtAnotherAddressIsAskedAboutAndTheSameServerGoesOnAsTheSameAccount() async throws {
    let server = try await server(), rig = try await start(server, Names())
    _ = try await password(rig, server)
    let first = rig.account
    _ = await rig.signIn.signOut()
    let asked = try question(await lan(rig, server))
    #expect(asked.address == "http://nas.lan:\(server.port)" && asked.user == "U")
    #expect(rig.sessions.state.value == .signedOut, "nobody yet")
    #expect(name(try await rig.signIn.answerSameServer(asked, true)) == "signedIn")
    #expect(rig.account == first)
    _ = await rig.signIn.signOut()
    #expect(name(try await lan(rig, server)) == "signedIn", "not asked again")
    device.network.moveTo("friend")
    _ = try question(await lan(rig, server))
  }

  @Test func anotherServerIsAnotherAccountBothStayAndEachIsFoundAgainAtItsOwnAddress() async throws {
    let server = try await server(), rig = try await start(server, Names())
    _ = try await password(rig, server)
    let first = try #require(rig.account)
    #expect(name(try await rig.signIn.answerSameServer(question(lan(rig, server)), false)) == "signedIn")
    let second = try #require(rig.account)
    #expect(first != second && rig.ended.all == ["\(first.local) replaced"])
    #expect(name(try await password(rig, server)) == "signedIn")
    #expect(rig.account == first)
    #expect(name(try await lan(rig, server)) == "signedIn")
    #expect(rig.account == second)
  }

  @Test func noAnswerSignsNobodyInAndGivesTheTokenBack() async throws {
    let server = try await server(), rig = try await start(server, Names())
    _ = try await password(rig, server)
    _ = await rig.signIn.signOut()
    server.forget()
    await rig.signIn.forget(try question(await lan(rig, server)))
    #expect(rig.sessions.state.value == .signedOut && server.sent("/api/auth/logout").count == 1)
  }

  @Test func theSameUserIdOnAnotherServerIsAnotherAccountAndTheFirstOnesIsCleared() async throws {
    let server = try await server(), rig = try await start(server), evil = try await evil()
    _ = try await password(rig, server)
    let first = try #require(rig.account)
    #expect(name(try await rig.signIn.answerSameServer(question(password(rig, evil)), false)) == "signedIn")
    #expect(rig.account?.userId == first.userId && rig.account != first && rig.ended.all == ["\(first.local) replaced"])
  }

  @Test func anAddressIsShownAndSavedAsItsParserReadsItWithoutAPasswordInAnyForm() {
    for (typed, kept) in [
      ("http://u:p@nas/x", "http://nas/x"), ("u:p@nas", "https://nas"), ("https://\\u:p@nas", "https://nas"), ("https:u:p@nas", "https://nas"),
      (" http://u@nas", "http://nas"), ("http://u:p%40@nas:81/a", "http://nas:81/a"), ("nas:2283", "nas:2283"), ("https://nas/a@b", "https://nas/a@b"),
      ("https:///u:p@nas", ""), ("http://u:hunter2@", ""), ("http://u:hunter2", ""), ("", ""),
    ] { #expect(SignInAddress.withoutPassword(typed) == kept, "\(typed)") }
  }

  @Test func signingOutSendsTheTokenToNoNetworkWhereTheServerWasNotVerified() async throws {
    let server = try await server(), names = try await Names(), rig = try await start(server, names)
    #expect(name(try await lan(rig, server)) == "signedIn")
    device.network.moveTo("cafe")
    server.forget()
    #expect(await rig.signIn.signOut())
    #expect(rig.sessions.state.value == .signedOut && server.requests.isEmpty)
    device.network.moveTo("home")
    #expect(name(try await lan(rig, server)) == "signedIn")
    _ = await rig.signIn.signOut()
    #expect(server.sent("/api/auth/logout").count == 1)
  }

  @Test func aNetworkThatComesWhileSigningInIsNotTheOneThatWasVerified() async throws {
    let server = try await server(), rig = try await start(server, Names())
    let found = try await found(rig, "http://nas.lan:\(server.port)"), me = server["/api/users/me"]
    server["/api/users/me"] = { [network = device.network] request in
      network.place = "cafe"
      return await me?(request) ?? .silent
    }
    #expect(name(try await rig.signIn.withPassword(found, "u", "password")).hasPrefix("failed"), "its answer is not believed")
    #expect(rig.sessions.secret == nil)
    device.network.place = "home"
    server["/api/users/me"] = me
    #expect(name(try await rig.signIn.withPassword(found, "u", "password")) == "signedIn")
    #expect(rig.sessions.secret?.verified == ["http://nas.lan:\(server.port) home"])
  }

  @Test func aSignInGoesOnOnlyWhereItWasStarted() async throws {
    let server = try await server(), rig = try await start(server, Names())
    let found = try await found(rig, "http://nas.lan:\(server.port)"), login = server["/api/auth/login"]
    server["/api/auth/login"] = { [network = device.network] request in
      network.moveTo("cafe")
      return await login?(request) ?? .silent
    }
    #expect(name(try await rig.signIn.withPassword(found, "u", "password")) == "failed unreachable")
    await aMoment()
    #expect(server.sent("/api/users/me").isEmpty, "the token stays here")
  }

  @Test func whatWaitedForTheUserGoesOnOnlyWhereItWasStarted() async throws {
    let server = try await server(), rig = try await start(server, Names())
    _ = try await password(rig, server)
    _ = await rig.signIn.signOut()
    let asked = try question(await lan(rig, server))
    server.accounts(alice, "alice-token", ["shouldChangePassword": true])
    let pending = try mustChange(await lan(rig, server))
    device.network.moveTo("cafe")
    server.forget()
    #expect(kind(try await rig.signIn.changePassword(pending, current: "password", new: "new")) == "unreachable")
    await rig.signIn.forget(pending)
    await rig.signIn.forget(asked)
    #expect(server.requests.isEmpty, "neither the passwords nor the tokens")
  }

  @Test func aCancelledSignInSignsNobodyInWheneverItIsCancelled() async throws {
    let server = try await server(), rig = try await start(server)
    let found = try await found(rig, server.url("/")), me = server["/api/users/me"]
    let cancelled = Shared(0)
    for i in 1...40 {
      let asked = Latch()
      server["/api/users/me"] = { request in
        asked.open()
        return await me?(request) ?? .silent
      }
      let attempt = Task { try await rig.signIn.withPassword(found, "u@test", "password") }
      await asked.wait()
      try await Task.sleep(for: .milliseconds(i % 12))
      attempt.cancel()
      if (try? await attempt.value) == nil {
        cancelled.value += 1
        #expect(rig.sessions.state.value == .signedOut, "\(i)")
        try await Task.sleep(for: .milliseconds(30))
        #expect(rig.sessions.state.value == .signedOut, "\(i)")
      }
      try await rig.sessions.signOut()
    }
    #expect(cancelled.value > 0)
  }

  @Test func whatIsWrittenOfAFoundServerHoldsNoProxyPasswordAndItIsMissedAfterwards() async throws {
    let server = try await server(), rig = try await start(server)
    let found = try await found(rig, "http://u:proxypass@127.0.0.1:\(server.port)/")
    let text = String(decoding: try JSONEncoder().encode(found), as: UTF8.self)
    var dumped = ""
    dump(found, to: &dumped)
    #expect(!text.contains("proxypass") && !text.contains("u:") && !dumped.contains("proxypass") && !"\(found)".contains("proxypass"))
    #expect(!found.isIncomplete)
    #expect(try JSONDecoder().decode(FoundServer.self, from: Data(text.utf8)).isIncomplete)
    let plain = try await self.found(rig, server.url("/"))
    #expect(try !JSONDecoder().decode(FoundServer.self, from: JSONEncoder().encode(plain)).isIncomplete)
    _ = try await rig.signIn.withPassword(found, "u@test", "password")
    #expect(server.sent("/api/auth/login").first?["Authorization"]?.hasPrefix("Basic ") == true)
    #expect(rig.sessions.secret?.endpoint.contains("proxypass") == true)
  }
}
