package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.testing.ContractServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** `SearchCapabilities.features`: the true keys of `/server/features`, as recorded, which a widget's gate may test. */
class SearchFeaturesTest {
  private fun recorded(name: String): Set<String> {
    val dir = File(System.getProperty("gallery.contracts.dir"), "search_contract")
    val body = Json.parseToJsonElement(File(dir, "$name.json").readText()).jsonObject.getValue("response").jsonObject.getValue("body").jsonObject
    return body.filterValues { (it as? JsonPrimitive)?.booleanOrNull == true }.keys
  }

  private fun capabilities(include: (String) -> Boolean): SearchCapabilities = runBlocking {
    val server = ContractServer.search(include)
    server.start()
    try {
      LiveSearchServer(transport(server)).capabilities().also { assertEquals(emptyList<String>(), server.dispatcher.unmatched) }
    } finally {
      server.stop()
    }
  }

  @Test
  fun `a Gallery server's features are the true ones of its answer`() {
    val gallery = capabilities { it == "server-version" || it == "server-features" }
    assertEquals(recorded("server-features"), gallery.features)
    assertTrue("searchOptions" in gallery.features && gallery.searchOptions)
  }

  @Test
  fun `stock Immich's too, and none of Gallery's`() {
    val stock = capabilities { it.startsWith("stock-server-") }
    assertEquals(recorded("stock-server-features"), stock.features)
    assertTrue("searchOptions" !in stock.features && !stock.isGallery)
  }

  /** Taken for stock Immich, a Space's search would show the viewer's own library. As a failure it is shown and asked again. */
  @Test
  fun `a failed call for the features is a failure, not stock Immich`(): Unit = runBlocking {
    MockWebServer().use { web ->
      web.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse =
          if (request.url.encodedPath.endsWith("features")) MockResponse.Builder().code(503).build()
          else MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body("""{"major":6,"minor":0,"patch":1}""").build()
      }
      web.start()
      val server = LiveSearchServer(HttpTransport(OkHttpClient(), { web.url("/api") }))
      assertTrue(runCatching { server.capabilities() }.exceptionOrNull() is AppException)
    }
  }

  /** It came later than the rest (specs/2026-12-05-shared-favorites-design.md): a server that leaves it out has none to offer, in either answer. */
  @Test
  fun `shared favorites are only where the server says so`() = runBlocking {
    for ((said, has) in listOf("" to false, ""","hasSharedFavorites":false""" to false, ""","hasSharedFavorites":true""" to true)) MockWebServer().use { web ->
      web.dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          val body = if (request.url.encodedPath.endsWith("search/options")) """{"stale":false,"availability":{"hasAssets":true$said}}""" else """{"hasFavorites":true$said}"""
          return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(body).build()
        }
      }
      web.start()
      val server = LiveSearchServer(HttpTransport(OkHttpClient(), { web.url("/api") }))
      assertEquals("options $said", has, server.options(SearchParams(), emptySet()).availability!!.hasSharedFavorites)
      assertEquals("suggestions $said", has, server.fallbackOptions(SearchParams()).availability!!.hasSharedFavorites)
    }
  }
}
