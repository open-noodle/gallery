package de.opennoodle.gallery.app

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.http.CookieText
import de.opennoodle.gallery.core.http.NetworkState
import de.opennoodle.gallery.core.http.Places
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.ServerAddress
import de.opennoodle.gallery.core.http.ServerJson
import de.opennoodle.gallery.core.http.forDisplay
import de.opennoodle.gallery.core.http.inAscii
import de.opennoodle.gallery.core.model.ServerText
import de.opennoodle.gallery.core.rest.connect.SignIn
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/** Android's own regular expressions, name tables, resolver and stacks, which are not a JVM's. */
@RunWith(AndroidJUnit4::class)
class HostileOnDeviceTest {
  private val places = Places(object : NetworkState {
    override val changes = emptyFlow<Unit>()
    override fun isConnected() = true
    override fun fingerprint() = "home"
  }, Dns.SYSTEM)

  @Test
  fun addressesInOddFormsLeadWhereTheyAreCheckedFor() {
    for (host in listOf("0x7f.1", "0x7f.0.0.1", "2130706433", "0177.0.0.1", "127.1", "0300.0250.1.9", "192.168.1.9.", "0xc0.0xa8.1.9")) {
      val url = ServerAddress.parse("http://$host/")!!.url
      val leads = runCatching { InetAddress.getAllByName(url.host).toList() }.getOrNull()
      Log.i("GalleryHostile", "$host is ${url.host} and leads to $leads")
      assertFalse(host, places.isSafe(url))
      // What is checked is what is connected to: 0177.0.0.1 is 177.0.0.1 here, and public.
      if (leads != null) assertTrue("$host leads to $leads", places.isPrivate(url) || leads.none { it.isLoopbackAddress || it.isSiteLocalAddress })
    }
    for (host in listOf("[64:ff9b::7f00:1]", "[2002:7f00:1::]", "[::127.0.0.1]", "[2001:0:7f00:1::]", "[::ffff:192.168.1.9]", "[64:ff9b:1::1]")) {
      assertTrue(host, places.isPrivate(ServerAddress.parse("http://$host/")!!.url))
    }
    assertFalse(places.isPrivate(ServerAddress.parse("http://[64:ff9b::808:808]/")!!.url))
  }

  @Test
  fun lookalikesAreShownAsMachinesReadThem() {
    for (host in listOf("gаllery.example", "аррӏе.com", "gallery.exаmple", "ɡallery.example", "gallеry.рф", "αpple.com")) {
      val shown = ServerAddress.parse("https://$host")!!.url.forDisplay()
      assertTrue(shown, shown.all { it.code in 0x21..0x7e })
    }
    for (shown in listOf("https://bücher.de", "https://фото.большойчлен.рф", "https://例え.テスト")) {
      val url = ServerAddress.parse(shown)!!.url
      assertEquals(shown, url.forDisplay())
      assertTrue("xn--" in url.inAscii())
    }
  }

  @Test
  fun patternsMeanTheSame() {
    for (token in listOf("AbC0123", "a!#\$%&'()*+-./09:<=>?@AZ[]^_`az{|}~")) assertTrue(token, CookieText.isValue(token))
    for (token in listOf("", "a b", "a;b", "a,b", "a\"b", "a\\b", "a\nb", "a\u0000", "ä", "\u007F")) assertFalse(token, CookieText.isValue(token))
    for (typed in listOf("https://me:1234#hunter2@nas.example", "https://me:1234/hunter2@nas.example", "me:1234\\hunter2@nas.example", "https://nas.example/?key=hunter2", "https://me:hunter2@nas.example")) {
      assertFalse(typed, "hunter2" in SignIn.withoutPassword(typed))
    }
    assertEquals("https://nas/a@b", SignIn.withoutPassword("https://nas/a@b"))
    val redactor = Redactor().apply { remember("hunter2 ä/") }
    for (text in listOf("for me:hunter3@nas.example", "https%3A%2F%2Fme%3Ahunter3%40nas.example%2F", "nas.example/a?x=1&sig=hunter3", "a hunter2%20%C3%A4%2F b", "http://hunter3/x")) {
      assertFalse(redactor.redact(text), "hunter" in redactor.redact(text))
    }
    assertEquals("at 10:20:30 it ended", redactor.redact("at 10:20:30 it ended"))
    assertEquals("Alice This server", ServerText.line("Al\u202Eice\u2066\n\nThis server\u0000\u200B"))
  }

  @Test
  fun jsonWithoutABottomEndsNoThread() {
    for (depth in listOf(100, 400, 1_000, 100_000)) {
      for (text in listOf("[".repeat(depth) + "]".repeat(depth), """[{"a":""".repeat(depth) + "1" + "}]".repeat(depth))) {
        val library = runCatching { Json.parseToJsonElement(text).toString().length }.exceptionOrNull()
        Log.i("GalleryHostile", "$depth: ${library?.javaClass}")
        val thread = Thread { assertNull(ServerJson.parseOrNull(text)) }
        var crash: Throwable? = null
        thread.setUncaughtExceptionHandler { _, e -> crash = e }
        thread.start()
        thread.join()
        assertNull(crash)
        assertTrue(runCatching { ServerJson.parse(text) }.exceptionOrNull() is SerializationException)
      }
    }
    val deepest = """[{"a":""".repeat(32) + "1" + "}]".repeat(32)
    assertEquals("what is let through has room on the stack", deepest, ServerJson.parse(deepest).toString())
    assertEquals("x", ServerJson.typeOf("""{"a":${"[".repeat(100_000)}${"]".repeat(100_000)},"type":"x"}"""))
  }
}
