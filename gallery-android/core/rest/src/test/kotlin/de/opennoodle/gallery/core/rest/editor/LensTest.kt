package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

/** Lenses among the marks of a photo, and what the server is told about them. The iPhone app has the same tests. */
class LensTest {
  private val canvas = MarkupCanvas(MarkupView(600.0, 400.0), picture = { 80.0 to 40.0 }) { _, _, size -> size }
  private val whole = MarkupBox(0.0, 0.0, 600.0, 400.0)
  private val faces = listOf(listOf(.2, .3, .3, .3), listOf(.6, .4, .7, .4))
  private val pen = MarkupMark(MarkupKind.Pen, listOf(.1, .1))

  private fun MarkupDraft.wear(lens: LensId?, faces: List<List<Double>> = this@LensTest.faces, text: String = "14:05", on: MarkupCanvas = canvas) =
    choose(lens, faces, text, whole, on)

  @Test
  fun `a lens is put on every face, and another one where the last one was`() {
    val worn = MarkupDraft(listOf(pen)).showLenses(true).wear(LensId.Cat)
    assertEquals(listOf(pen) + faces.map { MarkupMark(MarkupKind.Lens, it, "#ffffff", 1.0, lens = LensId.Cat) }, worn.marks)
    assertNull("nothing covers the face", worn.selection)
    val moved = worn.press(canvas.box(worn.marks[1]).let { MarkupPoint(it.x + it.width / 2, it.y + it.height / 2) }, 8.0, 18.0, canvas)
      .drag(MarkupPoint(300.0, 200.0), 8.0, canvas).release()
    assertTrue(moved.marks[1].points != faces[0])
    val other = moved.setLensStrength(40.0).wear(LensId.Shades)
    assertEquals(moved.marks.drop(1).map { it.points }, other.lenses.map { it.points })
    assertEquals(listOf(40.0, 40.0), other.lenses.map { it.opacity })
    assertEquals(listOf(pen), other.wear(null).marks)
  }

  @Test
  fun `without a face it goes in the middle, to be pulled onto the eyes`() {
    val worn = MarkupDraft(emptyList()).showLenses(true).wear(LensId.Cat, emptyList())
    assertEquals(0, worn.selection)
    val (left, right) = MarkupMark.places(worn.marks.single().points)
    assertTrue(left.x < right.x)
    assertEquals(.5, (left.x + right.x) / 2, 1e-4)
    val pulled = worn.press(MarkupPoint(right.x * 600, right.y * 400), 8.0, 18.0, canvas).drag(MarkupPoint(480.0, 100.0), 8.0, canvas).release()
    val eyes = MarkupMark.places(pulled.marks.single().points)
    assertEquals("only that eye moves", left, eyes[0])
    assertEquals(MarkupPoint(.8, .25), eyes[1])
  }

  /** On a mirrored photo its left eye is on the right, or it would stand on its head. */
  @Test
  fun `it stands upright however the photo is turned and mirrored`() {
    for (turn in listOf(0, 90, 180, 270)) for (across in listOf(false, true)) for (down in listOf(false, true)) {
      val view = MarkupView(600.0, 400.0, 0.0, across, down, turn)
      val mark = MarkupDraft(emptyList()).wear(LensId.Cat, emptyList(), on = MarkupCanvas(view) { _, _, size -> size }).marks.single()
      val face = LensFace(mark, view)
      fun shown(down: Double) = face.place(0.0, down).let { view.toFrame(MarkupPoint(it.x / view.width, it.y / view.height)) }
      val under = face.below(view)
      val between = shown(0.0)
      // What is below the eyes on the face is on the side of the frame that the screen shows below.
      val chin = shown(1.0)
      assertTrue("$turn $across $down", (chin.x - between.x) * (under.place.x - between.x) + (chin.y - between.y) * (under.place.y - between.y) > 0)
    }
  }

  @Test
  fun `drawing and lenses do not touch each other`() {
    val drawing = MarkupDraft(listOf(pen)).choose(MarkupTool.Highlighter)
    val lenses = drawing.showLenses(true).wear(LensId.Cat, listOf(listOf(.05, .1, .15, .1)))
    assertNull("a finger on the pen's line", lenses.press(MarkupPoint(580.0, 380.0), 8.0, 18.0, canvas).selection)
    assertEquals(1, lenses.press(MarkupPoint(60.0, 40.0), 8.0, 18.0, canvas).selection)
    val back = lenses.showLenses(false)
    assertEquals(MarkupTool.Highlighter, back.tool)
    assertEquals("the lens is over it", 0, back.choose(MarkupTool.Select).press(MarkupPoint(60.0, 40.0), 8.0, 18.0, canvas).selection)
  }

  @Test
  fun `typing is one step, and an empty text leaves the lens`() {
    val worn = MarkupDraft(emptyList()).wear(LensId.Time)
    assertEquals("14:05", worn.lenses.first().text)
    val typed = worn.showLenses(true).setLensText("x".repeat(60))
    assertTrue(typed.isOpen && typed.lenses.all { it.text!!.length == 40 })
    val empty = typed.setLensText("").finishText()
    assertFalse(empty.isOpen)
    assertEquals(2, empty.lenses.size)
    assertNull("the cat says nothing", MarkupDraft(emptyList()).wear(LensId.Cat).lenses.first().text)
  }

  @Test
  fun `an uploaded sticker has its own shape and one corner to pull`() {
    val added = MarkupDraft(emptyList()).addPicture("one", whole, canvas)
    val mark = added.marks.single()
    assertEquals(MarkupKind.Picture to "one", mark.kind to mark.picture)
    val box = canvas.box(mark)
    assertEquals(2.0, box.width / box.height, 1e-6)
    assertEquals(400 * .28, box.width, 1.0)
    assertTrue(mark.hasOwnColors && !mark.isSticker)
    assertEquals("and lenses are not added this way", added.marks, added.add(MarkupKind.Lens, whole, canvas).marks)
  }

  private val me = RemoteId(1, 1)
  private val photo = RemoteId(2, 2)

  private fun answers(marks: String = "", pictures: String = "[]", stickers: Pair<Int, String> = 200 to """[{"id":"one"}]"""): (String) -> Pair<Int, String> = { call ->
    when {
      call.startsWith("GET /assets/$photo/markup/faces") -> 200 to """{"faces":[{"eyes":[0.2,0.3,0.3,0.3]},{"eyes":[0.1]}]}"""
      call.startsWith("GET /assets/$photo/markup") -> 200 to """{"marks":[$marks],"pictures":$pictures}"""
      call.startsWith("GET /assets/$photo/edits") -> 200 to """{"assetId":"$photo","edits":[]}"""
      call.startsWith("GET /assets/$photo/adjust") -> 200 to """{"exposure":0,"contrast":0,"saturation":0,"invert":false}"""
      call.startsWith("GET /assets/$photo") ->
        200 to """{"id":"$photo","type":"IMAGE","localDateTime":"2026-06-01T14:05:00.000Z","exifInfo":{"exifImageWidth":400,"exifImageHeight":300}}"""
      call.startsWith("GET /stickers") -> stickers
      call.startsWith("POST /stickers") -> 201 to """{"id":"new"}"""
      else -> 200 to "{}"
    }
  }

  private suspend fun Server.opened(keep: suspend (Map<String, ByteArray>) -> Set<String> = { it.keys }): Pair<EditSession, EditorState.Ready> {
    val session = EditSession(photo, EditTools(transforms = true, adjust = true), calls(), emptyFlow(), scope, patienceMs = 50, keepPictures = keep)
    return session to withTimeout(60_000) { session.state.first { it is EditorState.Ready } as EditorState.Ready }
  }

  private fun Server.calls() = EditServer(transport((sessions.state.value as SessionState.Active).session))

  @Test
  fun `only a server that knows them is offered lenses`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val (session, ready) = server.opened()
      assertTrue(ready.canWear)
      assertEquals(LocalTime.of(14, 5), ready.takenHere)
      assertEquals("a face without both eyes is none", listOf(listOf(.2, .3, .3, .3)), session.eyes())
    }
    Server(me).answering(answers(stickers = 404 to "{}")).use { server ->
      val ready = server.opened().second
      assertTrue(ready.canDraw && !ready.canWear)
    }
  }

  @Test
  fun `a lens is sent with what it bends, and a sticker by its id`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val view = MarkupView(400.0, 300.0)
      val marks = listOf(MarkupMark(MarkupKind.Picture, listOf(.5, .5), width = 200.0, picture = "one"), MarkupDraft(emptyList()).wear(LensId.BigMouth).marks[0])
      server.calls().saveMarkup(photo, MarkupUpload(marks, null, byteArrayOf(1), marks.map { LensBend.of(it, view) }))
      val sent = server.calls.single { it.startsWith("PUT") }
      assertTrue(sent, "\"picture\":\"one\"" in sent && "\"lens\":\"big_mouth\"" in sent)
      assertEquals("only of the one that bends", 1, Regex("\"bends\":").findAll(sent).count())
      assertTrue(sent, "\"across\":" in sent && "\"down\":" in sent)
    }
  }

  private fun mark(kind: String, more: String, points: String = "0.4,0.4,0.6,0.4") =
    """{"kind":"$kind","color":"#ffffff","width":200,"opacity":100,"points":[$points],$more}"""

  @Test
  fun `what this app cannot draw closes the drawing`() = runBlocking {
    val sticker = mark("picture", "\"picture\":\"theirs\"", "0.5,0.5")
    val file = """[{"id":"theirs","data":"AQID"}]"""
    suspend fun unknown(marks: String, pictures: String = "[]", keep: suspend (Map<String, ByteArray>) -> Set<String> = { it.keys }) =
      Server(me).answering(answers(marks, pictures)).use { it.opened(keep).second }.let { ready -> ready.hasUnknownMarks.also { assertEquals(!it, ready.canDraw) } }
    assertFalse(unknown(mark("lens", "\"lens\":\"cat\"")))
    assertTrue("a newer server's", unknown(mark("lens", "\"lens\":\"dragon\"")))
    assertTrue("without its eyes", unknown(mark("lens", "\"lens\":\"cat\"", "0.5,0.5")))
    assertFalse(unknown(sticker, file))
    assertTrue("without its picture", unknown(sticker))
    assertTrue("with a broken one", unknown(sticker, file) { emptySet() })
  }

  @Test
  fun `uploaded stickers are listed, added and deleted`() = runBlocking {
    Server(me).answering(answers()).use { server ->
      val stickers = StickerServer(server.transport((server.sessions.state.value as SessionState.Active).session)) { id -> id.encodeToByteArray() }
      assertEquals(listOf("one"), stickers.list())
      assertEquals("one", stickers.picture("one").decodeToString())
      assertEquals("new", stickers.add(byteArrayOf(1, 2, 3)))
      stickers.remove("one")
      assertEquals(listOf("""POST /stickers {"picture":"AQID"}""", "DELETE /stickers/one"), server.calls.filter { !it.startsWith("GET") }.map { it.trim() })
    }
    Server(me).answering(answers(stickers = 404 to "{}")).use { server ->
      val stickers = StickerServer(server.transport((server.sessions.state.value as SessionState.Active).session)) { byteArrayOf() }
      assertThrows(AppException::class.java) { runBlocking { stickers.list() } }
    }
    Unit
  }
}
