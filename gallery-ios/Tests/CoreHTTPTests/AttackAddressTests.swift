@testable import CoreHTTP
import CoreAPI
import CoreModel
import Foundation
import Testing

/// Addresses made to be read one way by the app and another way by whatever connects.
@Suite(.timeLimit(.minutes(3)))
struct AttackAddressTests {
  static let tricks = [
    "http://good.test@evil.test/", "http://good.test:80@evil.test/", "http://good.test%40evil.test/", "http://good.test\\@evil.test/",
    "http://good.test\\.evil.test/", "http://good.test/\\evil.test", "http://evil.test#@good.test/", "http://evil.test?@good.test/",
    "http://good.test;evil.test/", "http://good.test\t.evil.test/", "http://good.test\n.evil.test/", "http://good.test\u{0}.evil.test/",
    "http://good.test\r\nX-A: b/", "http://good.test%2Eevil.test/", "http://good.test%00.evil.test/", "http://good%E3%80%82test/",
    "http://good\u{3002}test/", "http://good\u{FF0E}test/", "http://\u{FF47}ood.test/", "http://goo\u{AD}d.test/", "http://good\u{200B}.test/",
    "http://fa\u{DF}.test/", "http://g\u{43E}\u{43E}d.test/", "http://GOOD.TEST./", "http://good.test../", "http://.good.test/",
    "http://good..test/", "http://[::1%25lo0]/", "http://[fe80::1%25en0]/", "http://[::ffff:8.8.8.8]/", "http://[::FFFF:0808:0808]/",
    "http://[v1.x]/", "http://::1/", "http://0x7f.0.0.1/", "http://2130706433/", "http://127.1/", "http://8.8.8.8./",
    "http://8.8.8.8%2F/", "http://good.test:0/", "http://good.test:65536/", "http://good.test:99999999999999999999/", "http://good.test:-1/",
    "http://good.test:+80/", "http://good.test:\u{FF18}\u{FF10}/", "http://good.test:80:81/", "http://good.test: 80/", "http:good.test",
    "http:/good.test", "http:///good.test/", "http:\\\\good.test\\", "//good.test/", "file://good.test/", "javascript://good.test/%0aalert(1)",
    "http://\(String(repeating: "a", count: 64)).test/", "http://\(String(repeating: "a.", count: 124))test/",
    "http://\(String(repeating: "a.", count: 4000))test/", "http://xn--/", "http://xn--a/", "http://xn--good-/", "http://good.test/../../evil",
    "http://good.test/%2e%2e/%2e%2e/", "http://good.test/.%2e/", "http://good.test/a;b=c/..;/d", "http://user:p%40ss@good.test/",
    "http://us%0d%0aX-A:er@good.test/", "http://%00:%00@good.test/",
  ]

  /// What is read is where the request goes, and what is shown.
  @Test(arguments: tricks)
  func anAddressMeansOneThing(_ text: String) async throws {
    guard let url = ServerURL(text) else { return }
    let rig = try await ConnectionRig()
    _ = try? await rig.wire.send(Outgoing(url: url.clean.with(path: "/x"), deadline: 5))
    // One IPv4 address in two forms is one machine.
    let host = url.host.hasPrefix("::ffff:") ? "8.8.8.8" : IPAddress(url.host).map { $0.isIPv4 ? url.host : "v6" } ?? url.host
    #expect(Set(rig.names.asked).isSubset(of: ["\(host):\(url.port)"]), "\(text) went to \(rig.names.asked)")
    #expect(ServerURL(url.text) == url && ServerURL(url.forDisplay)?.origin == url.origin, "\(text) is shown as \(url.forDisplay)")
    #expect(url.host.utf8.allSatisfy { $0 > 0x20 && $0 < 0x7F } && !url.text.contains { $0.isWhitespace })
  }

  /// A host that takes no connection is not waited for.
  private func finished(_ work: @escaping @Sendable () async -> Answer?) async {
    let done = Latch()
    let task = Task {
      _ = await work()
      done.open()
    }
    await done.wait(3)
    task.cancel()
  }

  static let locations = [
    "http://evil.test/", "https://evil.test/", "//evil.test/", "///evil.test/", "\\\\evil.test/", "/\\evil.test/", "http:/evil.test/",
    "http:evil.test", "http://nas.lan@evil.test/", "http://nas.lan:80@evil.test/", "http://nas.lan\\@evil.test/", "http://nas.lan.evil.test/",
    "//nas.lan@evil.test/", "http://u:p@nas.lan:PORT/", "//nas.lan:PORT/", "https://nas.lan/", "HTTP://NAS.LAN:PORT/", "http://nas.lan./",
    "http://127.0.0.1:PORT/", "http://[::1]:PORT/", "ftp://evil.test/", "data:text/plain,x", "javascript:x", "tel:1", "noodle-gallery-preview://x",
    "app.immich:///oauth-callback", " ", "?x", "#x", ".", "..", "/api/x", "x", "%2F%2Fevil.test",
  ]

  @Test(arguments: locations)
  func aLocationTakesNothingSecretAnywhere(_ location: String) async throws {
    for code in [301, 302, 303, 307, 308] {
      let rig = try await ConnectionRig()
      rig.headers.value = [CustomHeader("X-Proxy", "proxysecret")]
      let session = try await rig.signIn(nil, rig.server.at("nas.lan").at("nas.lan", user: "u", password: "p"))
      rig.server.set("/api/hop", .redirect(location.replacing("PORT", with: "\(rig.other.port)"), code))
      for method in ["GET", "POST", "DELETE"] { _ = await rig.call(method, "hop", method == "GET" ? nil : "secretbody", of: session) }
      #expect(rig.names.asked.allSatisfy { $0 == "nas.lan:\(rig.server.port)" }, "\(code): \(rig.names.asked)")
      // A slow machine is asked whether it is there.
      #expect(rig.server.paths.allSatisfy { ["/api/hop", "/api/server/ping"].contains($0) }, "\(rig.server.paths)")
      rig.server.forget()
      await finished { try? await rig.connection.media(session, ["hop"]) }
      let after = rig.server.requests.filter { $0.path != "/api/server/ping" }.dropFirst()
      #expect(after.allSatisfy { $0.cookie == "" && $0["X-Proxy"] == nil && $0["Authorization"] == nil && $0.method == "GET" })
      #expect(rig.secrets(at: rig.other).isEmpty && rig.other.requests.allSatisfy { $0.method == "GET" && $0.cookie == "" })
    }
  }

  /// What somebody else names is shown as the machine reads it: many scripts have letters that look alike.
  @Test(arguments: [
    "g\u{430}llery.example", "\u{430}\u{440}\u{440}\u{4CF}\u{435}.example", "galler\u{443}.example", "gallery.ex\u{430}mple", "\u{261}allery.example",
    "xn--gllery-3ve.example", "\u{641}\u{648}\u{62A}\u{648}.example",
  ])
  func aHostThatLooksLikeAnotherIsShownAsWhatItIs(_ host: String) throws {
    guard let url = ServerURL("https://u:p@\(host):8443/api") else { return }
    #expect(url.inASCII.unicodeScalars.allSatisfy { $0.isASCII } && url.inASCII.contains("xn--") && !url.inASCII.contains("@"), "\(url.inASCII)")
    #expect(url.inASCII.hasSuffix(":8443") && ServerURL(url.inASCII)?.origin == url.origin)
  }

  /// Decimal, octal or not an address: whatever is checked has to be what is connected to.
  @Test(arguments: ["0177.0.0.1", "012.0.0.1", "8.8.8.010", "0300.0250.1.9", "0x7f.1", "127.1", "2130706433", "8.8.2056"])
  func anAddressInAnOddFormIsTheSameToTheCheckAndToTheConnection(_ text: String) async throws {
    let checked = try #require(try? await systemResolve(text).first)
    let rig = try await ConnectionRig()
    let url = try #require(ServerURL("http://\(text):\(rig.server.port)/x"))
    _ = try? await rig.wire.send(Outgoing(url: url, deadline: 5))
    for asked in rig.names.asked {
      let host = try #require(asked.split(separator: ":").first.map(String.init))
      #expect(try await systemResolve(host).first == checked, "\(text) is \(checked.bytes), and went to \(asked)")
    }
    #expect(url.isLoopback == false || checked.isLoopback)
    #expect(try await Places(network: FakeNetwork(), resolve: systemResolve).isPrivate(url) == checked.isPrivate)
  }

  @Test func aNetworksOwnGatewayIsNotThisDevice() throws {
    // 127.0.0.1 behind the translator of a network without IPv4: the packet leaves the device.
    let url = try #require(ServerURL("http://[64:ff9b::7f00:1]/"))
    #expect(!url.isLoopback)
    #expect(IPAddress(url.host)?.isPrivate == true)
    // The translator's addresses that belong to one network (RFC 8215), and IPv4 in the two old forms.
    for text in ["64:ff9b:1::808:808", "::c0a8:101", "2002:c0a8:101::1"] { #expect(IPAddress(text)?.isPrivate == true, "\(text)") }
    #expect(IPAddress("::ffff:127.0.0.1")?.isLoopback == true && IPAddress("64:ff9b::808:808")?.isPrivate == false)
    #expect(IPAddress("2002:808:808::1")?.isPrivate == false && IPAddress("::1")?.isLoopback == true)
  }

  @Test func hostsThatOnlyLookPrivateOrPublicAreLookedUp() async throws {
    let places = Places(network: FakeNetwork(), resolve: { _ in [IPAddress("192.168.1.9")!] })
    for text in ["http://192.168.1.9./", "http://photos.example./", "http://0xc0.0xa8.1.9/", "http://nas.lan.example/"] {
      let url = try #require(ServerURL(text))
      #expect(try await places.isPrivate(url), "\(text)")
      await #expect(throws: ServerUnavailable.self) { try await places.pin(url) }
    }
  }
}
