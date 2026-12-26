package de.opennoodle.gallery.core.rest.editor

import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.core.model.SessionState
import de.opennoodle.gallery.core.rest.Server
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Portrait tool keeps, and what it asks and tells the server. How it draws is [PortraitFixtureTest]'s. */
class PortraitTest {
  private val me = RemoteId(1, 1)
  private val photo = RemoteId(2, 2)

  /** Near on the left, far on the right. */
  private val depth = DepthMap(ByteArray(100 * 50) { if (it % 100 < 50) 204.toByte() else 51 }, 100, 50)
  private val aim = PortraitAim(focus = 80.0, lightX = 0.25, lightY = 0.4, lightSize = 0.2)
  private val size = PhotoSize(400, 200)

  @Test
  fun `the first change is aimed at the subject, and later ones keep what was chosen`() {
    val first = EditDraft().portrayed(aim) { it.copy(blur = 30.0) }
    assertEquals(Portrait(blur = 30.0, focus = 80.0, lightX = 0.25, lightY = 0.4, lightSize = 0.2), first.adjust.portrait)
    val moved = first.portrayed(aim) { it.copy(focus = 10.0) }.portrayed(aim) { it.lit(PortraitLight.Stage) }
    assertEquals(10.0, moved.adjust.portrait.focus, 0.0)
    assertEquals(100.0, moved.adjust.portrait.lightStrength, 0.0)
  }

  @Test
  fun `a portrait that does nothing is none`() {
    val none = EditDraft().portrayed(aim) { it.copy(blur = 30.0) }.portrayed(aim) { it.copy(blur = 0.0) }
    assertEquals(EditDraft(), none)
    assertEquals(EditDraft(), EditDraft().portrayed(aim) { it.lit(PortraitLight.Studio) }.portrayed(aim) { it.lit(PortraitLight.Natural) })
  }

  @Test
  fun `a light of a certain strength stays that strong in another`() {
    val half = Portrait.None.lit(PortraitLight.Studio).copy(lightStrength = 40.0)
    assertEquals(40.0, half.lit(PortraitLight.HighKey).lightStrength, 0.0)
  }

  @Test
  fun `a tap blurs what is as far as it was not, and then only moves the focus`() {
    val near = EditDraft().focused(0.2, 0.5, size, depth, aim).adjust.portrait
    assertEquals(Portrait.FIRST_BLUR, near.blur, 0.0)
    assertEquals(80.0, near.focus, 0.0)
    assertEquals(0.2, near.lightX, 1e-9)
    val far = EditDraft().portrayed(aim) { it.copy(blur = 20.0) }.focused(0.8, 0.5, size, depth, aim).adjust.portrait
    assertEquals(20.0, far.blur, 0.0)
    assertEquals(20.0, far.focus, 0.0)
  }

  @Test
  fun `a tap on a turned, mirrored and straightened photo finds the place on the photo as it was taken`() {
    // Half a turn: what is seen on the right is the left.
    assertEquals(80.0, EditDraft().turned(2).focused(0.8, 0.5, size, depth, aim).adjust.portrait.focus, 0.0)
    assertEquals(80.0, EditDraft().flippedHorizontally().focused(0.8, 0.5, size, depth, aim).adjust.portrait.focus, 0.0)
    // A quarter clockwise: the top is the left.
    assertEquals(80.0, EditDraft().turned(1).focused(0.5, 0.1, size, depth, aim).adjust.portrait.focus, 0.0)
    val leaning = EditDraft().straightened(20.0).focused(0.9, 0.1, size, depth, aim).adjust.portrait
    val (x, y) = Straighten.undo(0.9, 0.1, 400.0, 200.0, 20.0)
    assertEquals(x, leaning.lightX, 1e-9)
    assertEquals(y, leaning.lightY, 1e-9)
  }

  @Test
  fun `colours, looks and the straightening leave the portrait, and it leaves them`() {
    val portrait = EditDraft().looking(AppliedLook(Look.Film)).portrayed(aim) { it.copy(blur = 30.0) }
    assertEquals(Look.Film, portrait.look?.look)
    val changed = portrait.coloured(Adjust(warmth = 5.0)).straightened(3.0).looking(null)
    assertEquals(portrait.adjust.portrait, changed.adjust.portrait)
    assertTrue("it has the photo's own colours", changed.isOriginal && changed.adjust.hasNeutralColours)
    assertFalse(changed.adjust.isNeutral)
    assertEquals(Portrait.None, changed.reset().adjust.portrait)
  }

  @Test
  fun `a blur is a step of undo, and survives the end of the process`() {
    val history = EditHistory(EditDraft()).changed(EditDraft().focused(0.2, 0.5, size, depth, aim))
    val kept = EditSession.restore(EditSession.write(EditSession.Kept("$photo", history))!!)!!
    assertEquals(history, kept.history)
    assertEquals(EditDraft(), kept.history.undo().present)
  }

  private val colours = """"exposure":0,"contrast":0,"saturation":0,"invert":false,"highlights":0,"shadows":0,"warmth":0,"tint":0,"vibrance":0,"fade":0,"vignette":0,"straighten":0"""
  private fun saved(light: String) = ""","blur":40,"backdrop":-10,"focus":70,"light":"$light","lightStrength":50,"lightX":0.25,"lightY":0.5,"lightSize":0.2"""

  private fun answers(adjust: String, edits: String = "[]"): (String) -> Pair<Int, String> = { call ->
    when {
      call.startsWith("GET /assets/$photo/edits") -> 200 to """{"assetId":"$photo","edits":$edits}"""
      call.startsWith("GET /assets/$photo/adjust") -> 200 to "{$adjust}"
      call.startsWith("GET /assets/$photo") -> 200 to """{"id":"$photo","type":"IMAGE","exifInfo":{"exifImageWidth":400,"exifImageHeight":200,"orientation":null}}"""
      call.startsWith("GET /faces") -> 200 to
        """[{"imageWidth":200,"imageHeight":100,"boundingBoxX1":20,"boundingBoxY1":10,"boundingBoxX2":60,"boundingBoxY2":40},{"imageWidth":0,"imageHeight":0}]"""
      else -> 200 to "{}"
    }
  }

  private fun Server.session() =
    EditSession(photo, EditTools(transforms = true, adjust = true), EditServer(transport((sessions.state.value as SessionState.Active).session)), MutableSharedFlow(), scope, null, 50)

  private suspend fun EditSession.ready() = withTimeout(60_000) { state.first { it is EditorState.Ready } as EditorState.Ready }

  @Test
  fun `a portrait is read and sent back whole, and only to a server that has them`() = runBlocking {
    Server(me).answering(answers(colours + saved("studio"))).use { server ->
      val session = server.session()
      val ready = session.ready()
      assertEquals(AdjustSupport(looks = true, straighten = true, portrait = true), ready.support)
      assertEquals(Portrait(40.0, -10.0, 70.0, PortraitLight.Studio, 50.0, 0.25, 0.5, 0.2), ready.draft.adjust.portrait)
      session.change(ready.draft.portrayed(aim) { it.lit(PortraitLight.HighKey) })
      assertNull(session.save())
      val sent = server.calls.single { it.startsWith("PUT") }
      assertTrue(sent, """"blur":40.0,"backdrop":-10.0,"focus":70.0,"light":"highKey","lightStrength":50.0,"lightX":0.25,"lightY":0.5,"lightSize":0.2""" in sent)
    }
    Server(me).answering(answers(colours)).use { server ->
      val session = server.session()
      val ready = session.ready()
      assertFalse(ready.support.portrait)
      session.change(ready.draft.coloured(Adjust(warmth = 5.0)))
      assertNull(session.save())
      assertFalse(server.calls.single { it.startsWith("PUT") }.contains("blur"))
    }
  }

  @Test
  fun `a light of a newer server stays the server's`() = runBlocking {
    Server(me).answering(answers(colours + saved("candle"))).use { server ->
      val session = server.session()
      val ready = session.ready()
      assertFalse(ready.support.portrait)
      assertTrue(ready.support.hasMore)
      assertEquals(Portrait.None, ready.draft.adjust.portrait)
      session.change(ready.draft.coloured(Adjust(warmth = 5.0)))
      assertNull(session.save())
      assertFalse("what it does not know it does not send", server.calls.single { it.startsWith("PUT") }.contains("blur"))
    }
  }

  @Test
  fun `faces are asked for only where the photo has them as it was taken`() = runBlocking {
    Server(me).answering(answers(colours + saved("natural"))).use { server ->
      val session = server.session()
      session.ready()
      assertEquals(listOf(CropBox(0.1, 0.1, 0.3, 0.4)), session.faces())
    }
    Server(me).answering(answers(colours, """[{"action":"rotate","parameters":{"angle":90}}]""")).use { server ->
      val session = server.session()
      session.ready()
      assertEquals(emptyList<CropBox>(), session.faces())
      assertTrue(server.calls.none { it.startsWith("GET /faces") })
    }
  }
}
