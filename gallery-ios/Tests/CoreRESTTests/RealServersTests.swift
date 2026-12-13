@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Testing

private let testServers = ProcessInfo.processInfo.environment["GNA_TESTSERVERS"].flatMap { Int($0) }

/// Android's `RealServersTest`, against `gallery-android/tools/testserver.sh up` with a set and a port offset of its own, so that
/// another session's servers are left alone: `GNA_SET=ios-s5 GNA_PORT_OFFSET=500 … up` and `GNA_TESTSERVERS=500 swift test`.
@Suite(.serialized, .enabled(if: testServers != nil, "GNA_TESTSERVERS is the port offset of the servers; it is not set"))
struct RealServersTests {
  static let variants = [("gallery", 24811), ("old", 24812), ("immich", 24813)].map { ($0.0, "http://127.0.0.1:\($0.1 + (testServers ?? 0))") }

  private func found(_ rig: SignInRig, _ address: String) async throws -> FoundServer {
    guard case let .found(server) = try await rig.signIn.find(address) else { throw URLError(.cannotConnectToHost) }
    return server
  }

  private func start(_ device: SignInRig.Device) async throws -> SignInRig {
    device.clock.value = Date()
    return try await SignInRig(device)
  }

  @Test(arguments: variants)
  func signInStartAgainSignOutAnotherUser(_ variant: String, _ address: String) async throws {
    let device = SignInRig.Device()
    let first = try await start(device)
    let server = try await found(first, address)
    #expect(server.facts.isComplete)
    #expect(server.facts.capabilities.contains(.sharedSpaces) == (variant != "immich"))
    #expect(server.facts.capabilities.contains(.declaredSyncTypes) == (variant == "gallery"))
    #expect(name(try await first.signIn.withPassword(server, "alice@test.local", "wrong")) == "failed unauthorized")
    #expect(name(try await first.signIn.withPassword(server, "alice@test.local", "password")) == "signedIn")
    let state = first.sessions.state.value, account = try #require(first.account)
    let again = try await start(device)
    #expect(again.sessions.state.value == state && again.sessions.secret?.user.name == "Alice")
    #expect(try await again.call("users", "me").contains("alice@test.local"))
    let token = try #require(again.sessions.secret?.token)
    #expect(await again.signIn.signOut())
    #expect(try await me(address, token) == 401, "the server forgot it too")
    let last = try #require(again.signIn.lastServer)
    #expect(name(try await again.signIn.withPassword(found(again, last), "bob@test.local", "password")) == "signedIn")
    #expect(again.account != account)
  }

  @Test(arguments: variants)
  func aSessionEndedOnTheServerEndsHere(_: String, _ address: String) async throws {
    let rig = try await start(SignInRig.Device())
    _ = try await rig.signIn.withPassword(found(rig, address), "bob@test.local", "password")
    let token = try #require(rig.sessions.secret?.token)
    _ = try await send(address + "/api/auth/logout", "POST", token)
    _ = try? await rig.call("server", "about")
    await eventually("expired") { if case .expired = rig.sessions.state.value { true } else { false } }
    await eventually("cleared") { rig.ended.all.map { $0.hasSuffix("expired") } == [true] }
  }

  @Test(arguments: variants)
  func aPasswordThatMustBeChangedIsChanged(_: String, _ address: String) async throws {
    let rig = try await start(SignInRig.Device())
    let server = try await found(rig, address)
    guard case let .mustChangePassword(pending) = try await rig.signIn.withPassword(server, "carol@test.local", "password") else {
      // Changed in an earlier run.
      return
    }
    #expect(kind(try await rig.signIn.changePassword(pending, current: "wrong", new: "password2"))?.hasPrefix("validation") == true)
    #expect(try await rig.signIn.changePassword(pending, current: "password", new: "password2") == nil)
    #expect(name(try await rig.signIn.withPassword(server, "carol@test.local", "password2")) == "signedIn", "and is asked for no more")
  }

  @Test(arguments: variants)
  func oauthThroughTheIdentityProvider(_: String, _ address: String) async throws {
    let rig = try await start(SignInRig.Device())
    let server = try await found(rig, address)
    #expect(server.facts.config?.oauthButtonText == "Sign in with Test IdP")
    let denied = try await decide(rig.signIn.startOAuth(server), "deny")
    #expect(name(try await rig.signIn.finishOAuth(denied)) == "cancelled")
    let callback = try await decide(rig.signIn.startOAuth(server), "allow")
    #expect(name(try await rig.signIn.finishOAuth(callback)) == "signedIn")
    #expect(rig.sessions.secret?.user.email == "oliver@oauth.test")
    #expect(name(try await rig.signIn.finishOAuth(callback)) == "notOurs", "an answer works once")
  }

  private func send(_ address: String, _ method: String, _ token: String?, _ form: String? = nil) async throws -> Answer {
    let wire = Wire(ClientIdentity(version: "5.11.1", deviceModel: "t"), FileLog(folder: Folder().url, redactor: Redactor()), nil, FakeNetwork(), anchors: .init()) { _ in }
    var outgoing = Outgoing(url: ServerURL(address)!, method: method, headers: [])
    if let token { outgoing.headers.append(("Authorization", "Bearer \(token)")) }
    if method == "POST" { outgoing.body = Data((form ?? "").utf8) }
    if form != nil { outgoing.headers.append(("Content-Type", "application/x-www-form-urlencoded")) }
    return try await wire.send(outgoing)
  }

  private func me(_ address: String, _ token: String) async throws -> Int { try await send(address + "/api/users/me", "GET", token).code }

  private func decide(_ start: OAuthStart, _ decision: String) async throws -> String {
    guard case let .ready(url) = start else { throw URLError(.badURL) }
    #expect(try await send(url, "GET", nil).code == 200)
    let answer = try await send(url.replacing("/authorize?", with: "/decide?"), "POST", nil, "decision=\(decision)")
    return answer.response.value(forHTTPHeaderField: "Location") ?? ""
  }
}
