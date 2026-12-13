package de.opennoodle.gallery.core.rest.extras

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * Spatial Scene and the moments of people in videos against what three real servers answered (`tools/record_extras.py`): the
 * current Gallery release, one from before either, and stock Immich. Per-photo choices came after the current release; what it
 * answers when asked anyway is recorded, and what the next one answers is [SpatialChoicesTest]'s.
 */
@RunWith(Parameterized::class)
class ExtrasContractTest(private val server: String) {
  private val fixtures = File(System.getProperty("gallery.contracts"), "extras/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject.mapValues { RemoteId.parse(it.value.jsonPrimitive.content)!! }
  private fun id(name: String) = world.getValue(name)
  private val isCurrent get() = server == "gallery"

  private fun asking(block: suspend (ApiCaller) -> Unit) = runBlocking {
    val web = MockWebServer()
    val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it != "world" }, once = false)
    web.dispatcher = contract
    web.start()
    try {
      block(ApiCaller(HttpTransport(OkHttpClient().patient(), { web.url("/api") })))
      assertEquals(emptyList<String>(), contract.unmatched)
    } finally {
      web.close()
    }
  }

  @Test
  fun `a photo with a depth map is offered while the server has Spatial Scene on, and no other`() = asking { caller ->
    val deep = spatialFactsOf(caller, id("deep"), id("me"))
    assertEquals(isCurrent, deep.isOffered)
    assertFalse(spatialFactsOf(caller, id("flat"), id("me")).isOffered)
    assertFalse("a video is never offered", spatialFactsOf(caller, id("film"), id("me")).isOffered)
  }

  @Test
  fun `no server here lets a photo's choice be made, so its actions are not offered`() = asking { caller ->
    for (photo in listOf("deep", "flat")) {
      val facts = spatialFactsOf(caller, id(photo), id("me"))
      assertFalse(photo, facts.hasChoice)
      assertFalse(photo, facts.mayChange)
    }
  }

  @Test
  fun `the current release does not say when a depth map was made, which keeps the map's address as it is`() = asking { caller ->
    assertNull(spatialFactsOf(caller, id("deep"), id("me")).depthVersion)
  }

  @Test
  fun `asked anyway, a server without per-photo choices says it has no such thing`() = asking { caller ->
    for (call in listOf<suspend () -> Unit>({ refreshDepth(caller, id("deep")) }, { offerSpatialScene(caller, id("flat"), true) })) {
      try {
        call()
        fail("answered")
      } catch (e: AppException) {
        assertEquals(AppError.Unsupported, e.error)
      }
    }
  }

  @Test
  fun `a video's people are its faces by person, those of nobody left out`() = asking { caller ->
    val people = peopleInVideo(caller, id("film"))
    assertEquals(listOf(id("alex") to "Alex", id("bo") to "Bo"), people.map { it.person to it.name })
    assertEquals(listOf(id("first"), id("second")), people.first().faces)
  }

  @Test
  fun `only the current release lists moments, which the first face asked tells`() = asking { caller ->
    assertEquals(isCurrent, listsMoments(caller, id("first")))
  }

  @Test
  fun `a person's moments are those of all their faces, in time order, with one starred`() {
    if (!isCurrent) return
    asking { caller ->
      val moments = momentsOf(caller, listOf(id("first"), id("second")))
      assertEquals(listOf(.5, 1.5, 2.5), moments.map { it.time })
      assertEquals(listOf(id("first"), id("second"), id("first")), moments.map { it.face })
      assertEquals("the best view the detector was surest of", moments[1].key, starredMoment(moments))
      assertEquals(MomentBox(.125f, .125f, .375f, .5f), moments[0].box)
      assertEquals(1500L, moments[1].positionMs)
    }
  }

  @Test
  fun `a face seen on the poster only has no moments`() {
    if (!isCurrent) return
    asking { caller -> assertEquals(emptyList<VideoMoment>(), momentsOf(caller, listOf(faceOfBo()))) }
  }

  private fun faceOfBo(): RemoteId {
    val faces = Json.parseToJsonElement(File(fixtures, "011-faces.json").readText()).jsonObject.getValue("response").jsonObject.getValue("body")
    return (faces as kotlinx.serialization.json.JsonArray).map { it.jsonObject }.first {
      it["person"]?.let { p -> (p as? kotlinx.serialization.json.JsonObject)?.get("id")?.jsonPrimitive?.content } == "${id("bo")}"
    }.getValue("id").jsonPrimitive.content.let { RemoteId.parse(it)!! }
  }

  @Test
  fun `the routes the app asks pictures at answer a picture on the current release only`() {
    // The pictures go through the image loader (`ImageSubject.Depth`, `ImageSubject.Moment`); here only their answers.
    fun answer(name: String) = Json.parseToJsonElement(File(fixtures, name).readText()).jsonObject.getValue("response").jsonObject.getValue("status").jsonPrimitive.content.toInt()
    assertEquals(if (isCurrent) 200 else 404, answer("005-depth.json"))
    assertEquals(404, answer("006-depth-none.json"))
    assertEquals(if (isCurrent) 200 else 404, answer("017-sighting-picture.json"))
    assertTrue(answer("018-sighting-picture-elsewhere.json") >= 400)
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
