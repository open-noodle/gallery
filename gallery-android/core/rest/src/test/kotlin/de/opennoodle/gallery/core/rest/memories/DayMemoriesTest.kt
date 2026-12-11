package de.opennoodle.gallery.core.rest.memories

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.LocalDate
import java.util.UUID

class DayMemoriesTest {
  private val server = MockWebServer().apply { start() }
  private val caller = ApiCaller(HttpTransport(OkHttpClient().patient(), { server.url("/api") }))

  @After fun close() = server.close()

  private fun id(n: Long) = RemoteId(0, n)
  private fun uuid(n: Long) = UUID(0, n).toString()

  private fun answer(body: String, code: Int = 200) =
    server.enqueue(MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build())

  private fun memories(body: String): List<DayMemory> = runBlocking {
    answer(body)
    memoriesOn(caller, LocalDate.of(2026, 3, 9))
  }

  @Test
  fun `asks for the day alone, and for no other kind of memory`() {
    memories("[]")
    assertEquals("/api/memories?for=2026-03-09&type=on_this_day", server.takeRequest().target)
  }

  @Test
  fun `a memory is its year and the photos that may be shown`() {
    val found = memories(
      """[{"id":"${uuid(1)}","type":"on_this_day","data":{"year":2021},"assets":[
        {"id":"${uuid(11)}","visibility":"timeline"},{"id":"${uuid(12)}","visibility":"locked"},{"id":"${uuid(13)}","visibility":"hidden"},
        {"id":"${uuid(14)}","isTrashed":true},{"id":"${uuid(15)}"},{"id":"${uuid(16)}","visibility":"archive"},{"id":"no id"}]}]""",
    ).single()
    assertEquals(id(1) to 2021, found.id to found.year)
    assertEquals(listOf(id(11), id(15), id(16)), found.assets)
  }

  @Test
  fun `what this version cannot say anything about is left out`() {
    assertEquals(
      listOf(id(4)),
      memories(
        """[{"id":"${uuid(1)}","type":"trip","data":{"year":2021},"assets":[{"id":"${uuid(11)}"}]},
        {"id":"${uuid(2)}","type":"on_this_day","data":{},"assets":[{"id":"${uuid(11)}"}]},
        {"id":"${uuid(3)}","type":"on_this_day","data":{"year":2020},"assets":[]},
        {"id":"${uuid(4)}","type":"on_this_day","data":{"year":2019,"more":[1]},"assets":[{"id":"${uuid(11)}","unknown":{}}]}]""",
      ).map { it.id },
    )
  }

  @Test
  fun `a server that says too much, or nonsense, is not believed`() {
    val many = (1L..150).joinToString(",") { """{"id":"${uuid(it)}"}""" }
    val found = memories((1L..150).joinToString(",", "[", "]") { """{"id":"${uuid(it)}","type":"on_this_day","data":{"year":2020},"assets":[$many]}""" })
    assertEquals(100 to 100, found.size to found.first().assets.size)
    for (year in listOf(Int.MIN_VALUE, -1, 0, 999, 10_000, Int.MAX_VALUE)) {
      assertEquals("$year", 0, memories("""[{"id":"${uuid(1)}","type":"on_this_day","data":{"year":$year},"assets":[{"id":"${uuid(2)}"}]}]""").size)
    }
  }

  private fun shown(body: String, code: Int = 200) = runBlocking {
    answer(body, code)
    mayShow(caller, id(7))
  }

  @Test
  fun `the server says whether a photo may still be shown`() {
    assertTrue(shown("""{"id":"${uuid(7)}","visibility":"timeline","isTrashed":false}"""))
    assertEquals("/api/assets/${uuid(7)}", server.takeRequest().target)
    assertTrue("before there was a locked folder", shown("""{"id":"${uuid(7)}"}"""))
    assertTrue(shown("""{"id":"${uuid(7)}","visibility":"archive"}"""))
    assertFalse(shown("""{"id":"${uuid(7)}","visibility":"locked"}"""))
    assertFalse("one of a later version", shown("""{"id":"${uuid(7)}","visibility":"secret"}"""))
    assertFalse(shown("""{"id":"${uuid(7)}","visibility":"timeline","isTrashed":true}"""))
    for (code in listOf(400, 403, 404)) assertFalse("$code", shown("""{"message":"Not found or no asset.read access"}""", code))
  }

  @Test
  fun `no answer is not a no`() {
    try {
      shown("[]")
      fail()
    } catch (e: AppException) {
      assertTrue("${e.error}", e.error is AppError.Bug)
    }
    try {
      shown("""{"id":"${uuid(7)}","visibility":"timeline","more":"${"x".repeat(2_000_000)}"}""")
      fail()
    } catch (_: AppException) {
    }
    for ((code, error) in mapOf(500 to AppError.Unreachable, 401 to AppError.Unauthorized)) {
      try {
        shown("{}", code)
        fail()
      } catch (e: AppException) {
        assertEquals(error, e.error)
      }
    }
  }
}
