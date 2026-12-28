package de.opennoodle.gallery.core.rest.create

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationOften
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CreationServerTest {
  private val server = MockWebServer().apply { start() }
  private val calls = CreationServer(HttpTransport(OkHttpClient().patient(), { server.url("/api") }))
  private val garden = CreationRule(
    id(9),
    CreationRecipe(CreationWhen.Words, words = "flowers", look = CreationLook.Candy),
    name = "Garden",
    often = CreationOften.Month,
    isOn = false,
  )
  private val rule =
    """{"id":"${id(9)}","fixedKey":null,"name":"Garden","when":"words","personId":null,"words":"flowers","make":"collage",""" +
      """"look":"candy","often":"month","isEnabled":false}"""

  @After fun close() = server.close()

  private fun id(n: Long) = RemoteId(0, n)

  private fun <T> answering(body: String, code: Int = 200, call: suspend CreationServer.() -> T): T = runBlocking {
    server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())
    calls.call()
  }

  private fun sent() = server.takeRequest().let { "${it.method} ${it.target} ${it.body?.utf8().orEmpty()}".trim() }

  private fun creation(n: Long, make: String = "styled", photos: Int = 1, rule: String = "null"): String {
    val list = (0 until photos).joinToString(",") { """{"id":"${id(100L + it)}","takenAt":"2024-12-31T23:30:00.000Z","thumbhash":"AQID"}""" }
    return """{"id":"${id(n)}","rule":$rule,"when":"trip","make":"$make","look":"noir","photos":[$list],"place":"Lisbon"}"""
  }

  @Test
  fun `finds a photo by its checksum`() {
    fun answer(rest: String) = """{"results":[{"id":"0",$rest}]}"""
    val has = """"action":"reject","reason":"duplicate","assetId":"${id(5)}""""
    val checksum = byteArrayOf(1, 2, 3)
    assertEquals(id(5), answering(answer("""$has,"isTrashed":false""")) { photo(checksum) })
    assertEquals("""POST /api/assets/bulk-upload-check {"assets":[{"id":"0","checksum":"AQID"}]}""", sent())
    assertEquals(null, answering(answer("""$has,"isTrashed":true""")) { photo(checksum) })
    assertEquals(null, answering(answer(""""action":"accept"""")) { photo(checksum) })
    assertThrows(AppException::class.java) { answering("[]") { photo(checksum) } }
  }

  @Test
  fun `reads the suggestions`() {
    val picture = CreationPicture(CreationMake.Styled, CreationLook.Noir, listOf(CreationPhoto(id(100), 2024, "AQID")), "Lisbon")
    assertEquals(listOf(Creation(id(1), garden, CreationWhen.Trip, picture)), answering("[${creation(1, rule = rule)}]") { creations() })
    assertEquals("GET /api/creations", sent())
  }

  @Test
  fun `leaves out what it could not draw`() {
    val unknown = creation(2, "comic", 3)
    val few = creation(3, "collage", 1)
    val many = creation(4, "strip", 7)
    val found = answering("[$unknown,$few,$many,7,${creation(5, "collage", 2)}]") { creations() }
    assertEquals(listOf(id(5)), found.map { it.id })
  }

  @Test
  fun `a film has more photos, with their sizes and videos`() {
    fun film(n: Long, photos: Int) = creation(n, "film", photos).replaceFirst(""""thumbhash":"AQID"""", """"thumbhash":"AQID","width":1600,"height":1200,"duration":null""")
      .replaceFirst(""""thumbhash":"AQID"}""", """"thumbhash":"AQID","width":1920,"height":1080,"duration":12500}""")
    val found = answering("[${film(1, 9)},${film(2, 2)}]") { creations() }
    assertEquals("two are too few", listOf(id(1)), found.map { it.id })
    val photos = found.single().picture.photos
    assertEquals(9, photos.size)
    assertEquals(CreationPhoto(id(100), 2024, "AQID", 1600, 1200), photos[0])
    assertEquals(CreationPhoto(id(101), 2024, "AQID", 1920, 1080, 12.5), photos[1])
    assertEquals(CreationPhoto(id(102), 2024, "AQID"), photos[2])
  }

  @Test
  fun `answers a suggestion`() {
    answering("") { saved(id(1), null) }
    assertEquals("""PUT /api/creations/${id(1)} {"status":"saved"}""", sent())
    answering("") { saved(id(1), id(2)) }
    assertEquals("""PUT /api/creations/${id(1)} {"status":"saved","assetId":"${id(2)}"}""", sent())
    answering("") { dismiss(id(1)) }
    assertEquals("""PUT /api/creations/${id(1)} {"status":"dismissed"}""", sent())
  }

  @Test
  fun `stacks under the original, or under the one that is on top already`() {
    fun stacking(asset: String): List<String> = runBlocking {
      for (body in listOf(asset, "{}")) server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
      calls.stack(id(1), id(2))
      listOf(sent(), sent())
    }
    val read = "GET /api/assets/${id(1)}"
    assertEquals(listOf(read, """POST /api/stacks {"assetIds":["${id(1)}","${id(2)}"]}"""), stacking("""{"id":"${id(1)}","stack":null}"""))
    assertEquals(
      listOf(read, """POST /api/stacks {"assetIds":["${id(3)}","${id(1)}","${id(2)}"]}"""),
      stacking("""{"id":"${id(1)}","stack":{"id":"${id(8)}","primaryAssetId":"${id(3)}","assetCount":2}}"""),
    )
    assertEquals(
      listOf(read, """POST /api/stacks {"assetIds":["${id(1)}","${id(2)}"]}"""),
      stacking("""{"id":"${id(1)}","stack":{"id":"${id(8)}","primaryAssetId":"${id(1)}","assetCount":2}}"""),
    )
  }

  @Test
  fun `reads and writes rules`() {
    assertEquals(listOf(garden), answering("""[$rule,{"id":"${id(3)}","when":"eclipse"}]""") { rules() })
    assertEquals("GET /api/creations/rules", sent())
    val words = CreationRecipe(CreationWhen.Words, person = id(4), words = " flowers ")
    assertEquals(garden, answering(rule) { add(" Garden ", words, CreationOften.Week) })
    assertEquals(
      """POST /api/creations/rules {"name":"Garden","when":"words","personId":null,"words":"flowers","make":"collage","look":"none","often":"week"}""",
      sent(),
    )
    val ben = CreationRecipe(CreationWhen.Person, id(4), "old", CreationMake.ThenAndNow)
    answering(rule) { change(CreationRule(id(9), ben, "Ben")) }
    assertEquals(
      """PUT /api/creations/rules/${id(9)} {"name":"Ben","when":"person","personId":"${id(4)}","words":null,"make":"then_and_now",""" +
        """"look":"none","often":"week"}""",
      sent(),
    )
    answering(rule) { turn(id(9), true) }
    assertEquals("""PUT /api/creations/rules/${id(9)} {"isEnabled":true}""", sent())
    answering("") { delete(id(9)) }
    assertEquals("DELETE /api/creations/rules/${id(9)}", sent())
  }

  @Test
  fun `previews a rule`() {
    val recipe = CreationRecipe(CreationWhen.Pet, look = CreationLook.Film)
    val picture = answering("""{"photos":[],"place":null}""") { preview(recipe) }
    assertEquals(CreationPicture(CreationMake.Collage, CreationLook.Film, emptyList()), picture)
    assertEquals(
      """POST /api/creations/rules/preview {"when":"pet","personId":null,"words":null,"make":"collage","look":"film"}""",
      sent(),
    )
  }

  @Test
  fun `a server without them says so, and other failures stay what they are`() {
    fun error(code: Int, call: suspend CreationServer.() -> Unit) =
      assertThrows(AppException::class.java) { answering("{}", code, call) }.error
    assertEquals(AppError.Unsupported, error(404) { creations() })
    assertEquals(AppError.Unsupported, error(404) { rules() })
    assertEquals(AppError.Gone, error(404) { dismiss(id(1)) })
    assertEquals(AppError.Forbidden, error(403) { creations() })
    assertEquals(AppError.Bug::class, error(200) { creations() }::class)
  }
}
