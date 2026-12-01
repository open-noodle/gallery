package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.CustomHeader
import de.opennoodle.gallery.core.api.LogLevel
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

/** No secret in the log, in whatever form others give it. */
class HostileLogTest {
  @get:Rule val folder = TemporaryFolder()

  private val secret = "pa\"ss wörd/+&=ä-0123"

  @Test
  fun `a secret is taken out in the forms others give it`() {
    val redactor = Redactor().apply { remember(secret) }
    for (form in listOf(
      secret, "pa%22ss%20w%C3%B6rd%2F%2B%26%3D%C3%A4-0123", "pa%22ss+w%C3%B6rd%2F%2B%26%3D%C3%A4-0123", """pa\"ss wörd/+&=ä-0123""", """pa\"ss wörd\/+&=ä-0123""",
      "pa\\\"ss w\\u00f6rd/+&=\\u00e4-0123", "pa%22ss%20w%c3%b6rd%2f%2b%26%3d%c3%a4-0123", Base64.getEncoder().encodeToString(secret.toByteArray()),
    )) assertEquals(form, "before <redacted> after", redactor.redact("before $form after"))
  }

  @Test
  fun `a header of any name is taken out once it is typed`() {
    val redactor = Redactor()
    for ((name, value) in listOf("CF-Access-Client-Id" to "abc", "X.Odd~Name" to "y z", "A" to "1", "X-(.*)" to "$1")) redactor.rememberHeader(name, value)
    for (line in listOf(
      "CF-Access-Client-Id: abc", """"cf-access-client-id" : "abc"""", "cf-access-client-id=abc&x", "X.Odd~Name: y z", "A: 1", "X-(.*): $1", "headers: [CF-Access-Client-Id: abc, A: 1]", """{"A":"1"}""",
    )) {
      val out = redactor.redact(line)
      assertTrue(out, "<redacted>" in out && "abc" !in out && "y z" !in out && "\"1\"" !in out)
    }
  }

  @Test
  fun `addresses with names, passwords and queries are taken out in any form`() {
    val redactor = Redactor()
    for (text in listOf(
      "Expected URL scheme but no scheme was found for me:hunter2@nas.example", "https://me:hunter2@nas.example/x?key=hunter2", "HTTP://me:hunter2@[fd00::1]:80/", "nas.example?key=hunter2",
      "nas.example/a?x=1&sig=hunter2", "failed: me:hunter2@192.168.1.5:2283", "https%3A%2F%2Fme%3Ahunter2%40nas.example%2F", "//me:hunter2@nas.example/", "user=me:hunter2@nas",
      "app.immich:///oauth-callback?code=hunter2&state=hunter2", "/oauth-callback?code=hunter2", "immich://asset?id=x&token=hunter2", "Uri(nas.example/?apiKey=hunter2#frag)",
    )) assertFalse("$text is ${redactor.redact(text)}", "hunter2" in redactor.redact(text))
    for (text in listOf("at 10:20:30 it ended", "What? it = 1", "GET /api/server/ping 200 12 ms", "kotlin.Pair (a, b) at File.kt:12", "mail alice@example.org")) assertEquals(text, redactor.redact(text))
  }

  @Test
  fun `a server's path is not in the log`() {
    val redactor = Redactor().apply { remember("https://me:hunter2pw@127.0.0.1:1/hidden-place/api".toHttpUrl()) }
    val log = FileLog({ folder.root }, redactor)
    val client = galleryHttpClient(ClientIdentity("1", "m"), log)
    val server = "http://127.0.0.1:1/hidden-place/api".toHttpUrl().newBuilder().username("me").password("hunter2pw").build()
    val scope = RequestScope(server, listOf(CustomHeader("X-Odd", "oddvalue")), "tok3n-abcdef")
    runCatching { client.newCall(Request.Builder().url("http://127.0.0.1:1/hidden-place/api/x?key=s3cr3t").tag(RequestScope::class.java, scope).build()).execute() }
    log.write(LogLevel.Error, "x", "failed", IllegalStateException("$server hidden-place", RuntimeException("Authorization: Basic aHVudGVyMg==\nCookie: a=s3cr3t")))
    val text = log.tail(1_000).joinToString("\n")
    assertTrue(text, "GET" in text && "/api/x" in text)
    for (word in listOf("hunter2", "127.0.0.1", "hidden-place", "s3cr3t", "oddvalue", "tok3n", "aHVudGVyMg")) assertFalse("$word: $text", word in text)
  }

  @Test
  fun `a long line of any kind is redacted in the end`() {
    val redactor = Redactor().apply {
      rememberHeader("X-Odd", "value")
      remember("a.a.a.a.a")
    }
    for (piece in listOf("a.", "a-", "0:", "::", "a=", "key=", "\"", "://", "a://", "host ", "aA0", "1.", "cookie", " ", "a:a@", "?", "a:", "%3A", "@", "?a=", "//")) {
      val start = System.nanoTime()
      redactor.redact(piece.repeat(30_000 / piece.length))
      assertTrue("$piece took ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 20_000_000_000)
    }
  }
}
