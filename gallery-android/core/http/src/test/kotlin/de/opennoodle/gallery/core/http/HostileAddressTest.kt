package de.opennoodle.gallery.core.http

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.text.Normalizer

/** Addresses made to be read one way by the app, by whoever looks at them, or by whatever connects. */
class HostileAddressTest {
  private fun places(resolve: (String) -> List<InetAddress> = { listOf(InetAddress.getByName(it)) }) = Places(FakeNetwork()) { resolve(it) }

  private val private = listOf(
    "[64:ff9b::7f00:1]", "[64:ff9b::192.168.1.9]", "[64:ff9b:1::808:808]", "[2002:7f00:1::]", "[2002:c0a8:101::1]", "[::ffff:127.0.0.1]",
    "[::ffff:192.168.1.9]", "[::127.0.0.1]", "[::c0a8:101]", "[::]", "[fec0::1]", "[fe80::1]", "[fd00::1]",
    // Teredo: the server's address in front, the client's upside down at the end.
    "[2001:0:7f00:1::]", "[2001:0:808:808:0:0:3f57:fef6]", "0.1.2.3",
    // SIIT and ISATAP.
    "[::ffff:0:192.168.1.9]", "[2001:db8::5efe:192.168.1.9]", "[2001:db8::200:5efe:10.0.0.1]",
  )

  @Test
  fun `IPv4 in any form of IPv6 is what it stands for`() {
    for (host in private) assertTrue(host, places().isPrivate("http://$host/".toHttpUrl()) || "http://$host/".toHttpUrl().isLoopback)
    for (host in listOf("[64:ff9b::808:808]", "[2002:808:808::1]", "[::ffff:8.8.8.8]", "[::8.8.8.8]", "[2001:4860:4860::8888]", "[::ffff:0:8.8.8.8]", "[2001:db8::5efe:8.8.8.8]", "[2001:0:808:808:0:0:f7f7:f7f7]", "8.8.8.8")) {
      assertFalse(host, places().isPrivate("http://$host/".toHttpUrl()))
    }
  }

  @Test
  fun `the translator of a network is not this device`() {
    // The packet leaves it, and who answers is the network's affair.
    for (host in listOf("[64:ff9b::7f00:1]", "[2002:7f00:1::]", "[::127.0.0.1]", "[2001:0:7f00:1::]")) {
      val url = "http://$host/".toHttpUrl()
      assertFalse(host, url.isLoopback)
      assertFalse(host, places().isSafe(url))
    }
    assertTrue("http://[::ffff:127.0.0.1]/".toHttpUrl().isLoopback)
  }

  /** What Android's resolver makes of them; a JVM's knows fewer. */
  private val odd = mapOf(
    "0x7f.1" to "127.0.0.1", "0x7f.0.0.1" to "127.0.0.1", "2130706433" to "127.0.0.1", "0177.0.0.1" to "127.0.0.1", "127.1" to "127.0.0.1",
    "0300.0250.1.9" to "192.168.1.9", "0xc0a80109" to "192.168.1.9", "192.168.1.9." to "192.168.1.9", "0xc0.0xa8.1.9" to "192.168.1.9",
  )

  @Test
  fun `an address in an odd form is as private as what it leads to, and never this device`() {
    val places = places { host -> listOf(InetAddress.getByName(odd[host] ?: "8.8.8.8")) }
    for (host in odd.keys) {
      val url = ServerAddress.parse("http://$host/")!!.url
      assertTrue(host, places.isPrivate(url))
      assertFalse(host, url.isLoopback)
      assertEquals("and no account is known by it alone", null, places.accountKey(url, null))
    }
  }

  // Letters

  private val lookalikes = listOf(
    "gаllery.example", "аррӏе.com", "galleryу.example", "gallery.exаmple", "☁gallery.example", "ɡallery.example", "gallеry.рф", "gaIlery.ｅxample",
    "ԍallery.de", "ⅼocal.example", "paypaӏ.com", "例gallery.example", "αpple.com", "ѕсоре.com", "gal\u0332lery.example", "xn--gllery-3nf.example",
  )

  @Test
  fun `a host of mixed or borrowed letters is shown as machines read it`() {
    for (host in lookalikes) {
      val url = ServerAddress.parse("https://$host:8443/api")?.url ?: continue
      val shown = url.forDisplay()
      assertTrue("$host is shown as $shown", shown.all { it.code in 0x21..0x7e })
      assertEquals(url.origin, ServerAddress.parse(shown)!!.url.origin)
    }
  }

  @Test
  fun `a name in one script is shown in it`() {
    for (shown in listOf("https://bücher.de", "https://shop.bücher.de:8080", "https://фото.большойчлен.рф", "https://例え.テスト", "https://παράδειγμα.ελ", "https://ørsted.dk", "https://cafe\u0301.fr")) {
      val url = ServerAddress.parse(shown)!!.url
      assertEquals(Normalizer.normalize(shown, Normalizer.Form.NFC), url.forDisplay())
    }
  }

  private val tricks = listOf(
    "http://good.test@evil.test/", "http://good.test:80@evil.test/", "http://good.test%40evil.test/", "http://good.test\\@evil.test/", "http://good.test\\.evil.test/",
    "http://evil.test#@good.test/", "http://evil.test?@good.test/", "http://good.test;evil.test/", "http://good.test\t.evil.test/", "http://good.test\n.evil.test/",
    "http://good.test\u0000.evil.test/", "http://good.test\r\nX-A: b/", "http://good.test%2Eevil.test/", "http://good。test/", "http://ｇood.test/", "http://goo\u00ADd.test/",
    "http://good\u200B.test/", "http://good\u202Etset.live/", "http://[::1%25lo0]/", "http://good.test:99999/", "http://good.test:-1/", "http://good.test:８０/", "//good.test/",
    "javascript://good.test/%0aalert(1)", "http://xn--/", "http://${"a".repeat(64)}.test/", "http:good.test", "http:\\\\good.test\\",
  )

  /** What is read is where it goes, and what is shown. */
  @Test
  fun `an address means one thing`() {
    for (text in tricks) {
      val url: HttpUrl = ServerAddress.parse(text)?.url ?: continue
      assertEquals(text, url.origin, ServerAddress.parse(url.forDisplay())?.url?.origin)
      assertTrue(text, url.host.all { it.code in 0x21..0x7e })
    }
  }
}
