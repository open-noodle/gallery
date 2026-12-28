package de.opennoodle.gallery.core.rest.create

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Film
import de.opennoodle.gallery.core.model.create.FilmOrder
import de.opennoodle.gallery.core.model.create.MadeFilm
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.MultipartReader
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.util.UUID

class FilmCallsTest {
  private val server = MockWebServer().apply { start() }
  private val calls = FilmCalls(HttpTransport(OkHttpClient().patient(), { server.url("/api") }))
  private val silent = FilmOrder(listOf(RemoteId(0, 1)), Film.Shape.Square, 3.0)

  @After fun close() = server.close()

  private fun uuid(n: Long) = UUID(0, n).toString()

  private fun answer(body: String, code: Int = 200) =
    server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

  /** The parts that were sent: their names, and what is in them as Latin-1. */
  private fun sent(): List<Pair<String, String>> {
    val request = server.takeRequest()
    assertEquals("POST /api/films", "${request.method} ${request.target}")
    val boundary = request.headers["Content-Type"].orEmpty().substringAfter("multipart/form-data; boundary=")
    val reader = MultipartReader(Buffer().write(request.body!!), boundary)
    return buildList {
      while (true) {
        val part = reader.nextPart() ?: break
        add(part.headers["Content-Disposition"].orEmpty().removePrefix("form-data; ") to part.body.readString(Charsets.ISO_8859_1))
      }
    }
  }

  @Test
  fun `sends a form with the photos in their order`() = runBlocking {
    answer("""{"id":"${uuid(9)}","title":"Iceland","status":"making","assetId":null}""")
    val order = FilmOrder(
      listOf(3L, 1, 2).map { RemoteId(0, it) }, Film.Shape.Portrait, 2.1429, "Iceland", byteArrayOf(1, 2), byteArrayOf(-1, 13, 10), loopSamples = 755_968,
    )
    assertEquals(MadeFilm(RemoteId(0, 9), "Iceland", MadeFilm.Stage.Making), calls.make(order))
    assertEquals(
      listOf(
        "name=\"assetIds\"" to """["${uuid(3)}","${uuid(1)}","${uuid(2)}"]""", "name=\"shape\"" to "portrait", "name=\"hold\"" to "2.1429",
        "name=\"title\"" to "Iceland", "name=\"loopSamples\"" to "755968", "name=\"music\"; filename=\"music\"" to "\u00ff\r\n",
        "name=\"titlePicture\"; filename=\"title.png\"" to "\u0001\u0002",
      ),
      sent(),
    )
  }

  @Test
  fun `sends which part of its videos is shown`() = runBlocking {
    answer("""{"id":"${uuid(9)}","title":"","status":"making"}""")
    calls.make(FilmOrder(listOf(RemoteId(0, 1)), Film.Shape.Square, 3.0, clips = listOf(FilmOrder.Clip(RemoteId(0, 1), 4.5, 2)), clipSound = false))
    val parts = sent().toMap()
    assertEquals("""[{"assetId":"${uuid(1)}","start":4.5,"holds":2}]""", parts["name=\"clips\""])
    assertEquals("false", parts["name=\"clipSound\""])
  }

  @Test
  fun `a silent film without a title sends neither`() = runBlocking {
    answer("""{"id":"${uuid(9)}","title":"","status":"making"}""")
    calls.make(silent)
    assertEquals(listOf("assetIds", "shape", "hold").map { "name=\"$it\"" }, sent().map { it.first })
  }

  @Test
  fun `reads how far films are, and leaves out what it cannot show`() = runBlocking {
    answer(
      """[{"id":"${uuid(1)}","title":"A","status":"making","assetId":null},{"id":"${uuid(2)}","title":"B","status":"ready","assetId":"${uuid(8)}"},
        {"id":"${uuid(3)}","title":"deleted since","status":"ready","assetId":null},{"id":"${uuid(4)}","status":"failed"},
        {"id":"${uuid(5)}","title":"later","status":"dreaming"},7]""",
    )
    val expected = listOf(
      MadeFilm(RemoteId(0, 1), "A", MadeFilm.Stage.Making), MadeFilm(RemoteId(0, 2), "B", MadeFilm.Stage.Ready(RemoteId(0, 8))),
      MadeFilm(RemoteId(0, 4), "", MadeFilm.Stage.Failed),
    )
    assertEquals(expected, calls.films())
    assertEquals("GET /api/films", server.takeRequest().let { "${it.method} ${it.target}" })
  }

  @Test
  fun `a server without films says so, and other failures stay what they are`() {
    fun error(code: Int, body: String, call: suspend () -> Unit): AppError {
      answer(body, code)
      return assertThrows(AppException::class.java) { runBlocking { call() } }.error
    }
    assertEquals(AppError.Unsupported, error(404, "{}") { calls.films() })
    assertEquals(AppError.Unsupported, error(404, """{"message":"Cannot POST /api/films"}""") { calls.make(silent) })
    assertEquals(AppError.Forbidden, error(403, "{}") { calls.films() })
    assertEquals(AppError.Bug::class, error(200, "{}") { calls.films() }::class)
    assertEquals(AppError.Bug::class, error(201, "{}") { calls.make(silent) }::class)
  }
}
