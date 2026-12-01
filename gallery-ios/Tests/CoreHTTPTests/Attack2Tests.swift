@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization
import Testing

/// The second round: what was beside the fixes of the first.
@Suite(.timeLimit(.minutes(3)))
struct Attack2Tests {
  // MARK: 401

  /// A gateway that numbers what it answers, as `X-Correlation-ID` too, refuses everything; the server answers a ping to anyone.
  @Test func aGatewayThatRefusesEverythingEndsNoSessionHoweverItNumbersItsAnswers() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    for path in ["/api/x", "/api/users/me", "/api/server/ping"] { rig.server.set(path, .json(#"{"message":"Unauthorized"}"#, 401)) }
    #expect(await rig.get(of: session) == "unauthorized")
    await eventually("asked") { !rig.server.sent("/api/users/me").isEmpty }
    await aMoment()
    #expect(rig.sessions.state.value == .active(session))
    rig.server.set("/api/server/ping", .json(#"{"res":"pong"}"#))
    _ = await rig.connection.check()
    _ = await rig.get(of: session)
    await eventually("the server's own ends it") { rig.sessions.state.value == .expired(rig.alice) }
  }

  /// A proxy that takes the number away leaves the server's own words.
  @Test func aProxyThatStripsHeadersDoesNotHideThatTheSessionIsOver() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    let refusal = Reply(code: 401, headers: [("Content-Type", "application/json")], body: Data(#"{"message":"Invalid user token"}"#.utf8))
    rig.server.set("/api/x", refusal)
    rig.server.set("/api/users/me", refusal)
    _ = await rig.get(of: session)
    await eventually("ended") { rig.sessions.state.value == .expired(rig.alice) }
  }

  /// The account's server moved meanwhile: what the old address says ends nothing.
  @Test func a401OfTheAddressBeforeDoesNotEndTheSession() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn()
    let asked = Latch(), hold = Latch()
    rig.server.set("/api/x", .json(#"{"message":"x"}"#, 401))
    rig.server["/api/users/me"] = { _ in
      asked.open()
      await hold.wait()
      return .json(#"{"message":"Invalid user token"}"#, 401)
    }
    _ = await rig.get(of: session)
    await asked.wait()
    let other = rig.other.endpoint
    try await rig.sessions.update(session) { $0.endpoint = other.text }
    hold.open()
    await aMoment()
    #expect(rig.sessions.state.value == .active(session))
  }

  // MARK: Waiting

  /// Each would ask for itself, one after the other, three seconds each.
  @Test func aServerThatDoesNotSayWhoseItIsIsNotAskedOnceForEveryRequest() async throws {
    let rig = try await ConnectionRig()
    let session = try await rig.signIn(on: nil)
    rig.server.set("/api/users/me", .json("{}", 500).after(0.2))
    await withTaskGroup(of: Void.self) { group in
      for _ in 1...30 { group.addTask { _ = await rig.get(of: session) } }
    }
    #expect((1...3).contains(rig.server.sent("/api/users/me").count), "\(rig.server.sent("/api/users/me").count)")
  }

  /// What the link says is what is known, whoever came last.
  @Test func theLinkNeverStaysBehindWhatIsKnown() async throws {
    let rig = try await ConnectionRig()
    _ = try await rig.signIn()
    let reach = try #require(rig.connection.reach)
    for _ in 1...400 {
      await withTaskGroup(of: Void.self) { group in
        for i in 0..<8 { group.addTask { i % 2 == 0 ? reach.answered() : reach.failed() } }
      }
      let (known, shown) = (reach.server, rig.connection.link.value?.state)
      #expect(shown == known)
      if shown != known { break }
    }
  }

  // MARK: The certificate

  private func name(_ identity: SecIdentity?) -> String? {
    guard let identity else { return nil }
    var certificate: SecCertificate?
    SecIdentityCopyCertificate(identity, &certificate)
    return certificate.flatMap { SecCertificateCopySubjectSummary($0) as String? }
  }

  /// Asked for one server's while another's is being imported: who waits must look again whose it is.
  @Test func aServerThatIsAskedForWhileAnothersIsImportedIsNotShownThatOne() async throws {
    for _ in 1...5 {
      let vault = MemoryVault()
      let settings = try NetworkSettings(vault)
      #expect(try ClientCertificates(vault, settings).importFile("https://a.test:443", TestIdentity.alice.pkcs12, TestIdentity.password))
      let certificates = ClientCertificates(vault, settings)
      let opening = Latch(), go = DispatchSemaphore(value: 0)
      vault.beforeCall { _, what in
        guard what == "read certificate", !opening.isOpen else { return }
        opening.open()
        go.wait()
      }
      let shown = Events()
      DispatchQueue.global().async { _ = certificates.identity("a.test", 443) }
      await opening.wait()
      // They have seen that it is theirs, and wait for it to be opened.
      for _ in 1...20 {
        Thread.detachNewThread { [name = name(_:)] in
          shown.add(name(certificates.identity("a.test", 443)) ?? "none")
        }
      }
      try await Task.sleep(for: .milliseconds(50))
      let imported = Latch()
      Thread.detachNewThread {
        _ = try? certificates.importFile("https://b.test:443", TestIdentity.bob.pkcs12, TestIdentity.password)
        imported.open()
      }
      try await Task.sleep(for: .milliseconds(50))
      go.signal()
      await imported.wait()
      await eventually("all answered") { shown.all.count == 20 }
      #expect(!shown.all.contains("bob"), "\(shown.all)")
    }
  }

  // MARK: Cookies

  /// nginx takes a line of 8 KB; with more every request is refused until the next sign-out.
  @Test func theCookieLineFitsIntoWhatServersTake() async throws {
    let rig = try await ConnectionRig(cookies: ProxyCookies(MemoryVault()))
    let session = try await rig.signIn()
    rig.server["/api/x"] = { _ in .json("{}").with("Set-Cookie", "c\(UUID().uuidString)=\(String(repeating: "x", count: 60)); Path=/") }
    for _ in 1...110 { _ = await rig.get(of: session) }
    #expect("Cookie: \(rig.server.requests.last?.cookie ?? "")".utf8.count < 8_000)
  }

  // MARK: The log and what is shown

  @Test func aMessageOfMegabytesIsCutOff() async throws {
    let folder = Folder()
    let log = FileLog(folder: folder.url, redactor: Redactor(), maxBytes: 100_000)
    log.error("x", String(repeating: "word ", count: 2_000_000))
    log.error("x", "after")
    let text = String(decoding: await log.export(about: []), as: UTF8.self)
    #expect(text.utf8.count < 100_000 && text.contains("after"))
  }

  /// Marks above and below one letter reach over everything around it.
  @Test func marksDoNotPileUp() {
    let pile = "a" + String(repeating: "\u{0301}\u{0321}\u{20DD}", count: 100) + "b"
    for text in [ServerText.line(pile), ServerText.lines(pile) ?? "", ServerText.clean(pile, limit: 2000, keeps: 2)] {
      #expect(text.unicodeScalars.count < 12 && text.hasSuffix("b"), "\(text.unicodeScalars.count)")
    }
    for text in ["e\u{0301}", "ก็้", "שָׁ", "ཧྐྵྨླྺྼྻྂ", "👩‍👩‍👧", "❤️"] { #expect(ServerText.line(text) == text, "\(text)") }
  }

  // MARK: What URLSession repeats by itself

  /// On Wi-Fi nothing that goes over plain http may be repeated over the phone network, or over somebody's hotspot.
  @Test func whatIsSentOverPlainHTTPStaysOnTheKindOfNetworkItsServerWasVerifiedOn() async throws {
    let rig = try await ConnectionRig()
    let home = rig.server.at("nas.lan")
    func request(_ url: ServerURL) throws -> URLRequest {
      let outgoing = Outgoing(url: url, scope: RequestScope(server: url, token: "t"))
      return rig.wire.confined(try rig.wire.request(outgoing).0, outgoing, to: rig.network.use)
    }
    rig.network.use = NetworkUse(isCellular: false, isExpensive: false, isConstrained: false)
    let quiet = try request(home)
    #expect(!quiet.allowsCellularAccess && !quiet.allowsExpensiveNetworkAccess && !quiet.allowsConstrainedNetworkAccess)
    rig.network.use = NetworkUse(isCellular: true, isExpensive: true, isConstrained: true)
    let phone = try request(home)
    #expect(phone.allowsCellularAccess && phone.allowsExpensiveNetworkAccess && phone.allowsConstrainedNetworkAccess)
    // https proves who answers, and this device is always the same.
    rig.network.use = NetworkUse(isCellular: false, isExpensive: false, isConstrained: false)
    for url in [home.at("nas.lan", https: true), rig.server.endpoint] { #expect(try request(url).allowsCellularAccess) }
  }

  @Test func everyKindOfRequestIsConfined() async throws {
    let rig = try await ConnectionRig(configure: { $0.protocolClasses = [Watched.self] + ($0.protocolClasses ?? []) })
    rig.network.use = NetworkUse(isCellular: false, isExpensive: false, isConstrained: false)
    let session = try await rig.signIn(nil, rig.server.at("nas.lan"))
    _ = await rig.get(of: session)
    _ = try? await rig.connection.media(session, ["x"])
    _ = try? await rig.connection.openSocket(session, ["socket.io"])
    _ = try? await rig.connection.stream(session, ApiRequest(method: "POST", path: ["x"], body: Data()), accept: "x")
    let seen = Watched.seen.value.filter { $0.url?.port == Int(rig.server.port) }
    #expect(Set(seen.compactMap { $0.url?.path }) == ["/api/x", "/api/socket.io"], "\(seen)")
    #expect(seen.allSatisfy { !$0.allowsCellularAccess && !$0.allowsExpensiveNetworkAccess }, "\(seen)")
  }

  /// Sees what a session is about to send, and sends nothing itself.
  private final class Watched: URLProtocol {
    static let seen = Shared<[URLRequest]>([])

    override class func canInit(with request: URLRequest) -> Bool {
      seen.change { $0.append(request) }
      return false
    }
  }

  // MARK: Media

  /// The server names the address, and this device would ask it: not a machine beside it that the server itself cannot reach.
  @Test func mediaOfAPublicServerIsNotFetchedFromThisDeviceOrItsNetwork() async throws {
    let rig = try await ConnectionRig(resolve: { host in [IPAddress(host.hasPrefix("lan") ? "192.168.1.1" : "203.0.113.7")!] })
    // Over plain http too, where a machine beside the device could be meant.
    let session = try await rig.signIn(nil, rig.server.at("photos.example"))
    rig.other.set("/photo", .json("x"))
    for host in ["127.0.0.1", "lan.example", "router", "localhost"] {
      rig.server.set("/api/photo", .redirect(rig.other.at(host, "/photo").text, 302))
      _ = try? await rig.connection.media(session, ["photo"])
      #expect(rig.other.requests.isEmpty, "\(host)")
    }
    rig.server.set("/api/photo", .redirect(rig.other.at("bucket.example", "/photo").text, 302))
    #expect(try await rig.connection.media(session, ["photo"]).code == 200)
  }

  // MARK: The way out

  /// Whatever cannot be removed, the rest is.
  @Test func clearingTheAppGoesOnAfterWhatFails() throws {
    struct Broken: SecretVault {
      func read(_: String) throws -> Data? { nil }
      func write(_: String, _: Data) throws {}
      func delete(_: String) throws {}
      func wipe() throws { throw VaultError.failed(-34018) }
    }
    let folder = Folder(), files = FileManager.default
    let first = folder.url.appendingPathComponent("a"), second = folder.url.appendingPathComponent("b")
    for one in [first, second] {
      try files.createDirectory(at: one.appendingPathComponent("inside"), withIntermediateDirectories: true)
      try Data("x".utf8).write(to: one.appendingPathComponent("file"))
    }
    try files.setAttributes([.posixPermissions: 0o500], ofItemAtPath: first.path)
    #expect(throws: (any Error).self) { try InstallMarker.clear(Broken(), folders: [first, second]) }
    try files.setAttributes([.posixPermissions: 0o700], ofItemAtPath: first.path)
    #expect(try files.contentsOfDirectory(atPath: second.path).isEmpty)
  }
}
