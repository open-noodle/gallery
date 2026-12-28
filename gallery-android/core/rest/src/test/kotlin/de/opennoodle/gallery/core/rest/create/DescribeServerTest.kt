package de.opennoodle.gallery.core.rest.create

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.CreatePhoto
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class DescribeServerTest {
  private val server = MockWebServer().apply { start() }
  private val calls = DescribeServer(HttpTransport(OkHttpClient().patient(), { server.url("/api") }))

  @After fun close() = server.close()

  private fun uuid(n: Long) = UUID(0, n).toString()

  private fun describe(text: String, body: String, language: String? = null, code: Int = 200): Described = runBlocking {
    server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())
    calls.describe(text, language)
  }

  private fun sent() = server.takeRequest().let { "${it.method} ${it.target} ${it.body?.utf8()}" }

  @Test
  fun `asks with the sentence and its language`() {
    describe("  Ben at the beach \n", "{}", "de")
    assertEquals("""POST /api/search/describe {"text":"Ben at the beach","size":24,"language":"de"}""", sent())
    describe("a".repeat(400), "{}")
    assertEquals("""POST /api/search/describe {"text":"${"a".repeat(300)}","size":24}""", sent())
  }

  @Test
  fun `reads what was understood, and the photos`() {
    val found = describe(
      "Ben",
      """{"title":"Ben","parts":[
        {"kind":"person","text":"Ben","label":"Ben","isUsed":false,"options":["Ben Meyer","Ben Meyer","Ben Roth"]},
        {"kind":"time","text":"last summer","label":"Summer 2025","isUsed":true}],
        "assets":[{"id":"${uuid(1)}","type":"IMAGE","width":4000,"height":3000,"thumbhash":"AQID"}]}""",
    )
    assertEquals(
      Described(
        "Ben",
        listOf(
          DescribedPart(DescribedKind.Person, "Ben", "Ben", false, listOf("Ben Meyer", "Ben Roth")),
          DescribedPart(DescribedKind.Time, "last summer", "Summer 2025"),
        ),
        listOf(CreatePhoto(RemoteId(0, 1), 4000, 3000, "AQID")),
      ),
      found,
    )
  }

  @Test
  fun `what this version cannot read takes nothing with it`() {
    val found = describe(
      "x",
      """{"parts":[{"kind":"mood","text":"happy"},7,{"kind":"place","text":"Oslo"}],
        "assets":[{"id":"no id","type":"IMAGE"},{"id":"${uuid(1)}","type":"VIDEO"},
        {"id":"${uuid(2)}","type":"IMAGE","isTrashed":true},{"id":"${uuid(3)}","type":"IMAGE"}]}""",
    )
    assertEquals(Described("", listOf(DescribedPart(DescribedKind.Place, "Oslo", "Oslo")), listOf(CreatePhoto(RemoteId(0, 3)))), found)
  }

  @Test
  fun `a server without it says so, and other failures stay what they are`() {
    fun error(code: Int, body: String) = assertThrows(AppException::class.java) { describe("x", body, code = code) }.error
    assertEquals(AppError.Unsupported, error(404, "{}"))
    assertEquals(AppError.Forbidden, error(403, "{}"))
    assertEquals(AppError.Bug::class, error(200, "[]")::class)
  }
}
