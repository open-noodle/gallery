package de.opennoodle.gallery.core.rest.search

import de.opennoodle.gallery.testing.ContractServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** `SearchCapabilities.features` (Android search spec 7): the true keys of `/server/features`, as recorded, which a widget's gate may test. */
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
}
