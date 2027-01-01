@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// What goes along with requests (Android's `CredentialsTest`, `HttpTransportTest` and `PlacesTest`).
@Suite(.timeLimit(.minutes(1)))
struct CredentialsTests {
  private let folder = Folder()
  private let vault = MemoryVault()
  private let network = FakeNetwork()
  private let now = Shared(Date())
  private var log: FileLog { FileLog(folder: folder.url, redactor: Redactor()) }

  private func wire(_ log: FileLog? = nil) -> Wire {
    Wire(ClientIdentity(version: "0.1.0", deviceModel: "iPhone17,1"), log ?? self.log, nil, network, anchors: .init()) { _ in }
  }

  private func jar() -> ProxyCookies { ProxyCookies(SealedValue(vault, "cookies"), now: { [now] in now.value }) }

  private func send(_ scope: RequestScope, _ server: LocalServer, _ path: String = "/x") async throws {
    _ = try await wire().send(Outgoing(url: ServerURL(server.url(path))!, scope: scope))
  }

  private func sent(_ jar: ProxyCookies, _ server: LocalServer) async throws -> String {
    try await send(RequestScope(server: ServerURL(server.base)!, cookies: jar.epoch()), server)
    return server.requests.last?.cookie ?? "?"
  }

  private func set(_ server: LocalServer, _ cookies: String...) {
    server.set("/x", cookies.reduce(Reply.json("{}")) { $0.with("Set-Cookie", $1) })
  }

  // MARK: Cookies

  @Test func aProxysCookiesAreKeptAcrossRestartsTheServersTokenIsNotAmongThemAndSignOutClearsThem() async throws {
    let server = try await LocalServer()
    set(server, "CF_Authorization=abc; Path=/; Max-Age=3600", "immich_access_token=t; Path=/; Max-Age=3600", "IMMICH_auth=t; Path=/; Max-Age=3600")
    let first = jar()
    _ = try await sent(first, server)
    set(server)
    #expect(try await sent(first, server) == "CF_Authorization=abc")
    #expect(try await sent(jar(), server) == "CF_Authorization=abc")
    try first.clear()
    #expect(try await sent(first, server) == "")
    #expect(try await sent(jar(), server) == "" && vault.names.isEmpty)
  }

  @Test func aCookieIsReplacedAndDroppedWhenItIsOver() async throws {
    let server = try await LocalServer(), jar = jar()
    set(server, "s=1; Path=/; Max-Age=60")
    _ = try await sent(jar, server)
    set(server, "s=2; Path=/; Max-Age=60")
    _ = try await sent(jar, server)
    set(server)
    #expect(try await sent(jar, server) == "s=2")
    now.value += 61
    #expect(try await sent(jar, server) == "")
  }

  @Test func cookiesGoToTheOriginAndPathThatSetThemWhateverDomainTheyName() async throws {
    let server = try await LocalServer(), jar = jar()
    set(server, "s=1; Path=/x; Max-Age=60; Domain=127.0.0.1")
    _ = try await sent(jar, server)
    let url = ServerURL(server.url("/x"))!
    func at(_ url: ServerURL) -> [String] { jar.epoch().load(url).map(\.name) }
    #expect(at(url) == ["s"] && at(url.with(path: "/x/y")) == ["s"])
    set(server, "secure=1; Path=/x; Max-Age=60; Secure")
    _ = try await sent(jar, server)
    #expect(at(url) == ["s"], "plain http carries no secure one")
    var port = url
    port.port += 1
    for other in [port, url.at("127.0.0.1", https: true), url.at("a.127.0.0.1"), url.with(path: "/xy"), url.with(path: "/")] {
      #expect(at(other).isEmpty, "\(other.text)")
    }
  }

  @Test func aCookieThatArrivesAfterTheyWereClearedIsDropped() async throws {
    let server = try await LocalServer(), jar = jar()
    let before = RequestScope(server: ServerURL(server.base)!, cookies: jar.epoch())
    set(server, "proxy=alice; Path=/; Max-Age=60")
    try jar.clear()
    try await send(before, server)
    set(server, "proxy=bob; Path=/; Max-Age=60")
    #expect(try await sent(jar, server) == "")
    set(server)
    #expect(try await sent(jar, server) == "proxy=bob")
    try await send(before, server)
    #expect(server.requests.last?.cookie == "", "and an old request sends none of the new ones")
  }

  @Test func cookiesThatCannotBeRemovedAreSaid() throws {
    vault.fail(delete: .failed(-1))
    #expect(throws: VaultError.self) { try jar().clear() }
  }

  // MARK: Headers

  @Test func whatAUserSetForOneServerIsSentToNoOtherOrigin() async throws {
    let server = try await LocalServer(), other = try await LocalServer()
    let scope = RequestScope(
      server: ServerURL(server.base)!.at("127.0.0.1", user: "u", password: "p"), headers: [CustomHeader("X-Proxy", "s")], token: "token"
    )
    try await send(scope, server)
    #expect(server.requests.last?["X-Proxy"] == "s")
    try await send(scope, other)
    let seen = try #require(other.requests.first)
    #expect(seen["X-Proxy"] == nil && seen["Authorization"] == nil && seen.cookie == "")
  }

  @Test func headersAreFoundByOriginAlsoAfterTheServerMovedToHTTPSAndNeverByALookalike() {
    let ours = [CustomHeader("X-Proxy", "s")]
    let stored = StoredNetwork(headersByOrigin: ["http://nas.lan:80": ours, "https://photos.test:8443": ours])
    for url in ["http://nas.lan/api", "https://nas.lan/api", "https://photos.test:8443/api"] { #expect(stored.headers(for: ServerURL(url)!) == ours, "\(url)") }
    for url in ["http://nas.lan:81/", "https://nas.lan:8443/", "http://photos.test:8443/", "https://photos.test/", "https://demo.opennoodle.de/"] {
      #expect(stored.headers(for: ServerURL(url)!).isEmpty, "\(url)")
    }
  }

  @Test func aHeaderThatCannotBeSentIsLeftOutNotShownInAnError() async throws {
    let server = try await LocalServer()
    let headers = [CustomHeader("X-Bad", "s3crütvalue"), CustomHeader("X Bad", "v"), CustomHeader("X-Line", "a\r\nX-Evil: 1"), CustomHeader("X-Good", "v")]
    try await send(RequestScope(server: ServerURL(server.base)!, headers: headers), server)
    let seen = try #require(server.requests.first)
    #expect(["X-Bad", "X-Line", "X-Evil", "X-Good"].map { seen[$0] } == [nil, nil, nil, "v"])
    let settings = try NetworkSettings(vault)
    try settings.setHeaders("http://a:80", [CustomHeader("X-Bad", "\n"), CustomHeader("X-Good", "v")])
    #expect(settings.state.headersByOrigin["http://a:80"] == [CustomHeader("X-Good", "v")])
    try settings.setHeaders("http://a:80", [])
    #expect(settings.state.headersByOrigin.isEmpty)
  }

  // MARK: Settings and log

  @Test func settingsSurviveARestartAndStartEmptyWhenTheyCannotBeRead() throws {
    let headers = [CustomHeader("X-Key", "hush")]
    let first = try NetworkSettings(vault)
    try first.update {
      $0 = StoredNetwork(lastServer: "https://photos.test", headersByOrigin: ["https://photos.test:443": headers], certificate: ClientCertificate(name: "mine", origin: "https://photos.test:443"), logLevel: .debug)
    }
    #expect(try NetworkSettings(vault).state == first.state)
    var dumped = ""
    dump(first.state, to: &dumped)
    #expect(!"\(first.state)\(first.state.headersByOrigin)\(dumped)".contains("hush"))
    vault.fail(.failed(-1))
    #expect(try NetworkSettings(vault).state == StoredNetwork())
    vault.fail(.locked)
    #expect(throws: VaultError.locked, "an empty start would lose them at the next change") { try NetworkSettings(vault) }
  }

  @Test func theLogsLevelIsTheStoredOneAndAChangeIsKeptAndWorksAtOnce() async throws {
    let log = FileLog(folder: folder.url, redactor: Redactor())
    let book = LogBook(log, try NetworkSettings(vault)) { ["about"] }
    #expect(book.level.value == .info)
    try await book.chooseLevel(.error)
    book.info("t", "quiet")
    book.error("t", "loud")
    #expect(await book.read(limit: 10).map { $0.hasSuffix("t: loud") } == [true])
    #expect(LogBook(log, try NetworkSettings(vault)).level.value == .error)
    let text = String(decoding: await book.export(about: ["first"]), as: UTF8.self)
    #expect(text.hasPrefix("first\nabout\n") && text.contains("t: loud"))
    await book.clear()
    #expect(await book.read(limit: 10).isEmpty)
  }

  @Test func theLogSaysWhatHappenedNotWhereOrWithWhat() async throws {
    let server = try await LocalServer(), log = log, wire = wire(log)
    log.setLevel(.debug)
    server.set("/api/assets/1", .json("{}"))
    let base = ServerURL(server.base)!
    _ = try await wire.send(Outgoing(url: base.appending(["api", "assets", "1"], query: [("key", ["share-key"])])))
    _ = try await wire.send(Outgoing(url: base.appending(["api", "auth", "login"]), method: "POST", body: Data(#"{"password":"hunter2"}"#.utf8)))
    server.stop()
    _ = try? await wire.send(Outgoing(url: base.appending(["api", "x"])))
    let lines = await log.read(limit: 10)
    #expect(lines.count == 3)
    #expect(lines[0].contains("D http: GET /api/assets/1 200"))
    #expect(lines[1].contains("W http: POST /api/auth/login 404"))
    #expect(lines[2].contains("W http: GET /api/x failed after"))
    for secret in ["share-key", "hunter2", "127.0.0.1", "\(server.port)"] { #expect(!lines.joined().contains(secret), "\(secret)") }
  }

  // MARK: Calls

  private func transport(_ server: LocalServer) -> SignInTransport {
    SignInTransport(wire(), network, ServerURL(server.url("/api"))!, headers: [], token: nil, cookies: nil, guardian: .none)
  }

  @Test func everyRequestSaysItIsGallery() async throws {
    let server = try await LocalServer()
    server.set("/api/x", .json("ok"))
    #expect(try await transport(server).execute(ApiRequest(method: "GET", path: ["x"])) == Data("ok".utf8))
    let seen = try #require(server.requests.first)
    #expect(["x-gallery-app", "User-Agent", "deviceModel", "deviceType"].map { seen[$0] } == ["0.1.0", "immich-ios/0.1.0", "iPhone17,1", "iOS"])
    #expect(ClientIdentity(version: "1", deviceModel: "测试").headers[2].1 == "Unknown")
    #expect(ClientIdentity(version: "1", deviceModel: "Xperia™ 1").headers[2].1 == "Xperia 1")
  }

  @Test func pathQueryAndBodyAreSentAsGiven() async throws {
    let server = try await LocalServer()
    server.set("/api/a%20b/c%2Fd", .json("[]", 201))
    _ = try await transport(server).execute(
      ApiRequest(method: "POST", path: ["a b", "c/d"], query: [("q", ["x&y"]), ("n", []), ("l", ["1", "2"])], body: Data(#"{"a":1}"#.utf8))
    )
    let seen = try #require(server.requests.first)
    #expect(seen.method == "POST" && seen.target == "/api/a%20b/c%2Fd?q=x%26y&l=1&l=2" && seen.text == #"{"a":1}"#)
    #expect(seen["Content-Type"] == "application/json")
  }

  @Test func aPOSTWithoutABodyIsSentAndAGETHasNone() async throws {
    let server = try await LocalServer()
    server.set("/api/x", Reply(code: 204))
    _ = try await transport(server).execute(ApiRequest(method: "POST", path: ["x"]))
    _ = try await transport(server).execute(ApiRequest(method: "GET", path: ["x"]))
    #expect(server.requests.map(\.body.count) == [0, 0] && server.requests.map(\.method) == ["POST", "GET"])
    #expect(server.requests[1]["Content-Type"] == nil)
  }

  @Test(arguments: [
    (401, "", "unauthorized"), (403, "{}", "forbidden"), (404, #"{"message":"Not found or no album.read access"}"#, "gone"),
    (404, #"{"message":"Cannot GET /api/x"}"#, "unsupported"), (410, "", "gone"), (400, #"{"message":"Quota has been exceeded!"}"#, "quota"),
    (403, #"{"message":"No","code":"cross_owner_merge_blocked"}"#, "validation(cross_owner_merge_blocked)"),
    (409, #"{"message":"Sure?","code":"cross_owner_merge_confirmation_required"}"#, "validation(cross_owner_merge_confirmation_required)"),
    (403, #"{"message":"No","code":"another"}"#, "forbidden"),
    (507, "", "quota"), (400, #"{"message":["a must be a UUID","b is missing"]}"#, "validation(a must be a UUID\nb is missing)"),
    (413, "<html>too large</html>", "validation(-)"), (502, "<html>", "unreachable"), (500, "{}", "unreachable"),
  ])
  func answersBecomeErrorsAScreenCanName(_ code: Int, _ body: String, _ expected: String) async throws {
    let server = try await LocalServer()
    server.set("/api/x", .json(body, code))
    #expect(await kind { try await transport(server).execute(ApiRequest(method: "GET", path: ["x"])) } == expected)
  }

  @Test func noAnswerIsUnreachableOrOfflineWhenTheDeviceHasNoNetwork() async throws {
    let server = try await LocalServer()
    server.stop()
    #expect(await kind { try await transport(server).execute(ApiRequest(method: "GET", path: ["x"])) } == "unreachable")
    network.place = nil
    #expect(await kind { try await transport(server).execute(ApiRequest(method: "GET", path: ["x"])) } == "offline")
  }

  @Test func cancellingEndsTheRequest() async throws {
    let server = try await LocalServer()
    server.set("/api/slow", .silent)
    let request = Task { await kind { try await transport(server).execute(ApiRequest(method: "GET", path: ["slow"])) } }
    await eventually("sent") { !server.requests.isEmpty }
    request.cancel()
    #expect(await request.value == "CancellationError")
  }

  // MARK: Places

  private let lan = ServerURL("http://nas.lan/api/x")!
  private let open = ServerURL("http://photos.example.org/api/x")!
  private var places: Places { Places(network: network) { _ in [IPAddress("8.8.8.8")!] } }

  private func objection(_ place: String?, _ allowed: Bool, _ url: ServerURL, _ pinned: String? = nil) -> String? {
    kind(places.guardian(place, allowPrivate: allowed).objection(url, pinned.flatMap { IPAddress($0) }))
  }

  @Test func aVerifiedPrivateAddressOnItsOwnNetwork() {
    #expect(objection("home", true, lan) == nil)
    #expect(objection("home", false, lan) == "unverifiedNetwork")
    #expect(objection("home", false, lan, "8.8.8.8") == "unverifiedNetwork", "by its name")
    #expect(objection("home", false, open, "192.168.1.5") == "unverifiedNetwork", "or by what it is")
    #expect(objection("home", false, open) == "unverifiedNetwork", "or as long as nobody looked")
    #expect(objection("home", false, open, "8.8.8.8") == nil)
  }

  @Test func notOnceTheNetworkHasChangedNorWithoutOne() {
    let guardian = places.guardian("home", allowPrivate: true)
    network.place = "cafe"
    #expect(kind(guardian.objection(lan, nil)) == "unreachable" && kind(guardian.answered(lan)) == "unreachable")
    network.place = nil
    #expect(kind(guardian.objection(lan, nil)) == "offline")
    #expect(objection(nil, true, lan) != nil)
    network.place = ""
    #expect(objection("", true, lan) != nil)
  }

  @Test func httpsAndThisDeviceNeedNoNetworkButASession() {
    network.place = nil
    for url in ["https://nas.lan/x", "http://localhost/x", "http://127.0.0.1/x"].compactMap({ ServerURL($0) }) {
      #expect(objection(nil, false, url) == nil, "\(url.text)")
      #expect(kind(places.guardian(nil, allowPrivate: false) { false }.objection(url, nil)) == "unauthorized")
    }
  }

  @Test func aPrivateAddressNamesAServerOnlyTogetherWithItsNetwork() async throws {
    let secure = ServerURL("https://nas.lan/api")!
    #expect(try await places.accountKey(secure, "home") == "https://nas.lan:443")
    #expect(try await places.accountKey(lan, "home") == "http://nas.lan:80 home")
    #expect(try await places.accountKey(lan, nil) == nil)
    #expect(try await places.accountKey(open, "home") == "http://photos.example.org:80")
    #expect(try await places.accountKey(ServerURL("http://localhost:2283/")!, nil) == "http://localhost:2283")
    #expect(places.accountKeysBefore(secure, "home") == ["http://nas.lan:443", "http://nas.lan:443 home", "http://nas.lan:80", "http://nas.lan:80 home"])
    #expect(places.accountKeysBefore(ServerURL("https://nas.lan:8443/api")!, nil) == ["http://nas.lan:8443"])
    #expect(places.accountKeysBefore(lan, "home").isEmpty)
  }

  @Test func whatIsRememberedOfAVerifiedAddress() async throws {
    #expect(places.entry(ServerURL("https://nas.lan/api")!, nil) == "https://nas.lan:443")
    #expect(places.entry(lan, places.place()) == "http://nas.lan:80 home")
    #expect(places.entry(lan, nil) == nil)
    #expect(try await [places.isPrivate(lan), places.isPrivate(open)] == [true, false])
    let nobody = Places(network: network) { _ in throw URLError(.cannotFindHost) }
    #expect(await kind { try await nobody.isPrivate(open) } == "unreachable", "guessed")
    #expect(await kind { try await nobody.pin(open) } == "unreachable")
    let both = Places(network: network) { _ in [IPAddress("8.8.8.8")!, IPAddress("10.0.0.1")!] }
    #expect(await kind { try await both.pin(open) } == "unverifiedNetwork", "one private address among them is enough")
  }

  // MARK: Tailscale

  private let tailnetIP = ServerURL("http://100.101.2.3:2283/api")!
  private let magicName = ServerURL("http://photos.tail1234.ts.net:2283/api")!

  /// A Tailscale address reached through Tailscale is used on any network, as https is; off the tailnet the same address is a
  /// phone network's own (carrier-grade NAT) and private as before.
  @Test func aTailscaleAddressThroughTheTunnelIsNotAskedFor() async throws {
    let tunnel = Places(network: network) { _ in [IPAddress("100.101.2.3")!] }
    network.isOnTailnet = true
    #expect(try await tunnel.isPrivate(tailnetIP) == false)
    #expect(try await tunnel.isPrivate(magicName) == false, "by what its name resolves to")
    #expect(try await tunnel.pin(magicName) == IPAddress("100.101.2.3"))
    network.place = "cafe"
    let guardian = tunnel.guardian("home", allowPrivate: false)
    #expect(kind(guardian.objection(magicName, IPAddress("100.101.2.3"))) == nil, "whatever network lies below")
    #expect(kind(guardian.objection(magicName, nil)) == "unreachable", "not unless it goes to the address looked at")
    #expect(kind(guardian.objection(lan, IPAddress("192.168.1.5"))) == "unreachable")

    network.isOnTailnet = false
    #expect(try await tunnel.isPrivate(tailnetIP) == true)
    #expect(try await tunnel.isPrivate(magicName) == true)
    #expect(await kind { try await tunnel.pin(magicName) } == "unverifiedNetwork")
    #expect(kind(guardian.objection(magicName, IPAddress("100.101.2.3"))) == "unreachable", "the tunnel went down")
  }

  @Test func onlyWhatIsAllTailscaleGoesThroughTheTunnel() async throws {
    network.isOnTailnet = true
    let mixed = Places(network: network) { _ in [IPAddress("100.101.2.3")!, IPAddress("192.168.1.5")!] }
    #expect(try await mixed.isPrivate(magicName) == true)
    let ipv6 = Places(network: network) { _ in [IPAddress("fd7a:115c:a1e0::1")!] }
    #expect(try await ipv6.isPrivate(magicName) == false)
    let otherLocal = Places(network: network) { _ in [IPAddress("fd00::1")!] }
    #expect(try await otherLocal.isPrivate(magicName) == true)
    #expect(try await places.isPrivate(lan) == true, "a name of one network is never Tailscale's")
    #expect(try await places.isPrivate(ServerURL("http://192.168.1.5/api")!) == true)
  }

  @Test func aTailscaleServerKeepsTheKeyItsAccountsWereSavedUnder() async throws {
    let tunnel = Places(network: network) { _ in [IPAddress("100.101.2.3")!] }
    let before = try await tunnel.accountKey(tailnetIP, "home")
    network.isOnTailnet = true
    #expect(try await tunnel.accountKey(tailnetIP, "home") == before)
    #expect(before == "http://100.101.2.3:2283 home")
  }
}
