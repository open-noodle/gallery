package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.http.HttpTransport
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.rest.ApiCaller
import de.opennoodle.gallery.core.rest.connect.ServerFacts
import de.opennoodle.gallery.core.rest.connect.ServerFeatures
import de.opennoodle.gallery.core.rest.connect.ServerVersion
import de.opennoodle.gallery.core.rest.patient
import de.opennoodle.gallery.testing.ContractDispatcher
import de.opennoodle.gallery.testing.ContractFixtures
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File

/**
 * The editor against what three real servers answered (`tools/record_editor.py`): the current Gallery, an older one and stock
 * Immich. Each request the app makes has to equal one that was recorded, body and all; what a server lacks is never asked of it.
 */
@RunWith(Parameterized::class)
class EditContractTest(private val server: String) {
  private val fixtures = File(System.getProperty("gallery.contracts"), "editor/$server")
  private val world = Json.parseToJsonElement(File(fixtures, "world.json").readText()).jsonObject
  private val photo = RemoteId.parse(world.getValue("photo").jsonPrimitive.content)!!
  private val video = RemoteId.parse(world.getValue("video").jsonPrimitive.content)!!

  private fun answer(name: String): JsonObject = Json.parseToJsonElement(File(fixtures, name).readText()).jsonObject.getValue("response").jsonObject

  private val facts = ServerFacts(
    ApiCaller.json.decodeFromJsonElement(ServerVersion.serializer(), answer("001-server-version.json").getValue("body")),
    ApiCaller.json.decodeFromJsonElement(ServerFeatures.serializer(), answer("002-server-features.json").getValue("body")),
  )
  private val tools = EditorServer.of(facts)
  private val isGallery = server == "gallery"

  private fun asking(vararg only: String, block: suspend Scene.() -> Unit) = runBlocking {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val web = MockWebServer()
    val contract = ContractDispatcher(ContractFixtures.load(fixtures) { it.drop(4) in only }, once = true)
    web.dispatcher = object : Dispatcher() {
      // None of these servers knew drawings yet: they answer as to any address they do not have.
      override fun dispatch(request: RecordedRequest) =
        if (request.url.encodedPath.endsWith("/markup")) MockResponse(404, Headers.headersOf("Content-Type", "application/json"), """{"message":"Not Found"}""")
        else contract.dispatch(request)
    }
    web.start()
    try {
      block(Scene(EditServer(HttpTransport(OkHttpClient().patient(), { web.url("/api") })), scope))
      assertEquals(emptyList<String>(), contract.unmatched)
      assertEquals("every answer was asked for", only.toSet(), contract.served.map { it.drop(4) }.toSet())
    } finally {
      scope.cancel()
      web.close()
    }
  }

  private class Scene(val server: EditServer, val scope: CoroutineScope) {
    val edited = MutableSharedFlow<RemoteId>(extraBufferCapacity = 8)

    fun session(photo: RemoteId, tools: EditTools) = EditSession(photo, tools, server, edited, scope, patienceMs = 200)
  }

  private suspend fun EditSession.ready(): EditorState.Ready = withTimeout(10_000) { state.first { it !is EditorState.Loading } } as? EditorState.Ready
    ?: throw AssertionError("not ready: ${state.value}")

  private val photoTools get() = EditTools(transforms = tools.transforms, adjust = tools.adjust)

  @Test
  fun `each server has the tools it answers to`() {
    assertEquals(EditorServer(transforms = true, adjust = isGallery, trim = isGallery), tools)
  }

  @Test
  fun `an unedited photo opens as it was taken, with its size before edits`() = asking(*listOfNotNull("photo", "edits-none", "adjust-none".takeIf { isGallery }).toTypedArray()) {
    val ready = session(photo, photoTools).ready()
    assertEquals(PhotoSize(8, 8), ready.size)
    assertEquals(EditDraft(), ready.original)
    assertTrue(!ready.hasChanges && !ready.transformsLocked)
  }

  @Test
  fun `a crop, a mirror and a turn are sent in the server's order and read back alike`() = asking("photo", "edits-none", "edits-save") {
    val session = session(photo, EditTools(transforms = true))
    val ready = session.ready()
    session.change(ready.draft.cropped(CropBox(0.125, 0.25, 0.75, 0.75)).flippedHorizontally().turned(-1).turned(2))
    edited.tryEmit(photo)
    assertNull(session.save())
    assertEquals(EditorState.Saved, session.state.value)
  }

  @Test
  fun `an edited photo opens with its edits, and its size is still the one before them`() = asking("photo-edited", "edits-saved") {
    val ready = session(photo, EditTools(transforms = true)).ready()
    // The server's own width and height are of the edited picture (4 by 5); the crop is of the 8 by 8 one.
    assertEquals(PhotoSize(8, 8), ready.size)
    assertEquals(TransformEdits(CropBox(0.125, 0.25, 0.75, 0.75), Orientation(1, mirrored = true)), ready.original.transform)
  }

  @Test
  fun `a quick turn from a selection keeps the crop and the mirror`() = asking("edits-saved", "edits-turned") {
    val turned = Rotations(server).turn(listOf(photo), 90)
    assertEquals(listOf(photo), turned.turned)
    assertTrue(turned.failed.isEmpty())
  }

  @Test
  fun `going back to the photo as taken removes the edits`() = asking("photo-edited", "edits-saved", "edits-remove") {
    val session = session(photo, EditTools(transforms = true))
    session.ready()
    session.reset()
    assertNull(session.save())
  }

  @Test
  fun `what the server refuses comes back as its reason, and nothing is lost`() =
    asking("edits-crop-too-large", "edits-of-a-stranger", "edits-of-a-video") {
      suspend fun refused(block: suspend () -> Unit): AppError = try {
        block()
        throw AssertionError("not refused")
      } catch (e: AppException) {
        e.error
      }
      assertEquals(AppError.Validation("Crop parameters are out of bounds"), refused { server.saveEdits(photo, listOf(EditAction.Crop(4, 0, 8, 8))) })
      // The stranger's request is the owner's: only who asks differs, and the owner's answer is not served here.
      assertEquals(AppError.Validation("Not found or no asset.edit.create access"), refused { server.saveEdits(photo, listOf(EditAction.Rotate(90))) })
      assertEquals(AppError.Validation("Only images can be edited"), refused { server.saveEdits(video, listOf(EditAction.Rotate(90))) })
    }

  @Test
  fun `colours are saved apart from the edits, and neutral ones are removed`() {
    if (!isGallery) return
    asking("photo", "edits-none", "adjust-none", "adjust-save") {
      val session = session(photo, photoTools)
      session.change(session.ready().draft.copy(adjust = Adjust(20.0, -10.0, 35.5)))
      assertNull(session.save())
    }
    asking("photo", "edits-none", "adjust-saved", "adjust-remove") {
      val session = session(photo, photoTools)
      val ready = session.ready()
      assertEquals(Adjust(20.0, -10.0, 35.5), ready.original.adjust)
      session.reset()
      assertNull(session.save())
    }
  }

  @Test
  fun `a video is trimmed and the trim removed, in seconds of the original`() {
    if (!isGallery) return
    asking("video", "trim-none", "trim-save") {
      val session = session(video, EditTools(trim = true))
      val ready = session.ready()
      assertEquals(Trim.whole(4_000), ready.original.trim)
      session.change(ready.draft.copy(trim = ready.draft.trim!!.startingAt(500).endingAt(2_250)))
      assertNull(session.save())
    }
    asking("video", "trim-saved", "trim-remove") {
      val session = session(video, EditTools(trim = true))
      val ready = session.ready()
      assertEquals(Trim(500, 2_250, 4_000), ready.original.trim)
      session.change(ready.draft.copy(trim = ready.draft.trim!!.whole()))
      assertNull(session.save())
    }
  }

  /** The app never asks these, as [tools] says; were it to, the answer says the route is not there, not that nothing is. */
  @Test
  fun `an older Gallery and stock Immich have no colours and no trims`() {
    if (isGallery) return
    asking("adjust-none", "trim-none") {
      for (ask in listOf<suspend () -> Unit>({ server.adjust(photo) }, { server.trim(video) })) {
        try {
          ask()
          fail("answered")
        } catch (e: AppException) {
          assertEquals(AppError.Unsupported, e.error)
        }
      }
    }
  }

  @Test
  fun `without a session nothing is told`() = asking("no-token") {
    try {
      server.edits(photo)
      fail("answered")
    } catch (e: AppException) {
      assertEquals(AppError.Unauthorized, e.error)
    }
  }

  companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun servers() = listOf("gallery", "old", "immich")
  }
}
