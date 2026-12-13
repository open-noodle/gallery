package de.opennoodle.gallery.core.http

import de.opennoodle.gallery.core.api.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.net.UnknownHostException
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class RedactionTest {
  @get:Rule val folder = TemporaryFolder()

  private val token = "qE7mZk2Rv9XpLw4TnBsYdH6cUgJ3aFoM8iKeQx1Ztv0"

  @Test
  fun `tokens and passwords do not survive`() {
    val redactor = Redactor()
    for (text in listOf(
      "Authorization: Bearer $token",
      "authorization=Basic dXNlcjpwYXNz",
      "Cookie: immich_access_token=$token; immich_auth_type=password",
      "x-immich-user-token: $token",
      "x-api-key: $token",
      """{"accessToken":"$token","userId":"1"}""",
      """{"email":"a","password":"hunter2 with spaces"}""",
      "pinCode=123456",
      "GET /api/assets?key=abcDEF123&size=preview",
      "retrying with Bearer hunter2",
      "somebody logged $token here",
    )) {
      val out = redactor.redact(text)
      for (secret in listOf(token, "hunter2", "spaces", "dXNlcjpwYXNz", "123456", "abcDEF123")) assertFalse("$text -> $out", secret in out)
      assertTrue("$text -> $out", "<redacted>" in out)
    }
  }

  @Test
  fun `server addresses do not survive`() {
    val redactor = Redactor()
    for (text in listOf(
      "https://photos.example.org/api/server/ping",
      "http://192.168.1.20:2283/api",
      "immich://asset?id=1&host=photos.example.org",
      "Unable to resolve host \"photos.example.org\": No address associated with hostname",
      "Failed to connect to photos.example.org/192.168.1.20:2283",
      "failed to connect to /192.168.1.20 (port 2283)",
      "Hostname photos.example.org not verified",
      "timeout: photos.example.org:2283",
      "connect [2001:db8::1]:2283 and fe80::1:2:3%wlan0",
    )) {
      val out = redactor.redact(text)
      for (secret in listOf("example", "192.168", "2001:db8", "fe80")) assertFalse("$text -> $out", secret in out)
    }
  }

  @Test
  fun `a remembered address is removed in any form, longest first`() {
    val redactor = Redactor()
    redactor.remember("photos")
    redactor.remember("photos.example.org")
    assertEquals("at <redacted> and <redacted>", redactor.redact("at PHOTOS.example.org and photos"))
    redactor.remember("a")
    assertEquals("banana", redactor.redact("banana"))
  }

  @Test
  fun `what a log is for survives`() {
    val redactor = Redactor()
    for (text in listOf(
      "GET /api/assets/0a1b2c3d-4e5f-6071-8293-a4b5c6d7e8f9/thumbnail 200 34 ms",
      "java.lang.IllegalStateException: no row\n\tat de.opennoodle.gallery.core.http.SessionManager.run(SessionManager.kt:82)",
      "2026-12-01T10:11:12.345Z synced 1,234 of 5,000 assets in 12:34:56",
      "Android 16 (36), version 0.1.0 build 12",
      "checksum 2jmj7l5rSw0yVb/vlWAYkK/YBwk=",
    )) assertEquals(text, redactor.redact(text))
  }

  /** The rows of `log_service_test.dart`, "Log Service Redaction". */
  @Test
  fun `what the Flutter app hides is hidden, and the rest of the line stays`() {
    val token = "Kq3Zr8WbN2xYp5aLm7cT9vQ4sD6fH1jE0gU2iO5wA8y"
    val redactor = Redactor()
    redactor.remember(token)
    redactor.rememberHeader("X-Proxy-Key", "cf-secret-abcdef0123")
    redactor.rememberHeader("X-Debug", "1")
    redactor.remember("immich.example.com")
    for ((line, hidden, kept) in listOf(
      Triple("Resuming session at https://immich.example.com/api", listOf("example"), "Resuming session at "),
      Triple("GET http://nas.lan:2283/api/server/ping", listOf("nas.lan", "2283"), "GET "),
      Triple("GET http://192.168.1.5:2283/api/server/ping", listOf("192.168"), "GET "),
      Triple("Received Authorization URL: https://auth.example.org/authorize", listOf("example"), "Received Authorization URL: "),
      Triple("Causing statement: INSERT INTO \"store_entity\", parameters: 11, $token", listOf(token), "Causing statement: INSERT INTO \"store_entity\", parameters: 11, "),
      Triple(
        "Could not enqueue task DownloadTask{headers: {X-Proxy-Key: cf-secret-abcdef0123, X-Debug: 1}, retries: 1}",
        listOf("cf-secret", "X-Debug: 1"), ", retries: 1}",
      ),
      Triple("X-Proxy-Key:\tcf-secret-abcdef0123", listOf("cf-secret"), "X-Proxy-Key:"),
      Triple("Failed to connect to immich.example.com/[2001:db8::5]:443", listOf("example", "db8"), "Failed to connect to "),
      Triple("Failed to connect to other.example.net/2001:db8::5:443", listOf("example", "db8"), "Failed to connect to "),
      Triple(
        "failed to connect to immich.example.com/2001:db8::5 (port 443) from /2001:db8:1234:5678:9abc:def0:1234:5678 (port 41234) after 30000ms",
        listOf("example", "db8", "9abc"), "(port 41234) after 30000ms",
      ),
      Triple("Failed to connect to /[fe80::5%wlan0]:2283", listOf("fe80", "wlan0"), "Failed to connect to "),
      Triple("uri=https://alice:secret@typo.example.org/api/users/me", listOf("alice", "secret", "example"), "uri="),
    )) {
      val out = redactor.redact(line)
      for (secret in hidden) assertFalse("$line -> $out", secret in out)
      assertTrue("$line -> $out", kept in out)
    }
    for (line in listOf("Uploaded 1 assets in 1.2s", "at 12:34:56", "0:00:01.500000", "deadbeef", "X-Debug-Level: 1")) {
      assertEquals(line, redactor.redact(line))
    }
  }

  private fun log(redactor: Redactor = Redactor(), maxBytes: Long = 1_000_000) =
    FileLog({ folder.root }, redactor, Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC), maxBytes)

  private fun FileLog.exported(about: List<String> = emptyList()) =
    ByteArrayOutputStream().also { export(it, about) }.toString(Charsets.UTF_8)

  @Test
  fun `the file on disk holds no secrets, not even from a stack trace`() {
    log().write(LogLevel.Error, "sync", "token $token", UnknownHostException("Unable to resolve host \"photos.example.org\""))
    val text = folder.root.walk().filter { it.isFile }.joinToString { it.readText() }
    assertTrue(text, text.startsWith("2026-12-01T10:00:00Z E sync: token <redacted>\njava.net.UnknownHostException"))
    assertFalse(text, token in text || "example" in text)
  }

  @Test
  fun `a secret learned after it was logged is removed on export`() {
    val redactor = Redactor()
    val log = log(redactor)
    log.write(LogLevel.Info, "connect", "checking nas-upstairs")
    redactor.remember("nas-upstairs")
    val text = log.exported(listOf("Gallery 0.1.0 at nas-upstairs"))
    assertEquals("Gallery 0.1.0 at <redacted>\n2026-12-01T10:00:00Z I connect: checking <redacted>\n", text)
  }

  @Test
  fun `the log keeps its newest lines within two files`() {
    val log = log(maxBytes = 200)
    repeat(50) { log.write(LogLevel.Info, "t", "line $it") }
    val text = log.exported()
    assertTrue(text, "line 49" in text && "line 0\n" !in text)
    assertTrue("${text.length}", text.length < 600)
    log.clear()
    assertEquals("", log.exported())
  }

  @Test
  fun `the caller does not touch the disk, and the time is when it logged`() {
    val waiting = mutableListOf<Runnable>()
    val log = FileLog({ if (waiting.isEmpty()) error("on the caller") else folder.root }, Redactor(), executor = waiting::add)
    val before = Instant.now()
    log.write(LogLevel.Info, "t", "m")
    assertEquals(1, waiting.size)
    Thread.sleep(20)
    val written = Instant.now()
    waiting.single().run()
    val time = Instant.parse(log.exported().substringBefore(' '))
    assertTrue("$time", time >= before && time < written)
  }

  @Test
  fun `a log that cannot be written does not throw`() {
    val blocked = folder.newFile("not-a-folder")
    FileLog({ blocked }, Redactor()).write(LogLevel.Info, "t", "m")
  }

  /** A log line is written on the caller's behalf, and a server can put anything in one. */
  @Test fun `the time to redact grows with the text, whatever one long word looks like`() {
    val shapes = listOf<(Int) -> String>(
      { "a".repeat(it) },
      { "a-".repeat(it / 2) },
      { "a.".repeat(it / 2) },
      { "a1".repeat(it / 2) },
      { "aA1".repeat(it / 3) },
      { "1:".repeat(it / 2) },
      { "1.".repeat(it / 2) },
      { "a/".repeat(it / 2) },
      { "host a".repeat(it / 6) },
      { "code=".repeat(it / 5) },
      { "\"".repeat(it) },
    )
    for (shape in shapes) {
      val text = shape(80_000)
      val ms = cpuMillis { Redactor().redact(text) }
      // Four times the text: four times as long, not sixteen times. A machine that is slow is slow with both.
      fun quarter() = (1..3).minOf { cpuMillis { Redactor().redact(shape(20_000)) } }
      assertTrue("${text.take(12)}… took $ms ms", ms < 1_500 || ms < 10 * quarter())
    }
  }
}
