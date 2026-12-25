package de.opennoodle.gallery.feature.create

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.rest.editor.Look
import de.opennoodle.gallery.core.rest.editor.MarkupKind
import de.opennoodle.gallery.core.rest.editor.MarkupMark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class CollageModelTest {
  private lateinit var ports: FakePorts

  private fun CoroutineScope.model(count: Int): CollageModel {
    ports = FakePorts(this)
    return CollageModel(ports, CollageMaker.of(photos(1..count))!!)
  }

  @Test
  fun `saves it once until it changes`() = runBlocking {
    val model = model(4)
    ports.onSave = { if (ports.saved.size == 1) CollageOutcome.Uploaded else CollageOutcome.Waiting }
    model.save()!!.join()
    assertEquals(CollageModel.Saving.Done(CollageOutcome.Uploaded), model.saving)
    val (jpeg, name) = ports.saved.single()
    assertEquals(listOf(0xFF, 0xD8), jpeg.take(2).map { it.toInt() and 0xFF })
    assertTrue(name, Regex("collage-\\d{4}-\\d\\d-\\d\\d-\\d{6}\\.jpg").matches(name))
    model.change { it.select(0) }
    assertEquals("selecting a frame changes nothing of it", CollageModel.Saving.Done(CollageOutcome.Uploaded), model.saving)
    model.change { it.with(it.design.copy(title = "Iceland")) }
    assertEquals(CollageModel.Saving.None, model.saving)
    model.save()!!.join()
    assertEquals(CollageModel.Saving.Done(CollageOutcome.Waiting), model.saving)
  }

  @Test
  fun `what was changed while it is saved is not saved yet, and a second tap does nothing`() = runBlocking {
    val model = model(2)
    val gate = CompletableDeferred<Unit>()
    ports.onSave = {
      gate.await()
      CollageOutcome.Uploaded
    }
    val saving = model.save()!!
    assertNull(model.save())
    model.change { it.with(it.design.copy(gap = 30.0)) }
    assertEquals(CollageModel.Saving.Busy, model.saving)
    gate.complete(Unit)
    saving.join()
    assertEquals(CollageModel.Saving.None, model.saving)
  }

  @Test
  fun `a large picture that cannot be had is replaced, and no picture at all fails`() = runBlocking {
    val model = model(2)
    ports.onPicture = { _, size -> if (size is CreatePictureSize.Saved) throw AppException(AppError.Gone) else picture(40, 30, 0x808080) }
    model.save()!!.join()
    assertEquals(CollageModel.Saving.Done(CollageOutcome.Uploaded), model.saving)
    assertEquals(2, ports.pictured.count { it.second == CreatePictureSize.Page })
    ports.onPicture = { _, _ -> throw AppException(AppError.Offline) }
    model.change { it.with(it.design.copy(gap = 30.0)) }
    model.save()!!.join()
    assertEquals(CollageModel.Saving.Failed, model.saving)
  }

  @Test
  fun `one that cannot be kept fails`() = runBlocking {
    val model = model(2)
    ports.onSave = { throw AppException(AppError.Quota) }
    model.save()!!.join()
    assertEquals(CollageModel.Saving.Failed, model.saving)
    ports.onPicture = { _, _ -> throw OutOfMemoryError() }
    model.save()!!.join()
    assertEquals("too large for this phone", CollageModel.Saving.Failed, model.saving)
  }

  @Test
  fun `loads the pictures of the page, and asks again for one that failed`() = runBlocking {
    val model = model(8)
    ports.onPicture = { photo, _ -> if (photo.id == id(1)) throw AppException(AppError.Offline) else picture(40, 30, 0x808080) }
    model.load()
    assertEquals(model.maker.chosen.toSet() - id(1), model.pictures.keys.toSet())
    ports.onPicture = { _, _ -> picture(40, 30, 0x808080) }
    ports.pictured.clear()
    model.load()
    assertEquals("the others are here", listOf(id(1)), ports.pictured.map { it.first })
  }

  @Test
  fun `the file's name is the same in every language`() {
    val before = Locale.getDefault()
    try {
      Locale.setDefault(Locale.forLanguageTag("ar-SA-u-ca-islamic-nu-arab"))
      assertEquals("collage-2025-12-24-120405.jpg", CollageModel.fileName(Instant.ofEpochSecond(1_766_577_845), ZoneId.of("UTC")))
    } finally {
      Locale.setDefault(before)
    }
  }

  @Test
  fun `the page outlives the process`() = runBlocking {
    val model = model(8)
    model.change { it.zoom(0, 3.0).with(it.design.copy(title = "Iceland")) }
    model.look = CollageLook(Look.Film, 60.0)
    model.open(CollageModel.Tab.Markup)
    model.drawing.add("🐶")
    val saver = CollageModel.saver(ports)
    val kept = with(saver) { Savable.save(model) }!!
    val back = saver.restore(kept)!!
    assertEquals(model.maker, back.maker)
    assertEquals(model.looks to CollageModel.Tab.Markup, back.looks to back.tab)
    assertEquals(model.drawing.draft.marks, back.drawing.draft.marks)
  }

  @Test
  fun `a page that an earlier version of the app kept comes back`() = runBlocking {
    val model = model(8)
    val maker = model.maker.with(model.maker.design.copy(title = "Iceland"))
    val back = CollageModel.saver(ports).restore(Json.encodeToString(CollageMaker.serializer(), maker))!!
    assertEquals(maker, back.maker)
    assertEquals(CollageLooks() to CollageModel.Tab.Design, back.looks to back.tab)
    assertTrue(back.drawing.draft.marks.isEmpty())
  }

  @Test
  fun `of a drawing larger than Android keeps, what came first comes back`() = runBlocking {
    val model = model(2)
    val lines = List(60) { line -> MarkupMark(MarkupKind.Pen, List(4000) { (it + line) % 9999 / 10_000.0 }) }
    model.drawing.change { it.copy(marks = lines) }
    val saver = CollageModel.saver(ports)
    val kept = with(saver) { Savable.save(model) }!!
    assertTrue("${kept.length}", kept.length < 250_000)
    val back = saver.restore(kept)!!.drawing.draft.marks
    assertTrue("${back.size}", back.size in 2..<lines.size)
    assertEquals(lines.take(back.size), back)
  }

  @Test
  fun `a failure is said, also when the page was changed meanwhile`() = runBlocking {
    val model = model(2)
    val gate = CompletableDeferred<Unit>()
    ports.onSave = {
      gate.await()
      throw AppException(AppError.Quota)
    }
    val saving = model.save()!!
    model.change { it.with(it.design.copy(gap = 30.0)) }
    gate.complete(Unit)
    saving.join()
    assertEquals(CollageModel.Saving.Failed, model.saving)
  }

  @Test
  fun `a look or a drawing is another collage to save`() = runBlocking {
    val model = model(3)
    val done = CollageModel.Saving.Done(CollageOutcome.Uploaded)
    suspend fun saved() {
      model.save()!!.join()
      assertEquals(done, model.saving)
    }
    saved()
    model.change { it.select(0) }
    model.open(CollageModel.Tab.Looks)
    assertEquals("looking around changes nothing", done, model.saving)
    model.look = CollageLook(Look.Noir)
    assertEquals(CollageModel.Saving.None, model.saving)
    saved()
    // Drawing goes over the photos: none stays selected.
    model.open(CollageModel.Tab.Markup)
    assertEquals(null to done, model.maker.selected to model.saving)
    model.drawing.add(MarkupKind.Text, "Your text")
    assertEquals(CollageModel.Saving.None, model.saving)
    model.drawing.change { it.setText(" ") }
    assertEquals("a text nobody can see", done, model.saving)
    model.drawing.add("🐶")
    assertEquals(CollageModel.Saving.None to 1, model.saving to model.drawing.draft.marks.size)
    saved()
    model.undo()
    assertEquals(CollageModel.Saving.None, model.saving)
    assertTrue(model.drawing.draft.marks.isEmpty())
    model.redo()
    assertEquals("the page that was saved", done, model.saving)
    assertEquals(3, ports.saved.size)
    assertEquals(3, ports.saved.map { it.first.contentHashCode() }.toSet().size)
  }

  @Test
  fun `a look is for the selected photo, or for all of them`() = runBlocking {
    val model = model(3)
    val (first, second) = model.maker.chosen
    model.look = CollageLook(Look.Warm, 50.0)
    model.change { it.select(0) }
    model.look = CollageLook(Look.Mono)
    assertEquals(Look.Mono to Look.Warm, model.looks.of(first).look to model.looks.of(second).look)
    model.look = CollageLook()
    assertNull("its own can be none", model.looks.of(first).look)
    model.change { it.deselect() }
    assertEquals(CollageLook(Look.Warm, 50.0), model.look)
    model.look = CollageLook(Look.Cool)
    assertEquals("all of them, also one that had its own", Look.Cool, model.looks.of(first).look)
  }

  @Test
  fun `the looks are shown on the selected photo, or on the first that is here`() = runBlocking {
    val model = model(3)
    assertNull(model.sample)
    val (_, second, third) = model.maker.chosen
    model.pictures[second] = picture(4, 4, 0xC02020)
    model.pictures[third] = picture(4, 4, 0x2040C0)
    assertTrue(model.sample === model.pictures[second])
    model.change { it.select(2) }
    assertTrue(model.sample === model.pictures[third])
    model.change { it.select(0) }
    assertNull("not another one's", model.sample)
  }

  @Test
  fun `a sticker goes to the middle of the page and is remembered`() = runBlocking {
    val model = model(2)
    assertFalse("it shows the pixels of one photo", MarkupKind.Magnifier in model.drawing.added)
    model.open(CollageModel.Tab.Markup)
    model.drawing.add("👍🏽")
    val mark = model.drawing.draft.selected!!
    assertEquals(listOf(.5, .5) to true, mark.points to mark.isSticker)
    assertEquals(listOf("👍🏽"), ports.markup.stickers.recent)
    // It keeps its place in parts of the page when that gets another shape.
    model.change { it.with(it.design.copy(ratio = 1.0)) }
    assertEquals(listOf(mark), model.drawing.draft.marks)
  }
}
