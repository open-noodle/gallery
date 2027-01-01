package de.opennoodle.gallery.core.rest.collections

import de.opennoodle.gallery.core.api.PeopleGroup
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PeopleGroupsApiTest {
  private val server = MockWebServer().apply { start() }
  private val api = PeopleGroupsApi(HttpTransport(OkHttpClient().patient(), { server.url("/api") }))
  private val group = PeopleGroup("Family", listOf("person:${RemoteId(1, 1)}", "space-person:${RemoteId(2, 2)}"))
  private val preferences = """{"people":{"collections":[{"name":"Family","personIds":["${group.personIds[0]}","${group.personIds[1]}"]}]}}"""

  @After fun close() = server.close()

  private fun answer(body: String) {
    server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
  }

  @Test
  fun `missing collections mean unsupported while an empty list allows the first group`() = runBlocking {
    answer("""{"people":{"minimumFaces":4}}""")
    assertNull(api.read())
    answer("""{"people":{"collections":[]}}""")
    assertEquals(emptyList<PeopleGroup>(), api.read())
    repeat(2) {
      val request = server.takeRequest()
      assertEquals("GET" to "/api/users/me/preferences", request.method to request.target)
    }
  }

  @Test
  fun `groups round trip through preferences without overwriting other settings`() = runBlocking {
    answer(preferences)
    assertEquals(listOf(group), api.replace(listOf(group)))
    val saved = server.takeRequest()
    assertEquals("PATCH" to "/api/users/me/preferences", saved.method to saved.target)
    assertEquals(Json.parseToJsonElement(preferences), Json.parseToJsonElement(requireNotNull(saved.body).utf8()))
    answer(preferences)
    assertEquals(listOf(group), api.read())
  }

  @Test
  fun `the cover requests one photo with every member including space profiles`() = runBlocking {
    val photo = RemoteId(3, 3)
    answer("""{"assets":{"items":[{"id":"$photo"}]}}""")
    assertEquals(photo, api.cover(group))
    val request = server.takeRequest()
    assertEquals("POST" to "/api/search/metadata", request.method to request.target)
    val body = Json.parseToJsonElement(requireNotNull(request.body).utf8()).jsonObject
    assertEquals(group.personIds, body.getValue("personIds").jsonArray.map { it.jsonPrimitive.content })
    assertEquals(JsonPrimitive(1), body["page"])
    assertEquals(JsonPrimitive(1), body["size"])
    assertEquals(JsonPrimitive(true), body["withSharedSpaces"])
    answer("""{"assets":{"items":[]}}""")
    assertNull(api.cover(group))
  }
}
