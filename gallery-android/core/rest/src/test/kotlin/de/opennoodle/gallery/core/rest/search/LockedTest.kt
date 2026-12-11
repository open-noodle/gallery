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
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * While the locked folder is open the server's session is elevated, and its search answers with locked photos too. None of them
 * ever reaches a result, whichever way it came.
 */
class LockedTest {
  private val a = "00000000-0000-4000-8000-00000000000a"
  private val b = "00000000-0000-4000-8000-00000000000b"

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

  private fun item(id: String, visibility: String) = """{"id":"$id","type":"IMAGE","visibility":"$visibility","localDateTime":"2024-01-01T10:00:00.000Z"}"""

  @Test
  fun `smart and metadata pages leave locked photos out`() {
    val page = """{"assets":{"items":[${item(a, "locked")},${item(b, "timeline")}],"nextPage":null}}"""
    assertEquals(listOf(b), answering(page) { it.smart(SearchParams(query = "x"), 1, SearchOrder.Relevance).hits.map { h -> h.id } })
    assertEquals(listOf(b), answering(page) { it.metadata(SearchParams(), 1, SearchOrder.Newest).hits.map { h -> h.id } })
  }

  @Test
  fun `a month of the timeline leaves locked photos out`() {
    val columns = """{"id":["$a","$b"],"visibility":["locked","archive"],"isImage":[true,true],"fileCreatedAt":["2024-01-01T10:00:00","2024-01-02T10:00:00"]}"""
    assertEquals(listOf(b), answering(columns) { it.timeBucket(SearchParams(), "2024-01-01", SearchOrder.Newest).map { h -> h.id } })
  }
}
