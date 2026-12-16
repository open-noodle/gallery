package de.opennoodle.gallery.core.http

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The cases of `mobile/test/modules/utils/url_helper_test.dart`. */
class ServerAddressTest {
  private fun parsed(text: String) = ServerAddress.parse(text)?.url?.toString()

  @Test
  fun `an address without a scheme is https, and slashes at its end do not matter`() {
    assertEquals("https://demo.immich.app/", parsed("demo.immich.app"))
    assertEquals("https://192.168.1.1:2283/", parsed("192.168.1.1:2283"))
    assertEquals("http://demo.immich.app/", parsed("  http://demo.immich.app//  "))
    assertEquals("https://demo.immich.app:2283/api", parsed("https://demo.immich.app:2283/api/"))
  }

  @Test
  fun `without a scheme, plain http is the second try, on its own port`() {
    fun plain(text: String) = ServerAddress.parse(text)?.withoutTls?.toString()
    assertEquals("http://192.168.1.1:2283/", plain("192.168.1.1:2283"))
    assertEquals("http://192.168.1.1/", plain("192.168.1.1"))
    assertEquals("443 not typed is 80", "http://nas.lan/photos", plain("nas.lan/photos/"))
    assertEquals("a typed port is kept", "http://nas.lan:443/", plain("nas.lan:443"))
    assertEquals("query and fragment go", "http://nas.lan/x", plain("nas.lan/x?y=1#z"))
    assertNull("a typed scheme is the only one", plain("http://nas.lan"))
    assertNull("a typed scheme is the only one", plain("https://nas.lan"))
    assertNull("a password typed is for https only", plain("me:pw@nas.lan"))
    assertNull("a user name typed is for https only", plain("me@nas.lan"))
  }

  @Test
  fun `what cannot be a server is refused`() {
    for (text in listOf("", "   ", "ftp://demo.immich.app", "https://", "not a url", "http://:80")) assertNull(text, parsed(text))
  }

  @Test
  fun `international names become ASCII`() {
    for ((typed, ascii) in listOf(
      "https://bücher" to "https://xn--bcher-kva/",
      "https://bücher.de" to "https://xn--bcher-kva.de/",
      "https://bücher.münchen" to "https://xn--bcher-kva.xn--mnchen-3ya/",
      "https://bücher.de:8080" to "https://xn--bcher-kva.de:8080/",
      "https://bücher.de/path/to/resource" to "https://xn--bcher-kva.de/path/to/resource",
      "https://bücher.de:3000/path" to "https://xn--bcher-kva.de:3000/path",
      "https://shop.bücher.de" to "https://shop.xn--bcher-kva.de/",
      "https://bü-cher.de" to "https://xn--b-cher-3ya.de/",
      "https://bücher123.de" to "https://xn--bcher123-65a.de/",
      "https://фото.большойчлен.рф/" to "https://xn--n1aalg.xn--90ailhbncb6fh7b.xn--p1ai/",
    )) assertEquals(typed, ascii, parsed(typed))
  }

  @Test
  fun `and are shown as they were typed, without credentials or api`() {
    for ((ascii, shown) in listOf(
      "https://example.com/api" to "https://example.com",
      "https://xn--bcher-kva.de/" to "https://bücher.de",
      "https://shop.xn--bcher-kva.de/" to "https://shop.bücher.de",
      "https://xn--bcher-kva.de:8080/api" to "https://bücher.de:8080",
      "https://XN--BCHER-KVA.de/" to "https://bücher.de",
      "https://xn--n1aalg.xn--90ailhbncb6fh7b.xn--p1ai/" to "https://фото.большойчлен.рф",
      "http://user:pass@nas.local:2283/photos/api" to "http://nas.local:2283/photos",
      "http://[2001:db8::1]:2283/api" to "http://[2001:db8::1]:2283",
    )) assertEquals(shown, ascii.toHttpUrl().forDisplay())
  }

  @Test
  fun `user name and password stay, query and fragment go`() {
    val url = ServerAddress.parse("https://me:p%40ss@host/x?y=1#z")!!.url
    assertEquals(listOf("me", "p@ss", "/x", null, null), listOf(url.username, url.password, url.encodedPath, url.query, url.fragment))
  }

  @Test
  fun `what means something on one network only is private`() {
    for (host in listOf(
      "192.168.1.5", "10.0.0.1", "172.16.0.1", "172.31.255.1", "169.254.1.1", "100.64.0.1", "100.127.0.1", "fe80::1", "fd00::5", "fc00::1",
      "nas", "nas.local", "photos.lan", "server.home.arpa", "immich.internal", "127.0.0.2", "0.0.0.0",
      "nas.", "photos.lan.", "server.local.",
    )) assertTrue(host, isPrivateHost(host))
    for (host in listOf("172.32.0.1", "100.63.0.1", "100.128.0.1", "8.8.8.8", "2001:db8::1", "photos.example.org", "local.example.org", "192.168.1.5.example.org", "127.999.1.1", "300.168.1.5")) {
      assertFalse(host, isPrivateHost(host))
    }
  }

  @Test
  fun `loopback is this device and not a name that looks like it`() {
    for (host in listOf("localhost", "127.0.0.1", "127.1.2.3", "[::1]")) assertTrue(host, "http://$host/".toHttpUrl().isLoopback)
    for (host in listOf("127.evil.test", "127.0.0.1.evil.test", "localhost.evil.test", "nas", "127.999.1.1")) assertFalse(host, "http://$host/".toHttpUrl().isLoopback)
  }

  @Test
  fun `an origin is scheme, host and port`() {
    assertEquals("https://photos.test:443", "https://u:p@photos.test/api?x".toHttpUrl().origin)
    assertEquals("http://[2001:db8::1]:2283", "http://[2001:db8::1]:2283/".toHttpUrl().origin)
    val plain = "http://nas.lan:2283/".toHttpUrl()
    assertTrue(plain.isSecuredBy("https://nas.lan:2283/api".toHttpUrl()))
    assertFalse(plain.isSecuredBy("https://nas.lan/api".toHttpUrl()))
    assertTrue("http://nas.lan/".toHttpUrl().isSecuredBy("https://nas.lan/api".toHttpUrl()))
    assertFalse("https://nas.lan:8443/".toHttpUrl().isSecuredBy("http://nas.lan:8443/".toHttpUrl()))
    assertFalse(plain.isSecuredBy(plain))
    assertFalse("https://nas.lan/".toHttpUrl().isSecuredBy("https://nas.lan/".toHttpUrl()))
  }

  @Test
  fun `only the same address over https is an upgrade`() {
    val from = "http://immich.test/photos/.well-known/immich".toHttpUrl()
    assertTrue(from.isUpgradedBy("https://immich.test/photos/.well-known/immich".toHttpUrl()))
    assertTrue("http://me:pw@immich.test/a".toHttpUrl().isUpgradedBy("https://immich.test/a".toHttpUrl()))
    for (to in listOf(
      "https://other.test/photos/.well-known/immich",
      "https://immich.test/other",
      "https://immich.test:8443/photos/.well-known/immich",
      "http://immich.test/photos/.well-known/immich",
      "https://immich.test/photos/.well-known/immich?x=1",
    )) assertFalse(to, from.isUpgradedBy(to.toHttpUrl()))
    assertFalse("never down", "https://a.test/".toHttpUrl().isUpgradedBy("http://a.test/".toHttpUrl()))
  }
}
