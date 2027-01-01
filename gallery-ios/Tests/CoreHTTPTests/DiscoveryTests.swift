@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// Android's `DiscoveryTest`: what `mobile/test/services/api.service_test.dart` (v4.0) and `auth.service_test.dart`
/// (validateServerUrl) check, and more.
@Suite(.timeLimit(.minutes(1)))
struct DiscoveryTests {
  private let folder = Folder()
  private let headers = Shared<[CustomHeader]>([])

  private func wire(_ identities: (any ClientIdentities)? = nil, _ anchors: [SecCertificate] = [], _ names: Names? = nil) -> Wire {
    Wire(
      ClientIdentity(version: "1", deviceModel: "m"), FileLog(folder: folder.url, redactor: Redactor()), identities, FakeNetwork(),
      anchors: .init(certificates: anchors)
    ) { names?.apply($0) }
  }

  private func resolve(
    _ url: ServerURL, _ wire: Wire? = nil, localNetwork: LocalNetwork = LocalNetwork(), deadline: Double = 5
  ) async throws -> String {
    let found = try await Discovery(wire ?? self.wire(), localNetwork: localNetwork, deadline: deadline) { [headers] _ in
      headers.value
    }.resolve(ServerAddress(url: url))
    return switch found {
    case let .found(url): "found \(url.text)"
    case let .elsewhere(url): "elsewhere \(url.text)"
    case .unreachable: "unreachable"
    case .localNetworkDenied: "localNetworkDenied"
    case .handshake: "handshake"
    case .notAServer: "notAServer"
    }
  }

  private func at(_ server: LocalServer, _ path: String = "/") -> ServerURL { ServerURL(server.url(path))! }

  @Test func theAPIIsFoundWithoutAWellKnownFileWithOneAndWhenItWasTyped() async throws {
    let server = try await LocalServer()
    #expect(try await resolve(at(server)) == "found \(server.url("/api"))")
    #expect(try await resolve(at(server, "/api")) == "found \(server.url("/api"))")
    server.set("/.well-known/immich", .json(#"{"api":{"endpoint":"/api"}}"#))
    #expect(try await resolve(at(server)) == "found \(server.url("/api"))")
  }

  @Test func aWellKnownFileMayNameAPathOfTheServer() async throws {
    let server = try await LocalServer()
    server["/api/server/ping"] = nil
    server.set("/photos/api/server/ping", .json(#"{"res":"pong"}"#))
    server.set("/.well-known/immich", .json(#"{"api":{"endpoint":"/photos/api"}}"#))
    #expect(try await resolve(at(server)) == "found \(server.url("/photos/api"))")
  }

  @Test func anotherServerInAWellKnownFileIsTheUsersToConfirmAndIsToldNothing() async throws {
    let server = try await LocalServer(), other = try await LocalServer()
    headers.value = [CustomHeader("X-Secret", "s")]
    server.set("/.well-known/immich", .json(#"{"api":{"endpoint":"http://x:y@127.0.0.1:\#(other.port)/api"}}"#))
    #expect(try await resolve(at(server).at("127.0.0.1", user: "me", password: "pw")) == "elsewhere \(other.url("/api"))")
    let asked = try #require(other.requests.first)
    #expect(other.paths == ["/api/server/ping"])
    #expect(asked["X-Secret"] == nil && asked["Authorization"] == nil && asked.cookie == "")
    other["/api/server/ping"] = nil
    #expect(try await resolve(at(server)) == "notAServer", "nor is it offered when it is none")
  }

  @Test(arguments: ["//evil.test/api", "/\\\\evil.test/api", "@evil.test/api", "/../../x", "javascript:1", "ftp://evil.test/"])
  func anOddEndpointGoesNowhereElse(_ endpoint: String) async throws {
    let server = try await LocalServer()
    let names = try await Names()
    let text = String(decoding: try JSONEncoder().encode(["api": ["endpoint": endpoint]]), as: UTF8.self)
    server.set("/.well-known/immich", .json(text))
    _ = try await resolve(at(server).at("photos.test", user: "me", password: "pw"), wire(nil, [], names))
    #expect(Set(names.asked).isSubset(of: ["photos.test:\(server.port)", "evil.test:443", "javascript:1"]))
    #expect(server.requests.allSatisfy { $0["Host"] == "photos.test:\(server.port)" })
  }

  @Test func aServerWithHTTPSNeverSendsToOneWithout() async throws {
    let identity = try TestIdentity.make("server", hosts: ["localhost"])
    let secure = try await LocalServer(identity: identity), other = try await LocalServer()
    let wire = wire(nil, [identity.certificate])
    let typed = at(secure).at("localhost", user: "u", password: "p")
    secure.set("/.well-known/immich", .json(#"{"api":{"endpoint":"\#(other.url("/api"))"}}"#))
    #expect(try await resolve(typed, wire).hasPrefix("found"), "it is asked itself")
    secure.set("/.well-known/immich", .redirect(other.url("/.well-known/immich")))
    #expect(try await resolve(typed, wire) == "notAServer")
    #expect(other.requests.isEmpty)
  }

  @Test func aProxysPasswordGoesToItsOwnServerAndStaysWithIt() async throws {
    let server = try await LocalServer()
    server.set("/.well-known/immich", .json(#"{"api":{"endpoint":"/api"}}"#))
    #expect(try await resolve(at(server).at("127.0.0.1", user: "me", password: "pw")) == "found http://me:pw@127.0.0.1:\(server.port)/api")
    #expect(server.requests.allSatisfy { $0["Authorization"] == "Basic bWU6cHc=" })
  }

  @Test func customHeadersAreOnEveryRequestOfTheSearch() async throws {
    let server = try await LocalServer()
    headers.value = [CustomHeader("CF-Access-Client-Id", "abc")]
    server.set("/.well-known/immich", .json(#"{"api":{"endpoint":"/api"}}"#))
    _ = try await resolve(at(server))
    #expect(server.requests.map { $0["CF-Access-Client-Id"] } == ["abc", "abc"])
  }

  @Test func httpBecomesHTTPSWhenTheServerSendsToTheSameAddressOverHTTPS() async throws {
    let front = try await LocalServer()
    front.set("/.well-known/immich", .redirect("https://127.0.0.1:\(front.port)/.well-known/immich"))
    // The secure one is on another port here, so there is nothing to find; that it is asked is what counts.
    #expect(["unreachable", "handshake"].contains(try await resolve(at(front))))
    #expect(front.sent("/.well-known/immich").count == 1 && front.sent("/api/server/ping").isEmpty)
  }

  @Test func aRedirectToAnotherServerIsReportedAndNothingIsSentThere() async throws {
    let server = try await LocalServer(), other = try await LocalServer()
    headers.value = [CustomHeader("X-Secret", "s")]
    server.set("/.well-known/immich", .redirect(other.url("/.well-known/immich")))
    #expect(try await resolve(at(server)) == "elsewhere \(other.url("/.well-known/immich"))")
    server["/.well-known/immich"] = nil
    server.set("/api/server/ping", .redirect(other.url("/login"), 302))
    #expect(try await resolve(at(server)) == "elsewhere \(other.url("/login"))")
    #expect(other.requests.isEmpty)
    server.set("/api/server/ping", .redirect("app.immich://x", 302))
    #expect(try await resolve(at(server)) == "notAServer")
  }

  @Test func aCaptivePortalsPageIsNotAServerForEitherQuestion() async throws {
    let server = try await LocalServer()
    server.set("/.well-known/immich", .page())
    for answer in [Reply.page(), .json(#"{"res":"hello"}"#), .json("\"pong\"")] {
      server.set("/api/server/ping", answer)
      #expect(try await resolve(at(server)) == "notAServer")
    }
  }

  @Test func aServerThatIsDownOrWhoseProxySaysSoIsUnreachable() async throws {
    let server = try await LocalServer()
    server.set("/api/server/ping", .json("{}", 502))
    #expect(try await resolve(at(server)) == "unreachable")
    server.stop()
    let closed = FakeLocalNetwork(.closed)
    #expect(try await resolve(at(server), localNetwork: closed.it) == "unreachable")
    #expect(closed.watched == 0, "that the local network is denied is asked only where it can be why")
  }

  @Test func aCertificateNobodyVouchesForIsNamedAsSuch() async throws {
    let secure = try await LocalServer(identity: try TestIdentity.make("server", hosts: ["localhost"]))
    #expect(try await resolve(at(secure)) == "handshake")
    let wrongName = try TestIdentity.make("server", hosts: ["elsewhere.test"])
    let other = try await LocalServer(identity: wrongName)
    #expect(try await resolve(at(other), wire(nil, [wrongName.certificate])) == "handshake", "nor one for another name")
    #expect(secure.requests.isEmpty && other.requests.isEmpty)
  }

  /// Given a server with plain http only, when its address is typed without a scheme, then https is tried first and fails,
  /// and the server is found over http, for the sign-in form to warn about. With https typed, or with a password in the
  /// address, plain http is never tried.
  @Test func anAddressTypedWithoutASchemeIsTriedOverHTTPWhenHTTPSFails() async throws {
    let server = try await LocalServer()
    let typed = "127.0.0.1:\(server.port)"
    let found = try await Discovery(wire()) { _ in [] }.resolve(try #require(ServerAddress.parse(typed)))
    guard case let .found(endpoint) = found else { Issue.record("not found: \(found)"); return }
    #expect(endpoint.text == "http://127.0.0.1:\(server.port)/api" && !endpoint.isHTTPS)
    let asked = server.requests.count
    let typedSecure = try await Discovery(wire()) { _ in [] }.resolve(try #require(ServerAddress.parse("https://" + typed)))
    #expect({ if case .found = typedSecure { false } else { true } }(), "https typed is https only")
    let withPassword = try await Discovery(wire()) { _ in [] }.resolve(try #require(ServerAddress.parse("me:pw@" + typed)))
    #expect({ if case .found = withPassword { false } else { true } }(), "a password typed goes over https only")
    #expect(server.requests.count == asked, "neither reached the plain server")
  }

  /// Five seconds in the app; here one and a half, the time the trickle needs for two bytes.
  @Test func aServerThatTricklesIsGivenUpAtTheDeadline() async throws {
    let server = try await LocalServer()
    server.set("/.well-known/immich", .trickling(#"{"api":{"endpoint":"/api"}}"#))
    let start = ContinuousClock.now
    #expect(try await resolve(at(server), deadline: 1.5) == "unreachable")
    #expect(ContinuousClock.now - start < .seconds(3.5))
  }

  // MARK: Client certificates

  @Test func aServerThatWantsACertificateGetsTheOneThatWasChosenAsSoonAsItWasChosen() async throws {
    let identity = try TestIdentity.make("server", hosts: ["localhost"]), user = try TestIdentity.make("alice")
    let secure = try await LocalServer(identity: identity, requiresClient: true)
    let elsewhere = try await LocalServer(identity: identity, requiresClient: true)
    let vault = MemoryVault()
    let settings = try NetworkSettings(vault)
    let certificates = ClientCertificates(vault, settings)
    let wire = wire(certificates, [identity.certificate])
    let connections = DeviceConnectionSettings(settings, certificates, Redactor(), reconnect: wire.reconnect)
    #expect(try await resolve(at(secure), wire) == "handshake")
    #expect(secure.requests.isEmpty, "the server saw nothing")
    let origin = try #require(connections.originOf(secure.base))
    #expect(try await connections.importCertificate(origin, pkcs12: user.pkcs12, password: "wrong") == false)
    #expect(try await connections.importCertificate(origin, pkcs12: Data("no file".utf8), password: "") == false)
    #expect(connections.certificate.value == nil)
    #expect(try await connections.importCertificate(origin, pkcs12: user.pkcs12, password: TestIdentity.password))
    #expect(connections.certificate.value == ClientCertificate(name: "alice", origin: origin))
    #expect(try await resolve(at(secure), wire) == "found \(secure.url("/api"))")
    #expect(secure.requests.first?.certificates == ["alice"])
    #expect(try await resolve(at(elsewhere), wire) == "handshake", "another server that asks is shown none")
    // After a restart.
    let again = ClientCertificates(vault, try NetworkSettings(vault))
    #expect(try await resolve(at(secure), self.wire(again, [identity.certificate])) == "found \(secure.url("/api"))")
    try await connections.removeCertificate()
    #expect(try await resolve(at(secure), wire) == "handshake", "removed again")
    #expect(!vault.names.contains(ClientCertificates.name) && connections.certificate.value == nil)
    let stored = StoredNetwork(certificate: ClientCertificate(name: "mine", origin: "https://nas.lan:443"))
    #expect([("nas.lan", 443), ("nas.lan", 8443), ("evil.test", 443), ("a.nas.lan", 443)].map { stored.certificateIsFor($0.0, $0.1) } == [true, false, false, false])
    #expect(!StoredNetwork(certificate: ClientCertificate(name: "mine", origin: "")).certificateIsFor("nas.lan", 443))
  }
}
