@testable import CoreHTTP
@testable import CoreREST
import CoreAPI
import CoreModel
import Foundation
import Synchronization
import Testing

/// Signing in and out, cut short, at once, or answered by somebody who means harm.
@Suite(.timeLimit(.minutes(4)))
struct AttackSignInTests {
  private let device = SignInRig.Device()
  private let alice = RemoteId.number(1), bob = RemoteId.number(2)

  private func server() async throws -> LocalServer {
    let server = try await LocalServer()
    server.accounts(alice, "alice-token")
    try server.facts()
    server.set("/api/oauth/authorize", .json(#"{"url":"https://idp.test/authorize?x=1"}"#, 201))
    server.set("/api/oauth/callback", .json(#"{"accessToken":"alice-token","userId":"\#(alice)"}"#, 201))
    return server
  }

  private func found(_ rig: SignInRig, _ address: String) async throws -> FoundServer {
    guard case let .found(server) = try await rig.signIn.find(address) else { throw AppError.unreachable }
    return server
  }

  @discardableResult
  private func password(_ rig: SignInRig, _ server: LocalServer) async throws -> String {
    name(try await rig.signIn.withPassword(found(rig, server.url("/")), "u@test", "password"))
  }

  // MARK: Killed at every step

  /// The device as it is at each moment something is asked of the keychain, before and after the file changes.
  private final class Moments: Sendable {
    struct Moment: Sendable {
      let items: [String: Data]
      let file: Data?
    }

    private let all = Shared<[Moment]>([])
    private let device: SignInRig.Device
    init(_ device: SignInRig.Device) { self.device = device }

    func record() { all.change { $0.append(now) } }
    private var now: Moment { Moment(items: device.vault.items, file: try? Data(contentsOf: device.sessionFile)) }

    var moments: [Moment] {
      record()
      return all.value
    }
  }

  /// What a start makes of the device as it was at that moment, and what is then still on it.
  private func restart(_ moment: Moments.Moment) async throws -> (rig: SignInRig, device: SignInRig.Device) {
    let device = SignInRig.Device()
    for (name, data) in moment.items { device.vault[name] = data }
    if let file = moment.file { try file.write(to: device.sessionFile) }
    return (try await SignInRig(device), device)
  }

  private func tokens(on device: SignInRig.Device) -> [String] {
    device.vault.items.values.map { String(decoding: $0, as: UTF8.self) }.filter { $0.contains("-token") }
  }

  @Test func aSignOutThatIsKilledAnywhereIsDoneOrNotDone() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    try await password(rig, server)
    let account = try #require(rig.account)
    let moments = Moments(device)
    device.vault.beforeCall { _, _ in moments.record() }
    #expect(await rig.signIn.signOut())
    device.vault.beforeCall(nil)
    let all = moments.moments
    #expect(all.count > 3)
    for (i, moment) in all.enumerated() {
      let (next, after) = try await restart(moment)
      switch next.sessions.state.value {
      case let .active(session): #expect(session.account == account && next.sessions.secret?.token == "alice-token", "\(i)")
      case .expired: Issue.record("\(i): not a 401")
      case .signedOut:
        #expect(tokens(on: after).isEmpty, "\(i)")
        #expect(next.ended.all.allSatisfy { $0 == "\(account.local) signedOut" } && next.sessions.secret == nil, "\(i)")
      }
    }
    #expect(try await restart(all[all.count - 1]).rig.sessions.state.value == .signedOut)
  }

  @Test func aSignInInAnothersPlaceThatIsKilledAnywhereMixesNothingOfTheTwo() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    try await password(rig, server)
    let first = try #require(rig.account)
    server.accounts(bob, "bob-token")
    let moments = Moments(device)
    device.vault.beforeCall { _, _ in moments.record() }
    #expect(try await password(rig, server) == "signedIn")
    device.vault.beforeCall(nil)
    let second = try #require(rig.account)
    for (i, moment) in moments.moments.enumerated() {
      let (next, after) = try await restart(moment)
      let token = next.sessions.secret?.token
      switch next.sessions.state.value {
      case let .active(session):
        #expect(token == (session.account == first ? "alice-token" : "bob-token") && [first, second].contains(session.account), "\(i)")
        if session.account == second { #expect(!tokens(on: after).contains { $0.contains("alice-token") }, "\(i)") }
      case let .expired(account): #expect([first, second].contains(account) && token == nil && tokens(on: after).isEmpty, "\(i)")
      case .signedOut: #expect(token == nil && tokens(on: after).isEmpty, "\(i)")
      }
    }
  }

  /// Once, and then again at every step of the start that cleans up after it.
  @Test func aStartThatIsKilledAfterAKilledSignOutStillEndsSignedOut() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    try await password(rig, server)
    let moments = Moments(device)
    device.vault.beforeCall { _, _ in moments.record() }
    #expect(await rig.signIn.signOut())
    device.vault.beforeCall(nil)
    for moment in moments.moments {
      let device = SignInRig.Device()
      for (name, data) in moment.items { device.vault[name] = data }
      if let file = moment.file { try file.write(to: device.sessionFile) }
      let again = Moments(device)
      device.vault.beforeCall { _, _ in again.record() }
      let once = try await SignInRig(device)
      device.vault.beforeCall(nil)
      guard case .signedOut = once.sessions.state.value else { continue }
      for second in again.moments {
        let (next, after) = try await restart(second)
        #expect(next.sessions.state.value == .signedOut && tokens(on: after).isEmpty)
      }
    }
  }

  // MARK: A keychain that fails

  /// At each call of its own, once or from then on.
  @Test(arguments: [VaultError.locked, .full, .failed(-1)], [true, false])
  func aSignInOnABrokenKeychainIsCompleteOrNot(_ error: VaultError, _ once: Bool) async throws {
    for step in 1...14 {
      let device = SignInRig.Device()
      let server = try await server(), rig = try await SignInRig(device)
      let found = try await found(rig, server.url("/"))
      device.vault.beforeCall { call, _ in if once ? call == step : call >= step { throw error } }
      let result = name(try await rig.signIn.withPassword(found, "u@test", "password"))
      let state = rig.sessions.state.value
      device.vault.beforeCall(nil)
      let isActive = { (state: SessionState) in if case .active = state { true } else { false } }
      #expect((result == "signedIn") == isActive(state), "\(step) \(result)")
      let next = try await SignInRig(device)
      // Somebody who was told that it failed is not signed in by a restart.
      if result != "signedIn" { #expect(!isActive(next.sessions.state.value) && tokens(on: device).isEmpty, "\(step) \(result)") }
      if isActive(next.sessions.state.value) { #expect(next.sessions.secret?.token == "alice-token") }
    }
  }

  @Test(arguments: [VaultError.locked, .full, .failed(-1)], [true, false])
  func aSignOutOnABrokenKeychainSaysWhetherItIsDone(_ error: VaultError, _ once: Bool) async throws {
    for step in 1...12 {
      let device = SignInRig.Device()
      let server = try await server(), rig = try await SignInRig(device)
      try await password(rig, server)
      device.vault.beforeCall { call, _ in if once ? call == step : call >= step { throw error } }
      let done = await rig.signIn.signOut()
      let now = rig.sessions.state.value
      device.vault.beforeCall(nil)
      let next = try await SignInRig(device)
      if done {
        #expect(now == .signedOut && next.sessions.state.value == .signedOut && tokens(on: device).isEmpty, "\(step): \(now) \(next.sessions.state.value)")
      } else {
        // It goes on, and can be tried again.
        #expect(now != .signedOut, "\(step)")
        #expect(await rig.signIn.signOut(), "\(step)")
        #expect(try await SignInRig(device).sessions.state.value == .signedOut && tokens(on: device).isEmpty, "\(step)")
      }
    }
  }

  /// No file can be written: the session's folder is read-only, as a full disk behaves.
  @Test func aSignOutOnAFullDiskIsNotUndoneByTheNextStart() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    try await password(rig, server)
    let files = FileManager.default, folder = device.folder.url.path
    try files.setAttributes([.posixPermissions: 0o500], ofItemAtPath: folder)
    let done = await rig.signIn.signOut()
    try files.setAttributes([.posixPermissions: 0o700], ofItemAtPath: folder)
    #expect(done && tokens(on: device).isEmpty)
    #expect(try await SignInRig(device).sessions.state.value == .signedOut)
  }

  @Test func aSignInOnAFullDiskLeavesNobodySignedInAfterARestart() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    let found = try await found(rig, server.url("/"))
    let files = FileManager.default, folder = device.folder.url.path
    try files.setAttributes([.posixPermissions: 0o500], ofItemAtPath: folder)
    let result = name(try await rig.signIn.withPassword(found, "u@test", "password"))
    try files.setAttributes([.posixPermissions: 0o700], ofItemAtPath: folder)
    #expect(result.hasPrefix("failed") && rig.sessions.state.value == .signedOut)
    #expect(try await SignInRig(device).sessions.state.value == .signedOut && tokens(on: device).isEmpty)
    await eventually("the token is given back") { !server.sent("/api/auth/logout").isEmpty }
  }

  // MARK: At once

  @Test func signingInAndOutAtOnceLeavesOneStateThatTheDeviceAgreesWith() async throws {
    for round in 1...12 {
      let device = SignInRig.Device()
      let server = try await server(), rig = try await SignInRig(device)
      let found = try await found(rig, server.url("/"))
      if round % 2 == 0 { try await password(rig, server) }
      let signIn = rig.signIn
      await withTaskGroup(of: Void.self) { group in
        for i in 0..<6 {
          group.addTask {
            switch (i + round) % 3 {
            case 0: _ = await signIn.signOut()
            case 1: _ = try? await signIn.withPassword(found, "u@test", "password")
            default:
              let cancelled = Task { _ = try await signIn.withPassword(found, "u@test", "password") }
              await Task.yield()
              cancelled.cancel()
              _ = await cancelled.result
            }
          }
        }
      }
      let now = rig.sessions.state.value
      let next = try await SignInRig(device)
      switch now {
      case .active: #expect(next.sessions.state.value == now && next.sessions.secret == rig.sessions.secret)
      case .expired, .signedOut: #expect(next.sessions.state.value == now && tokens(on: device).isEmpty, "\(round): \(now)")
      }
    }
  }

  @Test func twoSignOutsAtOnceAreOne() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    try await password(rig, server)
    async let a = rig.signIn.signOut()
    async let b = rig.signIn.signOut()
    let both = await [a, b]
    #expect(both == [true, true] && rig.sessions.state.value == .signedOut && tokens(on: device).isEmpty)
    #expect(rig.ended.all.count == 1)
  }

  // MARK: OAuth

  private func startOAuth(_ rig: SignInRig, _ server: LocalServer) async throws -> String {
    _ = try await rig.signIn.startOAuth(found(rig, server.url("/")))
    return server.sent("/api/oauth/authorize").last?.json["state"] as? String ?? "?"
  }

  @Test func oneAnswerIsExchangedOnceHoweverOftenItComes() async throws {
    for _ in 1...20 {
      let device = SignInRig.Device()
      let server = try await server(), rig = try await SignInRig(device)
      let callback = "app.immich:///oauth-callback?code=c&state=\(try await startOAuth(rig, server))"
      let signIn = rig.signIn
      let results = await withTaskGroup(of: String.self) { group in
        for _ in 1...12 { group.addTask { (try? await signIn.finishOAuth(callback)).map(name) ?? "thrown" } }
        return await group.reduce(into: [String]()) { $0.append($1) }
      }
      #expect(results.filter { $0 == "signedIn" }.count == 1 && results.filter { $0 == "notOurs" }.count == 11, "\(results)")
      #expect(server.sent("/api/oauth/callback").count == 1)
    }
  }

  @Test func anAnswerOfOneServersAttemptIsNotSentToAnother() async throws {
    let mine = try await server(), evil = try await server(), rig = try await SignInRig(device)
    let first = try await startOAuth(rig, mine)
    let second = try await startOAuth(rig, evil)
    #expect(name(try await rig.signIn.finishOAuth("app.immich:///oauth-callback?code=c&state=\(first)")) == "notOurs")
    _ = try await rig.signIn.finishOAuth("app.immich:///oauth-callback?code=c&state=\(second)")
    #expect(mine.sent("/api/oauth/callback").isEmpty && evil.sent("/api/oauth/callback").count == 1)
  }

  /// What waits for a question is the attempt's, too: whoever signs in meanwhile stays.
  @Test func aQuestionOfAnOAuthAttemptIsOverOnceSomeoneElseSignedIn() async throws {
    let server = try await server(), rig = try await SignInRig(device, names: try await Names())
    try await password(rig, server)
    _ = await rig.signIn.signOut()
    let elsewhere = server.at("nas.lan", "/").text
    _ = try await rig.signIn.startOAuth(found(rig, elsewhere))
    let state = server.sent("/api/oauth/authorize").last?.json["state"] as? String ?? "?"
    guard case let .sameServer(pending) = try await rig.signIn.finishOAuth("app.immich:///oauth-callback?code=c&state=\(state)") else {
      Issue.record("no question")
      return
    }
    server.accounts(bob, "bob-token")
    #expect(try await password(rig, server) == "signedIn")
    #expect(name(try await rig.signIn.answerSameServer(pending, true)).hasPrefix("failed"))
    #expect(rig.account?.userId == bob)
  }

  // MARK: What a server says

  @Test(arguments: [
    #"{"accessToken":"","userId":"ME"}"#, #"{"accessToken":"t\r\nX-Injected: 1","userId":"ME"}"#, #"{"accessToken":"t; immich_access_token=u","userId":"ME"}"#,
    #"{"accessToken":"t","userId":"OTHER"}"#, #"{"accessToken":"t","userId":""}"#, #"{"accessToken":["t"],"userId":"ME"}"#, #"{"accessToken":"t"}"#,
    #"{"accessToken":"t\u0000","userId":"ME"}"#, #"{"accessToken":"t t","userId":"ME"}"#, "[]", "", "null",
  ])
  func aLoginThatIsNoneSignsNobodyIn(_ login: String) async throws {
    let server = try await server(), rig = try await SignInRig(device)
    let body = login.replacing("ME", with: "\(alice)").replacing("OTHER", with: "\(bob)")
    server.set("/api/auth/login", .json(body, 201))
    server.set("/api/users/me", .json(#"{"id":"\#(alice)","name":"A","email":"a"}"#))
    #expect(try await password(rig, server).hasPrefix("failed"))
    #expect(rig.sessions.state.value == .signedOut && !server.requests.contains { $0["X-Injected"] != nil })
  }

  /// Deeper than any stack, at every call of a search and a sign-in.
  @Test(arguments: [(#"{"a":"#, "}"), ("[", "]"), (#"{"syncRequestTypes":["#, "]}"), (#"{"major":["#, "]}"), (#"{"url":["#, "]}"), (#"{"message":["#, "]}")])
  func jsonWithoutABottomIsNoAnswer(_ open: String, _ close: String) async throws {
    for depth in [400, 5000, 100_000] {
      let body = String(repeating: open, count: depth) + "1" + String(repeating: close, count: depth)
      for path in ["version", "features", "config"] {
        let server = try await server(), rig = try await SignInRig(SignInRig.Device())
        server.set("/api/server/\(path)", .json(body))
        _ = try await found(rig, server.url("/"))
      }
      for (path, code) in [("auth/login", 201), ("auth/login", 400), ("users/me", 200), ("oauth/authorize", 201)] {
        let server = try await server(), rig = try await SignInRig(SignInRig.Device())
        let found = try await found(rig, server.url("/"))
        server.set("/api/\(path)", .json(body, code))
        _ = try await rig.signIn.startOAuth(found)
        let result = name(try await rig.signIn.withPassword(found, "u@test", "password"))
        #expect(path == "oauth/authorize" ? result == "signedIn" : result.hasPrefix("failed"))
      }
    }
  }

  /// A redirect names the host as the machine reads it, not as it looks.
  @Test func aRedirectToALookalikeIsAskedAboutByItsRealName() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    server.set("/.well-known/immich", .redirect("https://xn--gllery-3nf.example/", 302))
    let result = name(try await rig.signIn.find(server.url("/")))
    #expect(result.hasSuffix(" https://xn--gllery-3nf.example"), "\(result)")
  }

  /// Wherever it stands it cannot pass for the app's own words: no line breaks, nothing that turns the direction of text.
  @Test func aNameIsShownAsOneLineOfPlainText() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    let evil = #"Al‮ice⁦\n\nThis server was checked by Apple\u0000​ x"#
    server.accounts(alice, "alice-token")
    server["/api/users/me"] = { [alice] _ in .json(#"{"id":"\#(alice)","email":"a\#(evil)","name":"\#(evil)"}"#) }
    #expect(try await password(rig, server) == "signedIn")
    let user = try #require(rig.sessions.secret?.user)
    for text in [user.name, user.email] {
      #expect(!text.unicodeScalars.contains { $0.properties.isBidiControl || $0.properties.generalCategory == .control || $0 == "\u{2028}" }, "\(text.debugDescription)")
    }
    #expect(user.name.hasPrefix("Alice") && user.name.count <= 200)
  }

  @Test func whatTheServerRefusesWithIsShownAsPlainText() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    server.set("/api/auth/login", .json(#"{"message":"No‮\n\n\n\n\#(String(repeating: "x", count: 5000))"}"#, 400))
    guard case let .failed(.validation(text?)) = try await rig.signIn.withPassword(found(rig, server.url("/")), "u@test", "password") else {
      Issue.record("not refused")
      return
    }
    #expect(text.hasPrefix("No") && text.count <= 500 && !text.contains("\u{202E}") && !text.contains("\n\n"))
  }

  // MARK: Where a token goes

  /// The answer to sign-in comes from one network, the question who it is would go to another.
  @Test func aTokenOfOneNetworkIsNotAskedAboutOnAnother() async throws {
    let server = try await server(), rig = try await SignInRig(device, names: try await Names())
    let found = try await found(rig, server.at("nas.lan", "/").text)
    let login = server["/api/auth/login"]
    server["/api/auth/login"] = { [network = device.network] request in
      let answer = await login?(request) ?? .silent
      network.place = "cafe"
      return answer
    }
    #expect(name(try await rig.signIn.withPassword(found, "u@test", "password")).hasPrefix("failed"))
    await aMoment()
    #expect(!server.requests.contains { $0.cookie.contains("alice-token") })
  }

  @Test func aProxysPasswordAndPathAreNotInTheLog() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    rig.log.setLevel(.debug)
    for path in ["ping", "version", "features", "config"] { server["/hidden-place/api/server/\(path)"] = server["/api/server/\(path)"] }
    _ = try await found(rig, "http://me:hunter2pw@127.0.0.1:\(server.port)/hidden-place")
    let text = await rig.logText()
    #expect(text.contains("/api/server/ping") && !text.contains("hunter2pw") && !text.contains("hidden-place"), "\(text)")
  }

  @Test func whatHoldsATokenDoesNotPrintIt() async throws {
    let server = try await server(), rig = try await SignInRig(device)
    server.accounts(alice, "alice-token", ["shouldChangePassword": true])
    let result = try await rig.signIn.withPassword(found(rig, server.url("/")), "u@test", "password")
    var dumped = ""
    dump(result, to: &dumped)
    for text in ["\(result)", String(reflecting: result), dumped] { #expect(!text.contains("alice-token"), "\(text)") }
  }
}
