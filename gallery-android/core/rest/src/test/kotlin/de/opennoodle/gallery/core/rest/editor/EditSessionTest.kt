package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.Server
import de.opennoodle.gallery.core.rest.eventually
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** The editor's session: how it opens, what it sends in which order, and what a failure leaves. */
class EditSessionTest {
  private val me = RemoteId(1, 1)
  private val photo = RemoteId(2, 2)
  private val tools = EditTools(transforms = true, adjust = true)
  private val edited = MutableSharedFlow<RemoteId>(extraBufferCapacity = 8)

  private fun Server.session(restored: EditSession.Kept? = null, patienceMs: Long = 60_000) =
    EditSession(photo, tools, EditServer(transport((sessions.state.value as SessionState.Active).session)), edited, scope, restored, patienceMs)

  private fun answers(failEdits: AtomicBoolean = AtomicBoolean(false), down: AtomicBoolean = AtomicBoolean(false)): (String) -> Pair<Int, String> = { call ->
    when {
      down.get() -> 503 to "{}"
      call.startsWith("GET /assets/$photo/edits") -> 200 to """{"assetId":"$photo","edits":[]}"""
      call.startsWith("GET /assets/$photo/adjust") -> 200 to """{"exposure":0,"contrast":0,"saturation":0,"invert":false}"""
      call.startsWith("GET /assets/$photo") -> 200 to """{"id":"$photo","type":"IMAGE","exifInfo":{"exifImageWidth":400,"exifImageHeight":300,"orientation":null}}"""
      call.startsWith("PUT /assets/$photo/edits") && failEdits.get() -> 500 to "{}"
      call.startsWith("PUT") || call.startsWith("DELETE") -> 200 to "{}"
      else -> 404 to """{"message":"no"}"""
    }
  }

  private suspend fun EditSession.ready() = withTimeout(60_000) { state.first { it is EditorState.Ready } as EditorState.Ready }

  @Test
  fun `whether a photo of somebody else's may be edited is asked, and only an answer that names it is a yes`() = runBlocking {
    val another = RemoteId(3, 3)
    for ((named, may) in listOf("" to false, "\"$another\"" to false, "\"$another\",\"$photo\"" to true)) {
      Server(me).answering { 200 to """{"editableAssetIds":[$named]}""" }.use { server ->
        assertEquals(named, may, EditServer(server.transport((server.sessions.state.value as SessionState.Active).session)).mayEdit(photo))
        assertEquals(listOf("""POST /assets/editable {"assetIds":["$photo"]}"""), server.calls.toList())
      }
    }
  }

  @Test
  fun `colours go first, and the crop only once the server has drawn them`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val session = server.session()
      session.change(session.ready().draft.copy(adjust = Adjust(exposure = 30.0)).turned(1))
      val saving = server.scope.async { session.save() }
      eventually("the colours are sent") { server.calls.any { it.startsWith("PUT /assets/$photo/adjust") } }
      Thread.sleep(300)
      assertTrue("the turn waits for the colours' pictures", server.calls.none { it.startsWith("PUT /assets/$photo/edits") })
      edited.emit(photo)
      eventually("then the turn") { server.calls.any { it.startsWith("PUT /assets/$photo/edits") } }
      edited.emit(photo)
      assertNull(saving.await())
      assertEquals(EditorState.Saved, session.state.value)
      assertEquals("""PUT /assets/$photo/edits {"edits":[{"action":"rotate","parameters":{"angle":90}}]}""", server.calls.last())
    }
  }

  @Test
  fun `only what changed is sent`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val session = server.session(patienceMs = 50)
      session.change(session.ready().draft.cropped(CropBox(0.0, 0.0, 0.5, 1.0)).copy(ratio = CropRatio.Square))
      assertNull(session.save())
      assertEquals(listOf("""PUT /assets/$photo/edits {"edits":[{"action":"crop","parameters":{"x":0,"y":0,"width":200,"height":300}}]}"""), server.calls.filter { !it.startsWith("GET") })
    }
  }

  @Test
  fun `a server that never says the pictures are ready holds nobody up for longer than its patience`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val session = server.session(patienceMs = 100)
      session.change(session.ready().draft.turned(2))
      val started = System.nanoTime()
      assertNull(session.save())
      assertTrue((System.nanoTime() - started) / 1_000_000 < 30_000)
      assertEquals(EditorState.Saved, session.state.value)
    }
  }

  @Test
  fun `what was saved before a failure stays saved, and only the rest is sent again`() = runBlocking {
    val failEdits = AtomicBoolean(true)
    Server(me).answering(answers(failEdits)).use { server ->
      val session = server.session(patienceMs = 50)
      session.change(session.ready().draft.copy(adjust = Adjust(contrast = -20.0)).flippedVertically())
      assertEquals(AppError.Unreachable, session.save())
      val failed = session.state.value as EditorState.Ready
      assertEquals(AppError.Unreachable, failed.error)
      assertEquals("the draft is kept", Adjust(contrast = -20.0), failed.draft.adjust)
      assertEquals("the colours were saved", Adjust(contrast = -20.0), failed.original.adjust)
      assertTrue(failed.hasChanges)
      failEdits.set(false)
      server.calls.clear()
      assertNull(session.save())
      assertEquals(listOf("PUT /assets/$photo/edits"), server.calls.map { it.substringBefore(" {") })
    }
  }

  @Test
  fun `without the server it does not open, and opens when asked again`() = runBlocking {
    val down = AtomicBoolean(true)
    Server(me).answering(answers(down = down)).use { server ->
      val session = server.session()
      val failed = withTimeout(60_000) { session.state.first { it is EditorState.Failed } }
      assertEquals(EditorState.Failed(AppError.Unreachable), failed)
      down.set(false)
      session.load()
      assertTrue(session.ready().original == EditDraft())
    }
  }

  @Test
  fun `after the process ended it shows what it showed, and undo goes on`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val history = EditHistory(EditDraft()).changed(EditDraft().turned(1)).changed(EditDraft().turned(1).copy(adjust = Adjust(invert = true)))
      val session = server.session(EditSession.Kept("$photo", history))
      val ready = session.ready()
      assertEquals(history.present, ready.draft)
      assertEquals(EditDraft(), ready.original)
      session.undo()
      assertEquals(EditDraft().turned(1), (session.state.value as EditorState.Ready).draft)
    }
  }

  @Test
  fun `nothing changes while it saves`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val session = server.session()
      session.change(session.ready().draft.turned(1))
      val saving = server.scope.async { session.save() }
      eventually("saving") { (session.state.value as? EditorState.Ready)?.saving == true || session.state.value == EditorState.Saved }
      session.change(EditDraft().turned(3))
      session.undo()
      edited.emit(photo)
      assertNull(saving.await())
      assertTrue(server.calls.none { it.contains("\"angle\":270") })
    }
  }
}
