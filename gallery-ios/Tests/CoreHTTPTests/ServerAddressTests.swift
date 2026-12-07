@testable import CoreHTTP
import Foundation
import Testing

/// The cases of `mobile/test/modules/utils/url_helper_test.dart`, and of Android's `ServerAddressTest`.
struct ServerAddressTests {
  private func parsed(_ text: String) -> String? { ServerAddress.parse(text)?.url.text }
  private func url(_ text: String) -> ServerURL { ServerURL(text)! }

  @Test func anAddressWithoutASchemeIsHTTPSAndSlashesAtItsEndDoNotMatter() {
    #expect(parsed("demo.immich.app") == "https://demo.immich.app/")
    #expect(parsed("192.168.1.1:2283") == "https://192.168.1.1:2283/")
    #expect(parsed("  http://demo.immich.app//  ") == "http://demo.immich.app/")
    #expect(parsed("https://demo.immich.app:2283/api/") == "https://demo.immich.app:2283/api")
    #expect(parsed("HTTP://NAS.Lan:80/") == "http://nas.lan/")
  }

  @Test func withoutASchemePlainHTTPIsTheSecondTryOnItsOwnPort() {
    func plain(_ text: String) -> String? { ServerAddress.parse(text)?.withoutTLS?.text }
    #expect(plain("192.168.1.1:2283") == "http://192.168.1.1:2283/")
    #expect(plain("nas.lan/photos") == "http://nas.lan/photos", "443 not typed is 80")
    #expect(plain("nas.lan:443") == "http://nas.lan:443/", "a typed port is kept")
    #expect(plain("http://nas.lan") == nil && plain("https://nas.lan") == nil, "a typed scheme is the only one")
    #expect(plain("me:pw@nas.lan") == nil, "a password typed is for https only")
  }

  @Test(arguments: [
    "", "   ", "ftp://demo.immich.app", "https://", "not a url", "http://:80", "http://nas:99999", "http://nas:0", "http://nas%2eevil.test/",
    "http://nas..lan", "http://[::1", "http://[nas]/", "http://nas/../etc", "http://[fe80::1%25en0]/", "https:///u:p@nas",
  ])
  func whatCannotBeAServerIsRefused(_ text: String) { #expect(parsed(text) == nil) }

  @Test(arguments: [
    ("https://bücher", "https://xn--bcher-kva/"),
    ("https://bücher.de", "https://xn--bcher-kva.de/"),
    ("https://bücher.münchen", "https://xn--bcher-kva.xn--mnchen-3ya/"),
    ("https://bücher.de:8080", "https://xn--bcher-kva.de:8080/"),
    ("https://bücher.de/path/to/resource", "https://xn--bcher-kva.de/path/to/resource"),
    ("https://bücher.de:3000/path", "https://xn--bcher-kva.de:3000/path"),
    ("https://shop.bücher.de", "https://shop.xn--bcher-kva.de/"),
    ("https://bü-cher.de", "https://xn--b-cher-3ya.de/"),
    ("https://bücher123.de", "https://xn--bcher123-65a.de/"),
    ("https://фото.большойчлен.рф/", "https://xn--n1aalg.xn--90ailhbncb6fh7b.xn--p1ai/"),
  ])
  func internationalNamesBecomeASCII(_ typed: String, _ ascii: String) { #expect(parsed(typed) == ascii) }

  @Test(arguments: [
    ("https://example.com/api", "https://example.com"),
    ("https://xn--bcher-kva.de/", "https://bücher.de"),
    ("https://shop.xn--bcher-kva.de/", "https://shop.bücher.de"),
    ("https://xn--bcher-kva.de:8080/api", "https://bücher.de:8080"),
    ("https://XN--BCHER-KVA.de/", "https://bücher.de"),
    ("https://xn--n1aalg.xn--90ailhbncb6fh7b.xn--p1ai/", "https://фото.большойчлен.рф"),
    ("http://user:pass@nas.local:2283/photos/api", "http://nas.local:2283/photos"),
    ("http://[2001:db8::1]:2283/api", "http://[2001:db8::1]:2283"),
  ])
  func andAreShownAsTheyWereTypedWithoutCredentialsOrAPI(_ ascii: String, _ shown: String) { #expect(url(ascii).forDisplay == shown) }

  @Test func userNameAndPasswordStayQueryAndFragmentGo() throws {
    let found = try #require(ServerAddress.parse("https://me:p%40ss@host/x?y=1#z")?.url)
    #expect([found.user, found.password, found.path, found.query] == ["me", "p@ss", "/x", nil])
    #expect(ServerURL(found.text) == found, "and can be read back")
    #expect(found.url?.absoluteString == "https://host/x", "but are in no request")
    for (typed, host) in [("http://u:p@nas.lan@evil.test/", "evil.test"), ("http://nas.lan\\@evil.test/", "evil.test"), ("http://nas.lan#@evil.test/", "nas.lan")] {
      let url = ServerAddress.parse(typed)?.url
      #expect(url == nil || url?.host == host, "\(typed)")
      #expect(url?.url?.host() == url?.host, "where it goes is what was checked")
    }
  }

  @Test func whatMeansSomethingOnOneNetworkOnlyIsPrivate() {
    for host in [
      "192.168.1.5", "10.0.0.1", "172.16.0.1", "172.31.255.1", "169.254.1.1", "100.64.0.1", "100.127.0.1", "fe80::1", "fd00::5", "fc00::1",
      "nas", "nas.local", "photos.lan", "server.home.arpa", "immich.internal", "127.0.0.2", "0.0.0.0", "nas.", "photos.lan.", "server.local.",
      "::", "::1", "::ffff:192.168.1.5", "64:ff9b::192.168.1.5", "fec0::1", "2130706433",
    ] { #expect(isPrivateHost(host), "\(host)") }
    for host in [
      "172.32.0.1", "100.63.0.1", "100.128.0.1", "8.8.8.8", "2001:db8::1", "photos.example.org", "local.example.org",
      "192.168.1.5.example.org", "127.999.1.1", "300.168.1.5", "::ffff:8.8.8.8", "64:ff9b::8.8.8.8", "127.1",
    ] { #expect(!isPrivateHost(host), "\(host)") }
  }

  @Test func whatTheSystemReadsAsAnAddressIsFoundWhenItIsLookedUp() async throws {
    for host in ["127.1", "0x7f.1", "localhost"] { #expect(try await systemResolve(host).allSatisfy(\.isLoopback), "\(host)") }
    #expect(try await systemResolve("8.8.8.8") == [IPAddress("8.8.8.8")!])
  }

  @Test func loopbackIsThisDeviceAndNotANameThatLooksLikeIt() {
    for host in ["localhost", "127.0.0.1", "127.1.2.3", "[::1]"] { #expect(url("http://\(host)/").isLoopback, "\(host)") }
    for host in ["127.evil.test", "127.0.0.1.evil.test", "localhost.evil.test", "nas", "127.999.1.1"] { #expect(!url("http://\(host)/").isLoopback, "\(host)") }
  }

  @Test func anOriginIsSchemeHostAndPort() {
    #expect(url("https://u:p@photos.test/api?x").origin == "https://photos.test:443")
    #expect(url("http://[2001:db8::1]:2283/").origin == "http://[2001:db8::1]:2283")
    let plain = url("http://nas.lan:2283/")
    #expect(plain.isSecured(by: url("https://nas.lan:2283/api")))
    #expect(!plain.isSecured(by: url("https://nas.lan/api")))
    #expect(url("http://nas.lan/").isSecured(by: url("https://nas.lan/api")))
    #expect(!url("https://nas.lan:8443/").isSecured(by: url("http://nas.lan:8443/")))
    #expect(!plain.isSecured(by: plain))
    #expect(!url("https://nas.lan/").isSecured(by: url("https://nas.lan/")))
  }

  @Test func onlyTheSameAddressOverHTTPSIsAnUpgrade() {
    let from = url("http://immich.test/photos/.well-known/immich")
    #expect(from.isUpgraded(by: url("https://immich.test/photos/.well-known/immich")))
    #expect(url("http://me:pw@immich.test/a").isUpgraded(by: url("https://immich.test/a")))
    for to in [
      "https://other.test/photos/.well-known/immich", "https://immich.test/other", "https://immich.test:8443/photos/.well-known/immich",
      "http://immich.test/photos/.well-known/immich", "https://immich.test/photos/.well-known/immich?x=1",
    ] { #expect(!from.isUpgraded(by: url(to)), "\(to)") }
    #expect(!url("https://a.test/").isUpgraded(by: url("http://a.test/")), "never down")
  }

  @Test func addressesAreBuiltOntoTheEndpoint() {
    #expect(url("https://a.test/api").appending(["x"], query: [("q", ["b c"])]).text == "https://a.test/api/x?q=b%20c")
    #expect(url("http://a.test:81/photos/api").appending(["assets", "a/b"]).text == "http://a.test:81/photos/api/assets/a%2Fb")
    let walking = url("https://a.test/api").appending(["..", "..", "evil"])
    #expect(walking.url?.absoluteString.contains("/../") == false && walking.path.hasPrefix("/api/"))
    #expect(url("https://a.test/x").resolve("/y?z=1")?.text == "https://a.test/y?z=1")
    #expect(url("https://a.test/x").resolve("//b.test/y")?.text == "https://b.test/y")
    #expect(url("https://a.test/x").resolve("app://b.test/y") == nil)
  }
}
