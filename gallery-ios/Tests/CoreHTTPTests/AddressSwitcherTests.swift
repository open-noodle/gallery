@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Security
import Synchronization
import Testing

/// Android's `AddressSwitcherTest`: `auth.service_test.dart` (setOpenApiServiceEndpoint), `external_endpoints_test.dart`,
/// `external_network_preference_test.dart`, with the rules for what may be sent where.
@Suite(.timeLimit(.minutes(2)))
struct AddressSwitcherTests {
  final class FakeWifi: WifiName {
    private let state = Mutex<(name: String?, asked: Int)>(("Home", 0))
    var name: String? {
      get { state.withLock { $0.name } }
      set { state.withLock { $0.name = newValue } }
    }

    var asked: Int {
      get { state.withLock { $0.asked } }
      set { state.withLock { $0.asked = newValue } }
    }

    /// Where iOS never calls back.
    let silent = Latch()
    private let quiet = Mutex(false)
    var isSilent: Bool {
      get { quiet.withLock { $0 } }
      set { quiet.withLock { $0 = newValue } }
    }

    func read() async -> String? {
      if isSilent { await silent.wait() }
      return state.withLock { state in
        state.asked += 1
        return state.name
      }
    }
  }

  /// Where the sign-in was is `rig.server`; `lan` is at home, `first` and `second` elsewhere.
  final class Switching: Sendable {
    let vault = MemoryVault()
    let settings: NetworkSettings
    let rig: ConnectionRig
    let first: LocalServer
    let second: LocalServer
    let wifi = FakeWifi()
    private let current = Mutex<AddressSwitcher?>(nil)
    private let waited = Mutex<[Duration]>([])
    /// The pauses between retries, as asked for; each lasts a moment.
    var pauses: [Duration] { waited.withLock { $0 } }

    var lan: LocalServer { rig.other }
    var servers: [LocalServer] { [rig.server, rig.other, first, second] }
    var switcher: AddressSwitcher { current.withLock { $0! } }
    var endpoint: String? { rig.sessions.secret?.endpoint }

    init(
      anchors: [SecCertificate] = [], headers: (@Sendable (ServerURL) -> [CustomHeader])? = nil,
      resolve: @escaping Resolve = { _ in [IPAddress("127.0.0.1")!] }
    ) async throws {
      let settings = try NetworkSettings(vault)
      self.settings = settings
      rig = try await ConnectionRig(anchors: anchors, resolve: resolve, hooks: [clearAddresses(settings)], headersFor: headers)
      first = try await LocalServer()
      second = try await LocalServer()
      for server in servers {
        server.me("a-token", rig.alice)
        server.set("/api/x", .json("{}"))
      }
    }

    deinit {
      first.stop()
      second.stop()
    }

    @discardableResult
    func start(_ endpoint: ServerURL? = nil) async throws -> Session {
      let session = try await rig.signIn(nil, endpoint)
      open()
      return session
    }

    /// Another process.
    func open() {
      let made = AddressSwitcher(
        rig.sessions, rig.connection, settings, rig.network, foreground: rig.foreground, wifi: wifi, redactor: rig.redactor,
        log: rig.log, pauses: (.milliseconds(200), .seconds(1)),
        pause: { [weak self] pause in
          self?.waited.withLock { $0.append(pause) }
          try? await Task.sleep(for: .milliseconds(20))
        }
      )
      current.withLock { $0 = made }
    }

    func on() async {
      await switcher.disclose()
      await switcher.setEnabled(true)
    }

    @discardableResult
    func add(_ server: LocalServer) async -> Int {
      let id = await switcher.addExternal(server.base)!
      await switcher.check(id, yes: nil)
      return id
    }

    @discardableResult
    func local(_ address: String, yes: Bool = true) async -> Int {
      await switcher.setWifi("Home")
      let id = await switcher.setLocal(address)!
      await switcher.check(id, yes: nil)
      if yes, check(id).isQuestion { await switcher.check(id, yes: check(id)) }
      return id
    }

    func check(_ id: Int) -> AddressCheck { switcher.checks.value[id] ?? .unchecked }

    func ask(_ id: Int) async -> AddressCheck {
      await switcher.check(id, yes: nil)
      return check(id)
    }

    var stored: StoredAddresses { settings.state.addresses }

    /// Once the screen has it.
    func shown() async -> AddressSettings {
      let stored = stored
      func shown(_ one: StoredAddress) -> KnownAddress { KnownAddress(id: one.id, address: AddressSwitcher.parse(one.address)!.forDisplay) }
      let wanted = AddressSettings(
        enabled: stored.enabled, disclosed: stored.disclosed, wifi: stored.wifi, local: stored.local.map(shown), external: stored.external.map(shown)
      )
      await eventually("shown") { switcher.settings.value == wanted }
      return switcher.settings.value
    }

    func refuse(_ server: LocalServer) { server.set("/api/users/me", .json(#"{"message":"Invalid user token"}"#, 401)) }

    /// What a server got that is secret.
    func secrets(_ server: LocalServer) -> [String] { rig.secrets(at: server) }
  }

  private func shown(_ server: LocalServer) -> String { server.base }

  // MARK: What Flutter's tests say

  @Test func offNothingIsAskedNotEvenTheNameOfTheWifi() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.switcher.disclose()
    it.wifi.asked = 0
    #expect(await it.switcher.choose() == false)
    #expect(it.wifi.asked == 0)
    #expect(it.endpoint == it.rig.server.endpoint.text)
  }

  @Test func theNameOfTheWifiIsNotReadBeforeTheUserAgreedToIt() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.switcher.setEnabled(true)
    it.wifi.asked = 0
    #expect(await it.switcher.choose() == false)
    #expect(await it.switcher.useCurrent() == false)
    #expect(it.wifi.asked == 0)
    #expect(it.endpoint == it.rig.server.endpoint.text)
  }

  @Test func onTheWifiWithThatNameTheLocalAddressIsUsed() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.on()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.lan.endpoint.text)
    #expect(it.rig.connection.link.value?.address == it.lan.base)
  }

  @Test func onAnotherWifiOrNoneTheFirstOfTheOthersIsUsed() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.add(it.second)
    await it.on()
    for name in ["Café", nil] {
      it.wifi.name = name
      #expect(await it.switcher.choose())
      #expect(it.endpoint == it.first.endpoint.text)
    }
  }

  @Test func oneThatFailsHoweverIsPassedOver() async throws {
    let it = try await Switching()
    try await it.start()
    let ids = [await it.add(it.first), await it.add(it.second)]
    it.wifi.name = "Café"
    await it.on()
    let failures: [(String, () -> Void)] = [
      ("an error", { it.first.set("/api/users/me", .json("{}", 503)) }),
      ("a page", { it.first.set("/api/users/me", .page()) }),
      ("another's", { it.first.me("a-token", it.rig.bob) }),
      ("gone", { it.first.stop() }),
    ]
    for (what, fail) in failures {
      fail()
      #expect(await it.switcher.choose(), "\(what)")
      #expect(it.endpoint == it.second.endpoint.text, "\(what)")
      #expect(it.check(ids[0]) == (what == "another's" ? .anotherServer : .unreachable), "\(what)")
      // Back to the first, which is tried first.
      if what != "gone" {
        it.first.me("a-token", it.rig.alice)
        #expect(await it.switcher.choose())
      }
    }
  }

  @Test func whereTheLocalAddressDoesNotAnswerOneOfTheOthersDoes() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.on()
    it.lan.stop()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.first.endpoint.text)
  }

  @Test func whereNoneAnswersItStaysWhereItIs() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.on()
    #expect(await it.switcher.choose())
    for server in it.servers { server.set("/api/users/me", .json("{}", 503)) }
    #expect(await it.switcher.choose() == false)
    #expect(it.endpoint == it.lan.endpoint.text)
  }

  @Test func noNameThatWasSetIsNotTheNameOfNoWifi() async throws {
    let it = try await Switching()
    try await it.start()
    let id = await it.switcher.setLocal(it.lan.base)!
    await it.switcher.check(id, yes: nil)
    await it.add(it.first)
    await it.on()
    it.wifi.name = nil
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.first.endpoint.text)
  }

  @Test func whatAnAddressIs() {
    let cases: [(String, String?)] = [
      ("https://photos.example.com", "https://photos.example.com"),
      ("http://192.168.1.2:2283", "http://192.168.1.2:2283"),
      ("https://photos.example.com/gallery/api", "https://photos.example.com/gallery"),
      ("http://[::1]:2283", "http://[::1]:2283"),
      ("  https://photos.example.com  ", "https://photos.example.com"),
      ("https://me:secret@photos.example.com", "https://photos.example.com"),
      // As at sign-in, a host alone is meant as https.
      ("photos.example.com", "https://photos.example.com"),
      ("photos.example.com:2283/x", "https://photos.example.com:2283/x"),
      ("", nil), ("  ", nil), ("https://", nil), ("/gallery", nil), ("https:///gallery", nil), ("ftp://photos.example.com", nil),
      ("mailto:a@b", nil), ("a b", nil), ("me:secret@photos.example.com", nil), ("https://x/\(String(repeating: "y", count: 2_000))", nil),
    ]
    for (text, shown) in cases { #expect(AddressSwitcher.parse(text)?.forDisplay == shown, "\(text)") }
  }

  @Test func anAddressIsKeptWhetherItAnswersOrNotInItsOrderAcrossARestart() async throws {
    let it = try await Switching()
    try await it.start()
    let gonePort = it.second.port
    let gone = await it.switcher.addExternal("https://gone.test:\(gonePort)")!
    let there = await it.add(it.first)
    let third = await it.switcher.addExternal(" https://photos.example.com/x ")!
    it.second.stop()
    await it.switcher.check(gone, yes: nil)
    #expect(await it.switcher.addExternal("ftp://x") == nil)
    #expect(it.check(there) == .works)
    #expect(await it.switcher.setLocal("http://nas.lan") != nil)
    await it.switcher.moveExternal(third, to: 0)
    await it.switcher.moveExternal(there, to: 9)
    let kept = await it.shown()
    #expect(kept.external.map(\.address) == ["https://photos.example.com/x", "https://gone.test:\(gonePort)", it.first.base])
    let again = try NetworkSettings(it.vault).state.addresses
    #expect(again.external.map(\.id) == kept.external.map(\.id))
    it.open()
    #expect(await it.shown() == kept)
    #expect(it.switcher.checks.value.isEmpty, "nothing is known of them after a restart")
    await it.switcher.removeExternal(gone)
    #expect(await it.shown().external.map(\.id) == [third, there])
  }

  @Test func itIsKeptBeforeItsCheckEnds() async throws {
    let it = try await Switching()
    try await it.start()
    let answer = Latch()
    it.first["/api/server/ping"] = { _ in
      await answer.wait()
      return .json(#"{"res":"pong"}"#)
    }
    let id = await it.switcher.addExternal(it.first.base)!
    let checking = Task { await it.switcher.check(id, yes: nil) }
    await eventually("asked") { it.check(id) == .checking && !it.first.requests.isEmpty }
    #expect(it.stored.external.map(\.id) == [id])
    answer.open()
    await checking.value
    #expect(it.check(id) == .works)
  }

  @Test func aLateAnswerSaysNothingAboutAnotherAddressNorAboutOneThatIsGone() async throws {
    let it = try await Switching()
    try await it.start()
    let answer = Latch()
    it.first["/api/server/ping"] = { _ in
      await answer.wait()
      return .json("{}", 500)
    }
    let id = await it.switcher.addExternal(it.first.base)!
    let removed = await it.switcher.addExternal("http://localhost:\(it.first.port)")!
    let checking = [id, removed].map { one in Task { await it.switcher.check(one, yes: nil) } }
    await eventually("asked") { it.first.paths.filter { $0 == "/api/server/ping" }.count == 2 }
    #expect(await it.switcher.changeExternal(id, it.second.base))
    #expect(it.check(id) == .unchecked)
    await it.switcher.check(id, yes: nil)
    #expect(it.check(id) == .works)
    await it.switcher.removeExternal(removed)
    answer.open()
    for task in checking { await task.value }
    #expect(it.switcher.checks.value == [id: .works])
    #expect(await it.switcher.changeExternal(id, "nonsense here") == false, "no address")
    #expect(await it.switcher.changeExternal(removed, it.second.base) == false, "gone")
  }

  @Test func ofTwoChecksTheNewerOneCounts() async throws {
    let it = try await Switching()
    try await it.start()
    let answer = Latch(), asked = Shared(0)
    it.first["/api/server/ping"] = { _ in
      asked.value += 1
      if asked.value == 1 {
        await answer.wait()
        return .json("{}", 500)
      }
      return .json(#"{"res":"pong"}"#)
    }
    let id = await it.switcher.addExternal(it.first.base)!
    let older = Task { await it.switcher.check(id, yes: nil) }
    await eventually("asked") { asked.value == 1 }
    await it.switcher.check(id, yes: nil)
    answer.open()
    await older.value
    #expect(it.check(id) == .works)
  }

  // MARK: What may be sent where

  @Test func aWifiWithTheRightNameProvesNothingAndNothingIsSentToAPlainAddressOnANetworkThatIsNew() async throws {
    let it = try await Switching(headers: { $0.host == "nas.lan" ? [CustomHeader("X-Proxy", "secret")] : [] })
    try await it.start()
    let home = it.lan.at("nas.lan", "")
    let id = await it.local(home.text)
    #expect(it.check(id) == .works)
    await it.add(it.first)
    await it.on()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.lan.at("nas.lan").text)
    await aMoment()
    it.rig.network.place = "somebody else's"
    it.lan.forget()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.first.endpoint.text)
    #expect(it.secrets(it.lan).isEmpty)
    #expect(it.lan.paths.allSatisfy { $0 == "/api/server/ping" })
    #expect(it.check(id) == .newNetwork)
    // Back home.
    it.rig.network.place = "home"
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.lan.at("nas.lan").text)
  }

  @Test func onANewNetworkTheUsersCheckMakesItUsableThere() async throws {
    let it = try await Switching()
    try await it.start()
    let home = it.lan.at("nas.lan", "")
    let id = await it.local(home.text)
    it.rig.network.moveTo("work")
    guard case let .plainHTTP(server) = await it.ask(id) else {
      Issue.record("no question: \(it.check(id))")
      return
    }
    #expect(server == home.inASCII)
    await it.switcher.check(id, yes: it.check(id))
    #expect(it.check(id) == .works)
    await it.on()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.lan.at("nas.lan").text)
  }

  @Test func beforePlainHTTPIsUsedTheUserIsWarnedAndNothingAtAllWasSent() async throws {
    let it = try await Switching(headers: { $0.host == "nas.lan" ? [CustomHeader("X-Proxy", "secret")] : [] })
    try await it.start()
    let home = it.lan.at("nas.lan", "")
    let id = await it.switcher.addExternal(home.text)!
    #expect(await it.ask(id) == .plainHTTP(server: home.inASCII))
    #expect(it.lan.paths.isEmpty)
    await it.on()
    _ = await it.switcher.choose()
    #expect(it.lan.paths.isEmpty, "nor by itself")
    await it.switcher.check(id, yes: .plainHTTP(server: ""))
    #expect(it.check(id) == .works)
  }

  @Test func oneThatWasOnlyTypedIsAskedByItselfOverHTTPSWhichProvesWhoAnswers() async throws {
    let identity = try TestIdentity.make("server", hosts: ["photos.test"])
    let it = try await Switching(anchors: [identity.certificate])
    let secure = try await LocalServer(identity: identity)
    defer { secure.stop() }
    secure.me("a-token", it.rig.alice)
    try await it.start()
    let address = "https://photos.test:\(secure.port)"
    let id = await it.switcher.addExternal(address)!
    await it.on()
    it.wifi.name = "Café"
    await eventually("moved") { it.endpoint == "\(address)/api" }
    #expect(secure.paths.contains("/.well-known/immich"))
    await eventually("told") { it.check(id) == .works }
    #expect(it.stored.external.first?.endpoint == "\(address)/api")
    // Another's server: nothing becomes of it.
    secure.me("a-token", it.rig.bob)
    let mistaken = await it.switcher.addExternal("\(address)/other")!
    #expect(await it.ask(mistaken) == .notAServer)
  }

  @Test func anotherAccountsServerIsNeverUsed() async throws {
    let it = try await Switching()
    try await it.start()
    it.first.me("a-token", it.rig.bob)
    let id = await it.add(it.first)
    #expect(it.check(id) == .anotherServer)
    await it.on()
    _ = await it.switcher.choose()
    #expect(it.endpoint == it.rig.server.endpoint.text)
    it.refuse(it.first)
    #expect(await it.ask(id) == .anotherServer)
  }

  @Test func whereAnAddressSendsIsAskedFirstAndGetsNothingOfAnybodys() async throws {
    let it = try await Switching()
    try await it.start()
    for path in ["/.well-known/immich", "/api/server/ping"] { it.first.set(path, .redirect(it.second.url("/login?x=1"))) }
    let id = await it.switcher.addExternal(it.first.base)!
    let question = await it.ask(id)
    #expect(question == .redirect(from: it.first.base, to: it.second.base))
    #expect(it.secrets(it.second).isEmpty)
    await it.switcher.check(id, yes: .redirect(from: it.first.base, to: it.lan.base))
    #expect(it.check(id) == question, "a question nobody asked")
    await it.switcher.changeExternal(id, it.lan.base)
    await it.switcher.check(id, yes: question)
    #expect(await it.shown().external.first?.address == it.lan.base, "an answer about what was there before")
    await it.switcher.changeExternal(id, it.first.base)
    #expect(await it.ask(id) == question)
    await it.switcher.check(id, yes: question)
    #expect(it.check(id) == .works)
    #expect(await it.shown().external.first?.address == it.second.base)
  }

  @Test func theHeadersOfOneAddressAreNotAnothers() async throws {
    let origin = Shared("")
    let it = try await Switching(headers: { $0.origin == origin.value ? [CustomHeader("X-Proxy", "secret")] : [] })
    origin.value = ServerURL(it.first.base)!.origin
    try await it.start()
    let ids = [await it.add(it.first), await it.add(it.second)]
    #expect(!it.first.requests.isEmpty && it.first.requests.allSatisfy { $0["X-Proxy"] == "secret" })
    #expect(it.second.requests.allSatisfy { $0["X-Proxy"] == nil })
    #expect(ids.map(it.switcher.originOf) == [ServerURL(it.first.base)!.origin, ServerURL(it.second.base)!.origin])
  }

  @Test func aPasswordInAnAddressIsKeptAndNeitherShownNorLogged() async throws {
    let it = try await Switching()
    try await it.start()
    let text = ServerURL(it.first.base)!.at("127.0.0.1", user: "me", password: "hunter2").text
    let id = await it.switcher.addExternal(text)!
    #expect(await it.ask(id) == .works)
    #expect(Set(it.first.requests.map { $0["Authorization"] }) == ["Basic bWU6aHVudGVyMg=="])
    let shown = try #require(await it.shown().external.first?.address)
    #expect(!shown.contains("hunter2"))
    #expect(await it.switcher.changeExternal(id, shown), "what is shown, saved again, changes nothing")
    #expect(it.stored.external.first?.address == text)
    await it.on()
    it.wifi.name = "Café with a name"
    #expect(await it.switcher.choose())
    it.rig.log.write(.error, "x", "failed at \(text) and \(it.first.endpoint.text)", nil)
    await eventually("logged") { await it.rig.log.read(limit: 1_000).joined().contains("failed at") }
    let logged = await it.rig.log.read(limit: 1_000).joined(separator: "\n")
    for secret in ["hunter2", "Café with a name", "Home", "a-token"] { #expect(!logged.contains(secret), "\(secret)") }
    #expect(logged.contains("number 1 of the others"))
  }

  // MARK: The session's

  @Test func signingOutForgetsItAllTheServersEndOfTheSessionDoesNot() async throws {
    let it = try await Switching()
    let session = try await it.start()
    await it.local(it.lan.base)
    let id = await it.add(it.first)
    await it.on()
    await it.rig.sessions.onUnauthorized(session, fromVerifiedServer: true)
    await eventually("expired") { it.rig.sessions.active == nil }
    #expect(it.stored.external.map(\.id) == [id])
    #expect(it.stored.disclosed)
    let again = try await it.rig.signIn(nil, it.second.endpoint)
    _ = await it.switcher.choose()
    #expect(it.endpoint == it.second.endpoint.text, "not confirmed in this session, and not https")
    await it.switcher.check(id, yes: nil)
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.first.endpoint.text)
    #expect(it.rig.sessions.active?.session == again)
    try await it.rig.sessions.signOut()
    #expect(it.stored == StoredAddresses())
    #expect(await it.shown() == AddressSettings())
  }

  @Test func anotherAccountGetsNoneOfIt() async throws {
    let it = try await Switching()
    try await it.start()
    await it.add(it.first)
    await it.on()
    it.second.me("b-token", it.rig.bob)
    try await it.rig.signIn(it.rig.bob, it.second.endpoint, token: "b-token")
    #expect(it.stored.external.isEmpty)
    #expect(!it.stored.disclosed)
  }

  @Test func whereTheSignInWasIsTheLastToBeTriedAndWhereTurningItOffLeadsBackTo() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.on()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.lan.endpoint.text)
    it.wifi.name = "Café"
    it.first.stop()
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.rig.server.endpoint.text)
    it.wifi.name = "Home"
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.lan.endpoint.text)
    await it.switcher.setEnabled(false)
    #expect(it.endpoint == it.rig.server.endpoint.text)
    // Turned on at another address, it still knows.
    await it.switcher.setEnabled(true)
    await eventually("local") { it.endpoint == it.lan.endpoint.text }
    await it.switcher.setEnabled(false)
    await it.switcher.setEnabled(true)
    await eventually("local") { it.endpoint == it.lan.endpoint.text }
    #expect(it.stored.home == it.rig.server.endpoint.text)
  }

  @Test func theWifiAndTheAddressInUseBecomeTheLocalOnes() async throws {
    let it = try await Switching()
    try await it.start()
    await it.switcher.disclose()
    it.wifi.name = "Cabin"
    #expect(await it.switcher.useCurrent())
    let local = await it.shown().local
    #expect(await it.shown().wifi == "Cabin" && local?.address == it.rig.server.base)
    it.wifi.name = nil
    #expect(await it.switcher.useCurrent() == false, "the name cannot be read")
    #expect(await it.shown().wifi == "Cabin" && it.switcher.settings.value.local == local)
    await it.switcher.setEnabled(true)
    it.wifi.name = "Cabin"
    #expect(await it.switcher.choose())
    #expect(it.endpoint == it.rig.server.endpoint.text)
    #expect(await it.switcher.setLocal(nil) == nil)
    #expect(await it.shown().local == nil)
    await it.switcher.setWifi("  ")
    #expect(await it.shown().wifi == nil)
  }

  // MARK: When

  @Test func itLooksWhenTheProcessStartsWithoutAScreenWhenTheNetworkChangesAndWhenAScreenComesUp() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.on()
    await eventually("turned on") { it.endpoint == it.lan.endpoint.text }
    it.wifi.name = "Café"
    it.rig.network.moveTo("café")
    await eventually("another network") { it.endpoint == it.first.endpoint.text }
    it.wifi.name = "Home"
    it.rig.foreground.set(true)
    await eventually("in front") { it.endpoint == it.lan.endpoint.text }
    it.rig.foreground.set(false)
    it.wifi.name = "Café"
    it.open()
    await eventually("a new process") { it.endpoint == it.first.endpoint.text }
  }

  @Test func itLooksWhenTheAddressInUseStopsAnsweringAndTheRestOfTheAppGoesOnThere() async throws {
    let it = try await Switching()
    try await it.start()
    let ids = [await it.add(it.first), await it.add(it.second)]
    it.wifi.name = "Café"
    it.rig.foreground.set(true)
    await it.on()
    await eventually("first") { it.endpoint == it.first.endpoint.text && it.rig.connection.link.value?.state == .reachable }
    it.first.stop()
    _ = await it.rig.connection.check()
    await eventually("second") { it.endpoint == it.second.endpoint.text && it.rig.connection.link.value?.state == .reachable }
    #expect(it.check(ids[0]) == .unreachable)
    #expect(it.rig.connection.link.value?.address == it.second.base)
  }

  /// Android's: each pause twice the one before, up to the longest; without a screen it stops.
  @Test func whileTheAddressInUseDoesNotAnswerItLooksLessAndLessOftenAndNotAtAllWithoutAScreen() async throws {
    let it = try await Switching()
    try await it.start()
    await it.add(it.first)
    it.wifi.name = "Café"
    it.rig.foreground.set(true)
    await it.on()
    await eventually("first") { it.endpoint == it.first.endpoint.text && it.rig.connection.link.value?.state == .reachable }
    it.first.stop()
    it.rig.server.set("/api/server/ping", .json("{}", 503))
    it.rig.server.set("/api/users/me", .json("{}", 503))
    _ = await it.rig.connection.check()
    await eventually("five pauses") { it.pauses.count >= 5 }
    #expect(Array(it.pauses.prefix(5)) == [.milliseconds(200), .milliseconds(400), .milliseconds(800), .seconds(1), .seconds(1)])
    it.rig.foreground.set(false)
    await aMoment()
    let behind = it.pauses.count
    await aMoment()
    #expect(it.pauses.count == behind)
  }

  @Test func withoutANetworkNobodyIsAsked() async throws {
    let it = try await Switching()
    try await it.start()
    await it.add(it.first)
    await it.on()
    await eventually("first") { it.endpoint == it.first.endpoint.text && it.rig.connection.link.value?.state == .reachable }
    it.rig.network.place = nil
    it.first.forget()
    #expect(await it.switcher.choose() == false)
    #expect(it.first.paths.isEmpty)
  }

  @Test func aSessionThatEndsWhileItIsLookingIsNotMoved() async throws {
    let it = try await Switching()
    try await it.start()
    await it.add(it.first)
    let reached = Latch(), answer = Latch()
    let alice = it.rig.alice
    it.first["/api/users/me"] = { _ in
      reached.open()
      await answer.wait()
      return .json(#"{"id":"\#(alice.userId)","email":"x","name":"x"}"#)
    }
    await it.on()
    await reached.wait()
    let next = try await it.rig.signIn(nil, it.second.endpoint)
    answer.open()
    await aMoment()
    #expect(it.endpoint == it.second.endpoint.text)
    #expect(it.rig.sessions.active?.session == next)
  }

  @Test func settingsOfBeforeSayNothingOfAddresses() throws {
    let vault = MemoryVault()
    try vault.write(NetworkSettings.name, Data(#"{"lastServer":"https://x","headersByOrigin":{},"logLevel":0}"#.utf8))
    let settings = try NetworkSettings(vault)
    #expect(settings.state.addresses == StoredAddresses())
    #expect(settings.state.lastServer == "https://x")
  }

  @Test func whereTheNameOfAPlainAddressCannotBeLookedUpItsCheckAsksTheUserAgain() async throws {
    let found = Mutex(true)
    let it = try await Switching(resolve: { host in
      guard host != "home.example" || found.withLock({ $0 }) else { throw URLError(.cannotFindHost) }
      return [IPAddress(host == "home.example" ? "192.168.1.10" : "127.0.0.1")!]
    })
    try await it.start()
    let home = it.lan.at("home.example", "")
    let id = await it.local(home.text)
    #expect(it.check(id) == .works)
    it.rig.network.moveTo("café")
    found.withLock { $0 = false }
    it.lan.forget()
    #expect(await it.ask(id) == .plainHTTP(server: home.inASCII))
    #expect(it.secrets(it.lan).isEmpty)
  }

  @Test func anAddressInUseThatThisNetworkMayNotUseIsLookedForAgain() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.at("nas.lan", "").text)
    await it.add(it.first)
    it.rig.foreground.set(true)
    await it.on()
    await eventually("home") { it.endpoint == it.lan.at("nas.lan").text }
    for server in [it.first, it.rig.server] { server.set("/api/users/me", .json("{}", 503)) }
    it.wifi.name = "Café"
    it.rig.network.moveTo("café")
    _ = await it.rig.connection.check()
    await eventually("not here") { it.rig.connection.link.value?.unverifiedNetwork != nil }
    it.first.me("a-token", it.rig.alice)
    await eventually("first") { it.endpoint == it.first.endpoint.text }
  }

  @Test func whatWasSaidOfAnAddressIsNotSaidOfTheNextSessionsAddress() async throws {
    let it = try await Switching()
    try await it.start()
    let id = await it.add(it.first)
    #expect(it.check(id) == .works)
    try await it.rig.sessions.signOut()
    try await it.rig.signIn()
    await it.switcher.disclose()
    #expect(await it.switcher.useCurrent())
    let local = try #require(it.stored.local)
    #expect(local.id == id, "the same number again")
    await eventually("forgotten") { it.check(local.id) == .unchecked }
  }

  @Test func aNewPasswordForAProxyIsKeptTheSameAddressRetypedKeepsTheOld() async throws {
    let it = try await Switching()
    try await it.start()
    let at = it.lan.at("nas.lan", "")
    let old = at.at("nas.lan", user: "me", password: "old").text
    let id = try #require(await it.switcher.setLocal(old))
    #expect(await it.switcher.setLocal(at.text) == id)
    #expect(it.stored.local?.address.contains("old") == true, "shown without it, saved as shown")
    let new = at.at("nas.lan", user: "me", password: "new").text
    #expect(await it.switcher.setLocal(new) != nil)
    #expect(it.stored.local?.address.contains("new") == true)
    let other = try #require(await it.switcher.addExternal(old))
    #expect(await it.switcher.changeExternal(other, new))
    #expect(it.stored.external.first?.address.contains("new") == true)
  }

  @Test func addressesSavedWithFewerFieldsStillOpen() throws {
    let vault = MemoryVault()
    let saved = #"{"lastServer":"https://x","headersByOrigin":{},"logLevel":0,"addresses":{"enabled":true,"external":[{"id":3,"address":"https://y"}]}}"#
    try vault.write(NetworkSettings.name, Data(saved.utf8))
    let settings = try NetworkSettings(vault)
    #expect(settings.state.lastServer == "https://x")
    #expect(settings.state.addresses.enabled)
    #expect(settings.state.addresses.external.map(\.address) == ["https://y"])
    #expect(settings.state.addresses.nextId == StoredAddresses().nextId)
  }

  /// Signing out does not wait for an address that is slow to answer, and its late answer brings nothing back.
  @Test func signingOutWhileItAsksASlowAddressEndsAtOnce() async throws {
    let it = try await Switching()
    try await it.start()
    await it.add(it.first)
    it.wifi.name = "Café"
    let reached = Latch(), answer = Latch()
    let alice = it.rig.alice
    it.first["/api/users/me"] = { _ in
      reached.open()
      await answer.wait()
      return .json(#"{"id":"\#(alice.userId)","email":"x","name":"x"}"#)
    }
    await it.on()
    await reached.wait()
    let out = ContinuousClock.now
    try await it.rig.sessions.signOut()
    #expect(ContinuousClock.now - out < .milliseconds(1500))
    answer.open()
    await aMoment()
    #expect(it.rig.sessions.active == nil)
    #expect(it.endpoint == nil)
    #expect(it.stored.all.isEmpty)
  }

  /// Android's `collectLatest`: a new network calls off the look under way, which neither moves nor holds up the new one.
  @Test func aNetworkThatChangesWhileItLooksIsLookedAtAtOnce() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    await it.add(it.second)
    it.wifi.name = "Café"
    let reached = Latch(), answer = Latch()
    let alice = it.rig.alice
    it.first["/api/users/me"] = { _ in
      reached.open()
      await answer.wait()
      return .json(#"{"id":"\#(alice.userId)","email":"x","name":"x"}"#)
    }
    it.second.forget()
    await it.on()
    await reached.wait()
    let changed = ContinuousClock.now
    it.wifi.name = "Home"
    it.rig.network.moveTo("home")
    await eventually("at home", within: 2.5) { it.endpoint == it.lan.endpoint.text }
    #expect(ContinuousClock.now - changed < .milliseconds(1500))
    answer.open()
    await aMoment()
    #expect(it.endpoint == it.lan.endpoint.text)
    #expect(it.second.sent("/api/users/me").isEmpty)
  }

  /// Android's `AndroidWifi.PATIENCE`: where the system does not say the name of the Wi-Fi, it is as if there were none.
  @Test func aWifiThatDoesNotSayItsNameHoldsNothingUp() async throws {
    let it = try await Switching()
    try await it.start()
    await it.local(it.lan.base)
    await it.add(it.first)
    it.wifi.isSilent = true
    await it.on()
    await eventually("elsewhere", within: 2.5) { it.endpoint == it.first.endpoint.text }
    let off = ContinuousClock.now
    await it.switcher.setEnabled(false)
    #expect(ContinuousClock.now - off < .milliseconds(1500))
    #expect(it.endpoint == it.rig.server.endpoint.text)
    it.wifi.silent.open()
  }

  @Test func aLookThatWasCalledOffNeitherMovesNorSaysAnything() async throws {
    let it = try await Switching()
    try await it.start()
    let ids = [await it.add(it.first), await it.add(it.second)]
    it.wifi.name = "Café"
    it.rig.foreground.set(true)
    await it.on()
    await eventually("first") { it.endpoint == it.first.endpoint.text && it.rig.connection.link.value?.state == .reachable }
    let reached = Latch(), answer = Latch()
    let alice = it.rig.alice
    it.first["/api/users/me"] = { _ in
      reached.open()
      await answer.wait()
      return .json(#"{"id":"\#(alice.userId)","email":"x","name":"x"}"#)
    }
    it.first.set("/api/server/ping", .json("{}", 503))
    it.second.forget()
    _ = await it.rig.connection.check()
    // The retry is asking the first one when the address in use answers again.
    await reached.wait()
    it.first.set("/api/server/ping", .json(#"{"res":"pong"}"#))
    _ = await it.rig.connection.check()
    await eventually("back") { it.rig.connection.link.value?.isAvailable == true }
    answer.open()
    await aMoment()
    #expect(it.endpoint == it.first.endpoint.text)
    #expect(it.second.sent("/api/users/me").isEmpty)
    #expect(it.check(ids[0]) == .works)
  }

  @Test func whatCouldNotBeSavedIsNotSaidToBe() async throws {
    let it = try await Switching()
    try await it.start()
    let kept = try #require(await it.switcher.addExternal(it.first.base))
    it.vault.fail(write: .full)
    #expect(await it.switcher.addExternal(it.second.base) == nil)
    #expect(await it.switcher.setLocal(it.lan.base) == nil)
    #expect(await it.switcher.changeExternal(kept, it.second.base) == false)
    it.vault.fail(nil)
    #expect(it.stored.external.map(\.address) == [it.first.base])
    #expect(it.stored.local == nil)
  }
}
