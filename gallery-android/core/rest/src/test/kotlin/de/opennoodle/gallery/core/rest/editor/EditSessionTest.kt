package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.Server
import de.opennoodle.gallery.core.rest.eventually
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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

  private fun Server.session(restored: EditSession.Kept? = null, patienceMs: Long = 60_000, tools: EditTools = this@EditSessionTest.tools) =
    EditSession(photo, tools, EditServer(transport((sessions.state.value as SessionState.Active).session)), edited, scope, restored, patienceMs)

  private fun answers(failEdits: AtomicBoolean = AtomicBoolean(false), down: AtomicBoolean = AtomicBoolean(false)): (String) -> Pair<Int, String> = { call ->
    when {
      down.get() -> 503 to "{}"
      call.startsWith("GET /assets/$photo/edits") -> 200 to """{"assetId":"$photo","edits":[]}"""
      call.startsWith("GET /assets/$photo/adjust") -> 200 to """{"exposure":0,"contrast":0,"saturation":0,"invert":false}"""
      call.startsWith("GET /assets/$photo/markup") -> 404 to "{}"
      call.startsWith("GET /assets/$photo") -> 200 to """{"id":"$photo","type":"IMAGE","exifInfo":{"exifImageWidth":400,"exifImageHeight":300,"orientation":null}}"""
      call.startsWith("PUT /assets/$photo/edits") && failEdits.get() -> 500 to "{}"
      call.startsWith("PUT") || call.startsWith("DELETE") -> 200 to "{}"
      else -> 404 to """{"message":"no"}"""
    }
  }

  private val modern = """"exposure":30,"contrast":0,"saturation":0,"invert":false,"highlights":0,"shadows":0,"warmth":0,"tint":0,"vibrance":0,"fade":0,"vignette":0,"straighten":0"""

  private fun adjusted(answer: String): (String) -> Pair<Int, String> = { call ->
    if (call.startsWith("GET /assets/$photo/adjust")) 200 to "{$answer}" else answers()(call)
  }

  private fun Server.changes() = calls.filter { !it.startsWith("GET") }

  private suspend fun EditSession.ready() = withTimeout(60_000) { state.first { it is EditorState.Ready } as EditorState.Ready }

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
  fun `zeros are sent, so that what a later web editor set stays, and only a reset removes`() = runBlocking {
    Server(me).answering(adjusted(modern)).use { server ->
      val session = server.session(patienceMs = 50)
      val ready = session.ready()
      assertEquals(AdjustSupport(looks = true, straighten = true), ready.support)
      session.change(ready.draft.coloured(Adjust.Neutral))
      assertNull(session.save())
      assertTrue(server.changes().single(), server.changes().single().startsWith("""PUT /assets/$photo/adjust {"exposure":0.0"""))
    }
    Server(me).answering(adjusted(modern)).use { server ->
      val session = server.session(patienceMs = 50)
      session.ready()
      session.reset()
      assertNull(session.save())
      assertEquals(listOf("DELETE /assets/$photo/adjust"), server.changes().map { it.trim() })
    }
  }

  @Test
  fun `new values after a reset do not keep what this app does not know`() = runBlocking {
    Server(me).answering(adjusted("$modern,\"blur\":40")).use { server ->
      val session = server.session(patienceMs = 50)
      assertTrue(session.ready().support.hasMore)
      session.reset()
      session.change((session.state.value as EditorState.Ready).draft.coloured(Adjust(warmth = 12.0)))
      assertNull(session.save())
      val sent = server.changes()
      assertEquals(listOf("DELETE", "PUT"), sent.map { it.substringBefore(' ') })
      assertTrue(sent.last(), "\"warmth\":12.0" in sent.last() && "blur" !in sent.last())
    }
  }

  private val copying = tools.copy(copies = true)
  private val copy = RemoteId(3, 3)

  private fun copies(adjust: String, answer: Pair<Int, String> = 201 to """{"id":"$copy","stackId":"${RemoteId(4, 4)}"}"""): (String) -> Pair<Int, String> = { call ->
    if (call.startsWith("POST /assets/$photo/edits/copy")) answer else adjusted(adjust)(call)
  }

  @Test
  fun `a copy is sent the draft at once, and the photo's own edits are not touched`() = runBlocking {
    Server(me).answering(copies(modern)).use { server ->
      val session = server.session(tools = copying)
      val ready = session.ready()
      assertTrue("saved colours can be copied as they are", ready.canCopy && !ready.hasChanges)
      session.change(ready.draft.turned(1))
      assertNull(session.saveCopy())
      assertEquals(EditorState.Copied(stacked = true), session.state.value)
      val sent = server.changes().single()
      assertTrue(sent, sent.startsWith("""POST /assets/$photo/edits/copy {"edits":[{"action":"rotate","parameters":{"angle":90}}],"adjust":{"exposure":30.0"""))
      assertTrue(sent, "straighten" in sent && "blur" !in sent)
    }
  }

  @Test
  fun `untouched colours are not sent, and a copy may be in no stack`() = runBlocking {
    Server(me).answering(copies(modern.replace("30", "0"), 201 to """{"id":"$copy","stackId":null}""")).use { server ->
      val session = server.session(tools = copying)
      assertTrue("there is nothing to make of the original", !session.ready().canCopy)
      assertNull(session.saveCopy())
      assertEquals(emptyList<String>(), server.changes())
      session.change(session.ready().draft.turned(2))
      assertNull(session.saveCopy())
      assertEquals(EditorState.Copied(stacked = false), session.state.value)
      assertEquals("""POST /assets/$photo/edits/copy {"edits":[{"action":"rotate","parameters":{"angle":180}}]}""", server.changes().single())
    }
  }

  @Test
  fun `a copy keeps what this app does not know, unless a reset took it away`() = runBlocking {
    Server(me).answering(copies("$modern,\"grain\":40")).use { server ->
      val session = server.session(tools = copying)
      session.ready()
      session.reset()
      session.change(session.ready().draft.turned(1))
      assertTrue(session.ready().canCopy)
      session.change(session.ready().draft.coloured(Adjust(warmth = 12.0)))
      assertTrue("new values would bring back what the reset took away", !session.ready().canCopy)
      session.undo()
      assertNull(session.saveCopy())
      assertTrue(server.changes().single(), "adjust" !in server.changes().single())
    }
    Server(me).answering(copies("$modern,\"grain\":40")).use { server ->
      val session = server.session(tools = copying)
      session.change(session.ready().draft.coloured(Adjust.Neutral).turned(1))
      assertNull(session.saveCopy())
      assertTrue("zeros are sent, so the rest stays", "\"adjust\":{\"exposure\":0.0" in server.changes().single())
    }
  }

  @Test
  fun `a copy that fails leaves the draft, and the next save says nothing of it`() = runBlocking {
    Server(me).answering(copies(modern, 500 to "{}")).use { server ->
      val session = server.session(patienceMs = 50, tools = copying)
      session.change(session.ready().draft.turned(1))
      assertEquals(AppError.Unreachable, session.saveCopy())
      val failed = session.ready()
      assertTrue(failed.copyFailed && !failed.saving && failed.hasChanges && failed.canCopy)
      assertNull(session.save())
      assertEquals(EditorState.Saved, session.state.value)
    }
  }

  private val line = """{"kind":"line","color":"#112233","width":8,"opacity":100,"points":[0.1,0.2,0.3,0.4]}"""

  private fun drawn(vararg marks: String): (String) -> Pair<Int, String> = { call ->
    when {
      call.startsWith("GET /assets/$photo/markup") -> 200 to """{"marks":[${marks.joinToString()}]}"""
      call.startsWith("POST /assets/$photo/edits/copy") -> 201 to """{"id":"$copy","stackId":null}"""
      else -> adjusted(modern)(call)
    }
  }

  /** Says where it was asked to draw. */
  private class Drawer : MarkupDrawer {
    val views = mutableListOf<MarkupView>()
    override suspend fun draw(marks: List<MarkupMark>, view: MarkupView, longest: Int): MarkupUpload {
      views += view
      return MarkupUpload(marks, byteArrayOf(1, 2, 3).takeIf { marks.any { it.kind == MarkupKind.Highlighter } }, byteArrayOf(4, 5, 6))
    }
  }

  @Test
  fun `a drawing goes first, and the colours only once the server has laid it on`() = runBlocking {
    Server(me).answering(drawn()).use { server ->
      val session = server.session()
      val ready = session.ready()
      assertTrue(ready.canDraw && !ready.canCopy)
      val mark = MarkupMark(MarkupKind.Highlighter, listOf(0.1, 0.2), "#112233", 28.0, 45.0)
      session.change(ready.draft.coloured(Adjust(exposure = 10.0)))
      session.draw(listOf(mark, MarkupMark(MarkupKind.Text, listOf(0.5, 0.5), text = " ", font = MarkupFont.Hand)), isOpen = false)
      val saving = server.scope.async { session.save(Drawer()) }
      eventually("the drawing is sent") { server.changes().isNotEmpty() }
      assertEquals(
        """PUT /assets/$photo/markup {"marks":[{"kind":"highlighter","color":"#112233","width":28.0,"opacity":45.0,"points":[0.1,0.2]}],"highlight":"AQID","ink":"BAUG"}""",
        server.changes().single(),
      )
      Thread.sleep(300)
      assertEquals("the colours wait", 1, server.changes().size)
      edited.emit(photo)
      assertNull(saving.await())
      assertTrue(server.changes()[1].startsWith("PUT /assets/$photo/adjust"))
      assertEquals(2, server.changes().size)
    }
  }

  @Test
  fun `a turn draws the writing anew, a colour does not`() = runBlocking {
    for ((turned, sent) in listOf(true to listOf("markup", "edits"), false to listOf("adjust"))) {
      Server(me).answering(drawn(line)).use { server ->
        val session = server.session(patienceMs = 50)
        val draft = session.ready().draft
        assertEquals(listOf(MarkupMark(MarkupKind.Line, listOf(0.1, 0.2, 0.3, 0.4), "#112233", 8.0)), draft.marks)
        session.change(if (turned) draft.turned(1) else draft.coloured(Adjust(warmth = 10.0)))
        val drawer = Drawer()
        assertNull(session.save(drawer))
        assertEquals(sent, server.changes().map { it.substringBefore(" {").substringAfterLast('/') })
        assertEquals(if (turned) listOf(MarkupView(400.0, 300.0, rotation = 90)) else emptyList(), drawer.views)
      }
    }
  }

  @Test
  fun `a reset removes the drawing`() = runBlocking {
    Server(me).answering(drawn(line)).use { server ->
      val session = server.session(patienceMs = 50)
      assertTrue(session.ready().canReset)
      session.reset()
      assertNull(session.save())
      assertTrue("${server.changes()}", server.changes().first().trim() == "DELETE /assets/$photo/markup")
    }
  }

  @Test
  fun `a server without drawings is sent none`() = runBlocking {
    Server(me).answering(adjusted(modern)).use { server ->
      val session = server.session(patienceMs = 50)
      assertTrue(!session.ready().canDraw && !session.ready().hasUnknownMarks)
      session.change(session.ready().draft.turned(1))
      assertNull(session.save())
      assertTrue(server.changes().none { "markup" in it })
    }
    // Nor one that answers with something else.
    Server(me).answering { call -> if ("/markup" in call) 200 to "{}" else adjusted(modern)(call) }.use { server -> assertTrue(!server.session(patienceMs = 50).ready().canDraw) }
  }

  @Test
  fun `a drawing of a kind this app does not know stays as it is`() = runBlocking {
    for (unknown in listOf(line.replace("line", "spiral"), line.replace("\"color\"", "\"font\":\"runes\",\"color\""))) {
      Server(me).answering(drawn(line, unknown)).use { server ->
        val session = server.session(patienceMs = 50, tools = copying)
        val ready = session.ready()
        assertTrue(ready.hasUnknownMarks && !ready.canDraw && !ready.offersCopy)
        assertEquals(1, ready.draft.marks.size)
        session.change(ready.draft.turned(1))
        assertNull(session.save())
        assertEquals(listOf("PUT /assets/$photo/edits"), server.changes().map { it.substringBefore(" {") })
      }
    }
  }

  @Test
  fun `a copy takes the drawing with it, drawn as the copy is turned`() = runBlocking {
    Server(me).answering(drawn(line)).use { server ->
      val session = server.session(tools = copying)
      assertTrue("a drawing alone can be copied", session.ready().canCopy)
      session.change(session.ready().draft.straightened(5.0))
      val drawer = Drawer()
      assertNull(session.saveCopy(drawer))
      val sent = server.changes().single()
      assertTrue(sent, sent.endsWith(""","markup":{"marks":[{"kind":"line","color":"#112233","width":8.0,"opacity":100.0,"points":[0.1,0.2,0.3,0.4]}],"ink":"BAUG"}}"""))
      assertEquals(listOf(MarkupView(400.0, 300.0, 5.0)), drawer.views)
    }
  }

  @Test
  fun `an older server is sent only what it knows`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val session = server.session(patienceMs = 50)
      val ready = session.ready()
      assertEquals(AdjustSupport(), ready.support)
      session.change(ready.draft.coloured(Adjust(exposure = 30.0)))
      assertNull(session.save())
      assertEquals(listOf("""PUT /assets/$photo/adjust {"exposure":30.0,"contrast":0.0,"saturation":0.0,"invert":false}"""), server.changes())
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
  fun `asked again the moment it failed, it opens`() = runBlocking {
    val down = AtomicBoolean(true)
    Server(me).answering(answers(down = down)).use { server ->
      val session = server.session()
      // Unconfined: runs where the failure is set, before the attempt that failed has ended.
      withTimeout(60_000) {
        launch(Dispatchers.Unconfined) {
          session.state.first { it is EditorState.Failed }
          down.set(false)
          session.load()
        }.join()
      }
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
