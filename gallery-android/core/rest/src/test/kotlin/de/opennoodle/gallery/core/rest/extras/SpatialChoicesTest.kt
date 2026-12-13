package de.opennoodle.gallery.core.rest.extras

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.patient
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Per-photo choices of Spatial Scene and what a client does with them. They came after the release the contract tests record
 * (`ExtrasContractTest`), so the answers here are written from the server's code (`server/src/gallery/dtos/spatial-scene.dto.ts`,
 * `asset-response-overlay.ts`, `gallery-asset.controller.ts`), not recorded.
 */
class SpatialChoicesTest {
  private val me = RemoteId.parse("00000000-0000-4000-8000-000000000001")!!
  private val other = RemoteId.parse("00000000-0000-4000-8000-000000000002")!!
  private val photo = RemoteId.parse("00000000-0000-4000-8000-00000000000a")!!

  private class Answer(val status: Int, val body: String)

  private fun serving(answers: (RecordedRequest) -> Answer, block: suspend (ApiCaller, MutableList<String>) -> Unit) = runBlocking {
    val asked = mutableListOf<String>()
    val web = MockWebServer()
    web.dispatcher = object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        synchronized(asked) { asked += "${request.method} ${request.url.encodedPath} ${request.body?.utf8().orEmpty()}".trim() }
        val answer = answers(request)
        return MockResponse(answer.status, Headers.headersOf("Content-Type", "application/json"), answer.body)
      }
    }
    web.start()
    try {
      block(ApiCaller(HttpTransport(OkHttpClient().patient(), { web.url("/api") })), asked)
    } finally {
      web.close()
    }
  }

  private fun asset(
    offered: Boolean = true,
    choice: String? = "null",
    created: String? = "\"2026-11-17T10:00:00.000Z\"",
    canEdit: String? = "true",
    owner: RemoteId = me,
    type: String = "IMAGE",
    trashed: Boolean = false,
    projection: String? = null,
    path: String = "/data/upload/x/photo.jpg",
  ) = buildString {
    append("""{"id":"$photo","type":"$type","ownerId":"$owner","isTrashed":$trashed,"originalPath":"$path","spatialScene":$offered""")
    if (choice != null) append(""","spatialSceneChoice":$choice""")
    if (created != null) append(""","spatialSceneDepthMapCreatedAt":$created""")
    if (canEdit != null) append(""","canEdit":$canEdit""")
    append(""","exifInfo":{"projectionType":${projection?.let { "\"$it\"" } ?: "null"}}}""")
  }

  private suspend fun factsOf(json: String, viewer: RemoteId? = me): SpatialFacts {
    var facts: SpatialFacts? = null
    serving({ Answer(200, json) }) { caller, _ -> facts = spatialFactsOf(caller, photo, viewer) }
    return facts!!
  }

  @Test
  fun `a server with choices says when the map was made, which goes into its address`() = runBlocking {
    val facts = factsOf(asset())
    assertTrue(facts.hasChoice)
    assertEquals("2026-11-17T10:00:00.000Z", facts.depthVersion)
    assertEquals(null, facts.choice)
  }

  @Test
  fun `the choice is read as made, offered, not offered, or automatic`() = runBlocking {
    assertEquals(true, factsOf(asset(choice = "true")).choice)
    assertEquals(false, factsOf(asset(offered = false, choice = "false")).choice)
    assertTrue("automatic", factsOf(asset(choice = "null")).run { hasChoice && choice == null })
  }

  @Test
  fun `who may edit the photo may change it, as the server says, else its owner`() = runBlocking {
    assertTrue(factsOf(asset()).mayChange)
    assertFalse(factsOf(asset(canEdit = "false")).mayChange)
    assertTrue("a space editor", factsOf(asset(canEdit = "true", owner = other)).mayChange)
    assertTrue("not said: the owner", factsOf(asset(canEdit = null)).mayChange)
    assertFalse("not said: somebody else", factsOf(asset(canEdit = null, owner = other)).mayChange)
    assertFalse("nobody signed in", factsOf(asset(canEdit = null), viewer = null).mayChange)
  }

  @Test
  fun `what the server refuses is not offered, videos, the trash and panoramas`() = runBlocking {
    assertFalse(factsOf(asset(type = "VIDEO", offered = false)).mayChange)
    assertFalse(factsOf(asset(trashed = true)).mayChange)
    assertFalse(factsOf(asset(projection = "EQUIRECTANGULAR")).mayChange)
    assertFalse(factsOf(asset(path = "/data/upload/x/PANO.INSP")).mayChange)
  }

  @Test
  fun `a video is never offered whatever the flag says`() = runBlocking {
    assertFalse(factsOf(asset(type = "VIDEO")).isOffered)
  }

  @Test
  fun `refreshing asks for a new map, and a choice is sent as made, automatic as null`() = serving({ Answer(204, "") }) { caller, asked ->
    refreshDepth(caller, photo)
    offerSpatialScene(caller, photo, true)
    offerSpatialScene(caller, photo, false)
    offerSpatialScene(caller, photo, null)
    assertEquals(
      listOf(
        "POST /api/assets/$photo/depth",
        """PUT /api/assets/$photo/spatial-scene {"offered":true}""",
        """PUT /api/assets/$photo/spatial-scene {"offered":false}""",
        """PUT /api/assets/$photo/spatial-scene {"offered":null}""",
      ),
      asked,
    )
  }

  @Test
  fun `a refusal is said as the server's`() = serving({ Answer(400, """{"message":"Spatial Scene is disabled"}""") }) { caller, _ ->
    try {
      refreshDepth(caller, photo)
      fail("answered")
    } catch (e: AppException) {
      assertEquals(AppError.Validation("Spatial Scene is disabled"), e.error)
    }
  }

  @Test
  fun `a face that cannot be read gives no moments, and the others still count`() {
    val good = RemoteId.parse("00000000-0000-4000-8000-0000000000f1")!!
    val gone = RemoteId.parse("00000000-0000-4000-8000-0000000000f2")!!
    serving({
      if ("$good" in it.url.encodedPath) Answer(200, """{"sightings":[{"time":3.0,"score":0.5,"isBest":true,"box":{"x1":0,"y1":0,"x2":1,"y2":1}}]}""")
      else Answer(500, """{"message":"boom"}""")
    }) { caller, _ ->
      assertEquals(listOf(3.0), momentsOf(caller, listOf(gone, good)).map { it.time })
    }
    // None answered: the server is away, which is said, not taken for "no moments".
    serving({ Answer(503, "") }) { caller, _ ->
      try {
        momentsOf(caller, listOf(gone, good))
        fail("answered")
      } catch (e: AppException) {
        assertEquals(AppError.Unreachable, e.error)
      }
    }
  }

  @Test
  fun `only a missing route says a server lists no moments`() {
    val face = RemoteId.parse("00000000-0000-4000-8000-0000000000f1")!!
    serving({ Answer(404, """{"message":"Not Found"}""") }) { caller, _ -> assertTrue("a face gone meanwhile", listsMoments(caller, face)) }
    serving({ Answer(404, """{"message":"Cannot GET /api/faces/$face/sightings"}""") }) { caller, _ -> assertFalse(listsMoments(caller, face)) }
  }
}
