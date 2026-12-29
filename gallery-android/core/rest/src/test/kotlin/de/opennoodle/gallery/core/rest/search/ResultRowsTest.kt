package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

/** What a result says of its days and its colour (`SearchResults.swift`): the wall clock, the instant, the upload. */
class ResultRowsTest {
  private val a = "00000000-0000-4000-8000-00000000000a"
  private val b = "00000000-0000-4000-8000-00000000000b"

  /** A real thumbhash, 25 base64 characters. */
  private val hash = "1QcSHQRnh493V4dIh4eXh1h4kJUI"

  private fun <T> answering(body: String, block: suspend (SearchServer) -> T): T {
    val web = MockWebServer()
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest) = MockResponse(200, Headers.headersOf("Content-Type", "application/json"), body)
    }
    web.start()
    return try {
      runBlocking { block(LiveSearchServer(HttpTransport(OkHttpClient().patient(), { web.url("/api") }))) }
    } finally {
      web.close()
    }
  }

  private fun ms(text: String) = Instant.parse(text).toEpochMilli()

  @Test
  fun `a month's row is taken at its instant, its wall clock is that moved by its offset, and it came when it was created`() {
    val long = "A".repeat(104)
    val columns = """{"id":["$a","$b"],"isImage":[true,false],"fileCreatedAt":["2024-01-01T23:30:00.000Z","2024-01-02T10:00:00.000Z"],
      "localOffsetHours":[2,-5.5],"createdAt":["2025-03-04T05:06:07.000Z","2025-03-05T00:00:00.000Z"],"thumbhash":["$hash","$long"]}"""
    val (first, second) = answering(columns) { it.timeBucket(SearchParams(), "2024-01-01", SearchOrder.Newest) }
    assertEquals(ms("2024-01-01T23:30:00Z"), first.takenAt)
    assertEquals("east of UTC: the next day's 01:30", ms("2024-01-02T01:30:00Z"), first.localTime)
    assertEquals(ms("2024-01-02T04:30:00Z"), second.localTime)
    assertEquals(ms("2025-03-04T05:06:07Z"), first.uploadedAt)
    assertArrayEquals(java.util.Base64.getDecoder().decode(hash), first.thumbHash)
    assertNull("a thumbhash is never more than 100 base64 characters", second.thumbHash)
  }

  @Test
  fun `a month's row without an offset has no wall clock, only its instant`() {
    val columns = """{"id":["$a"],"isImage":[true],"fileCreatedAt":["2024-01-01T23:30:00.000Z"]}"""
    val hit = answering(columns) { it.timeBucket(SearchParams(), "2024-01-01", SearchOrder.Newest) }.single()
    assertNull(hit.localTime)
    assertEquals(ms("2024-01-01T23:30:00Z"), hit.takenAt)
  }

  /** Milliseconds, a number, from Gallery 5 on; a text before. */
  @Test
  fun `a video's length is read from a month and from a page, as a number and as the text of older servers`() {
    val columns = """{"id":["$a","$b","$a","$b"],"isImage":[false,false,true,true],"duration":[22616,"0:01:02.500000",null,0]}"""
    val month = answering(columns) { it.timeBucket(SearchParams(), "2024-01-01", SearchOrder.Newest) }
    assertEquals(listOf(22_616L, 62_500L, null, null), month.map { it.durationMs })
    val items = listOf("22616", "\"0:01:02.500000\"", "null", "0").joinToString { """{"id":"$a","type":"VIDEO","visibility":"timeline","duration":$it}""" }
    val page = answering("""{"assets":{"items":[$items],"nextPage":null}}""") { it.smart(SearchParams(), 1, SearchOrder.Relevance).hits }
    assertEquals(listOf(22_616L, 62_500L, null, null), page.map { it.durationMs })
  }

  @Test
  fun `a page's photo has its local date time as its wall clock, and its instant and upload apart`() {
    val item = """{"id":"$a","type":"IMAGE","visibility":"timeline","localDateTime":"2024-01-02T01:30:00.000Z","fileCreatedAt":"2024-01-01T23:30:00.000Z",
      "createdAt":"2025-03-04T05:06:07.000Z","thumbhash":"$hash"}"""
    val bare = """{"id":"$b","type":"IMAGE","visibility":"timeline","fileCreatedAt":"2024-01-01T23:30:00.000Z"}"""
    val page = """{"assets":{"items":[$item,$bare],"nextPage":null}}"""
    val (hit, without) = answering(page) { it.metadata(SearchParams(), 1, SearchOrder.Newest).hits }
    assertEquals(ms("2024-01-02T01:30:00Z"), hit.localTime)
    assertEquals(ms("2024-01-01T23:30:00Z"), hit.takenAt)
    assertEquals(ms("2025-03-04T05:06:07Z"), hit.uploadedAt)
    assertNull("no local date time: the device's zone decides its day", without.localTime)
    assertEquals(ms("2024-01-01T23:30:00Z"), without.takenAt)
  }
}
