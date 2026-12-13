package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.http.ClientIdentity
import de.opennoodle.gallery.core.http.FileLog
import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.http.Redactor
import de.opennoodle.gallery.core.http.galleryHttpClient
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.rest.api.SKIPPED
import de.opennoodle.gallery.core.rest.api.ServerApi
import de.opennoodle.gallery.core.rest.api.SharedSpacesApi
import de.opennoodle.gallery.core.rest.model.AssetTypeEnum
import de.opennoodle.gallery.core.rest.model.ServerFeatureLevel
import de.opennoodle.gallery.core.rest.model.ServerPingResponse
import de.opennoodle.gallery.core.rest.model.SharedSpaceUpdateDto
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GeneratedClientTest {
  @get:Rule val folder = TemporaryFolder()

  private val json = ApiCaller.json

  @Serializable
  private data class Sample(val a: Field<String> = Field.Absent, val b: Field<List<Long>> = Field.Absent, val kind: AssetTypeEnum? = null)

  @Test
  fun `absent, null and a value stay three things, in and out`() {
    for ((text, sample) in mapOf(
      "{}" to Sample(),
      """{"a":null}""" to Sample(a = Field.Null),
      """{"a":""}""" to Sample(a = Field.Present("")),
      """{"a":"x","b":[1,2]}""" to Sample(Field.Present("x"), Field.Present(listOf(1L, 2L))),
    )) {
      assertEquals(text, sample, json.decodeFromString<Sample>(text))
      assertEquals(text, text, json.encodeToString(sample))
    }
  }

  @Test
  fun `an update that clears a field differs from one that leaves it`() {
    fun keys(update: SharedSpaceUpdateDto) = json.parseToJsonElement(json.encodeToString(update)).jsonObject.toString()
    assertEquals("""{"name":"n"}""", keys(SharedSpaceUpdateDto(name = "n")))
    assertEquals("""{"thumbnailAssetId":null}""", keys(SharedSpaceUpdateDto(thumbnailAssetId = Field.Null)))
  }

  @Test
  fun `an enum value from a newer server is kept and sent back as it was`() {
    val sample = json.decodeFromString<Sample>("""{"kind":"HOLOGRAM"}""")
    assertFalse(sample.kind!!.isKnown)
    assertEquals("""{"kind":"HOLOGRAM"}""", json.encodeToString(sample))
    assertEquals(AssetTypeEnum.IMAGE, json.decodeFromString<Sample>("""{"kind":"IMAGE"}""").kind)
    assertEquals(9, json.decodeFromString<ServerFeatureLevel>("9").value)
    assertTrue(ServerFeatureLevel.FeatureLevel.isKnown)
  }

  @Test
  fun `unknown fields are ignored, at any depth`() {
    val text = """{"res":"pong","since":"v9","extra":{"deep":[{"x":1}]}}"""
    assertEquals(ServerPingResponse("pong"), json.decodeFromString<ServerPingResponse>(text))
  }

  @Test
  fun `a required field that is missing fails instead of being made up`() {
    assertThrows(SerializationException::class.java) { json.decodeFromString<ServerPingResponse>("{}") }
  }

  @Test
  fun `every schema and every JSON operation is generated`() {
    val spec = Json.parseToJsonElement(File("../../../open-api/immich-openapi-specs.json").readText()).jsonObject
    val schemas = spec.getValue("components").jsonObject.getValue("schemas").jsonObject.keys
    assertEquals(schemas, File("build/generated/api/de/opennoodle/gallery/core/rest/model").list()!!.map { it.removeSuffix(".kt") }.toSet())
    val operations = spec.getValue("paths").jsonObject.values.sumOf { it.jsonObject.size }
    val calls = File("build/generated/api/de/opennoodle/gallery/core/rest/api").listFiles()!!.sumOf { file ->
      Regex("^  suspend fun ", RegexOption.MULTILINE).findAll(file.readText()).count()
    }
    assertEquals(operations, calls + SKIPPED.size)
    assertTrue("${SKIPPED.size} skipped", SKIPPED.size < 40)
    for (left in listOf("uploadAsset", "viewAsset", "getSyncStream")) assertTrue(left in SKIPPED)
  }

  private fun withServer(block: suspend (MockWebServer, ApiCaller) -> Unit) = MockWebServer().use { server ->
    server.start()
    val client = galleryHttpClient(ClientIdentity("0.1.0", "m"), FileLog({ folder.root }, Redactor()))
    runBlocking { block(server, ApiCaller(HttpTransport(client, { server.url("/api") }))) }
  }

  @Test
  fun `a generated call goes over the wire and back`() = withServer { server, caller ->
    server.enqueue(MockResponse.Builder().body("""{"res":"pong","new":1}""").build())
    assertEquals("pong", ServerApi(caller).pingServer().res)
    val request = server.takeRequest()
    assertEquals("GET /api/server/ping", "${request.method} ${request.target}")
    assertEquals("0.1.0", request.headers["x-gallery-app"])
  }

  @Test
  fun `a generated call sends its path and body`() = withServer { server, caller ->
    server.enqueue(MockResponse.Builder().code(204).build())
    SharedSpacesApi(caller).removeSpace("a/b")
    val request = server.takeRequest()
    assertEquals("DELETE /api/shared-spaces/a%2Fb", "${request.method} ${request.target}")
  }

  @Test
  fun `an answer that cannot be decoded is our bug, and its text goes nowhere`() = withServer { server, caller ->
    server.enqueue(MockResponse.Builder().body("""{"res":{"password":"hunter2"}}""").build())
    try {
      ServerApi(caller).pingServer()
      fail("decoded")
    } catch (e: AppException) {
      assertTrue(e.error is AppError.Bug)
      assertFalse(generateSequence<Throwable>(e) { it.cause }.any { "hunter2" in it.message.orEmpty() })
    }
  }
}
