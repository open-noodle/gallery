package de.opennoodle.gallery.feature.create

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.create.Creation
import de.opennoodle.gallery.core.model.create.CreationLook
import de.opennoodle.gallery.core.model.create.CreationMake
import de.opennoodle.gallery.core.model.create.CreationPhoto
import de.opennoodle.gallery.core.model.create.CreationPicture
import de.opennoodle.gallery.core.model.create.CreationRecipe
import de.opennoodle.gallery.core.model.create.CreationRule
import de.opennoodle.gallery.core.model.create.CreationWhen
import de.opennoodle.gallery.feature.create.CreationsModel.State
import de.opennoodle.gallery.ui.design.strings.S
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.time.Duration
import java.time.Instant

/** The same cases as the iPhone app's `CreationsModelTests`. */
@RunWith(AndroidJUnit4::class)
class CreationsModelTest {
  private lateinit var ports: FakeCreations
  private val rule = CreationRule(id(7), CreationRecipe(CreationWhen.Trip))

  private fun creation(number: Int, photos: Int = 1, rule: CreationRule? = null) = Creation(
    id(number),
    rule,
    CreationWhen.Trip,
    CreationPicture(if (photos == 1) CreationMake.Styled else CreationMake.Collage, CreationLook.Film, List(photos) { CreationPhoto(id(100 + it), 2026) }),
  )

  private suspend fun CoroutineScope.model(vararg suggestions: Creation, setUp: FakeCreations.() -> Unit = {}): CreationsModel {
    ports = FakeCreations(this).apply {
      list = suggestions.toList()
      ruleList = listOf(rule)
      setUp()
    }
    return CreationsModel(ports).also { it.load() }
  }

  private val CreationsModel.states get() = items.map { it.state }

  @Test
  fun `a single photo is saved and stacked with its original`() = runBlocking {
    val model = model(creation(1))
    assertTrue(model.isLoaded)
    assertEquals(listOf(State.Open), model.states)
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(id(50), isStacked = true)), model.states)
    assertEquals(listOf("saved 1 as 50"), ports.said)
    assertEquals(listOf("100 over 50"), ports.stacked)
    val (name, jpeg) = ports.files.single()
    assertTrue(name, Regex("creation-\\d{4}-\\d\\d-\\d\\d-\\d{6}\\.jpg").matches(name))
    assertEquals(listOf(0xFF, 0xD8), jpeg.take(2).map { it.toInt() and 0xFF })
    assertNull("it is saved once", model.save(id(1)))
  }

  @Test
  fun `a second tap while it is saved does nothing`() = runBlocking {
    val model = model(creation(1))
    val saving = model.save(id(1))!!
    assertNull(model.save(id(1)))
    assertNull(model.dismiss(id(1)))
    saving.join()
    assertEquals(1, ports.files.size)
  }

  @Test
  fun `a flipbook is saved as a GIF that moves`() = runBlocking {
    val photos = List(5) { CreationPhoto(id(100 + it), 2026) }
    val flipbook = Creation(id(1), null, CreationWhen.Burst, CreationPicture(CreationMake.Flipbook, CreationLook.None, photos))
    val model = model(flipbook)
    model.draw(flipbook)
    assertEquals(5, model.images.getValue(id(1)).frames.size)
    assertEquals("the row shows the first", model.images.getValue(id(1)).first, model.waiting.single().second)
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(id(50), isStacked = false)), model.states)
    assertTrue(ports.stacked.isEmpty())
    val (name, file) = ports.files.single()
    assertTrue(name, Regex("creation-\\d{4}-\\d\\d-\\d\\d-\\d{6}\\.gif").matches(name))
    // Android reads the file back, so this does not repeat what the writer believes about the format.
    val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(file)))
    assertTrue("$drawable", drawable is AnimatedImageDrawable)
    assertEquals(800 to 600, drawable.intrinsicWidth to drawable.intrinsicHeight)
    assertEquals("over and over", AnimatedImageDrawable.REPEAT_INFINITE, (drawable as AnimatedImageDrawable).repeatCount)
  }

  @Test
  fun `a film is made in the film maker and answered without a photo`() = runBlocking {
    val photos = List(9) { CreationPhoto(id(100 + it), 2026, width = 400, height = 300, seconds = if (it == 1) 12.5 else null) }
    val film = Creation(id(1), null, CreationWhen.Trip, CreationPicture(CreationMake.Film, CreationLook.None, photos, "Lisbon"))
    val model = model(film, creation(2))
    val route = model.film(film)!!
    assertEquals(listOf("Lisbon", id(1), 9), listOf(route.title, route.suggestion, route.photos.size))
    assertEquals(listOf(null, 12.5), route.photos.take(2).map { it.seconds })
    assertNull("only a film has one", model.film(creation(2)))
    assertNull("it is no photo that could be saved", model.save(id(1)))
    model.drawAll()
    assertEquals(listOf(id(1), id(2)), model.waiting.map { it.first.id })
    model.filmed(id(1))!!.join()
    assertEquals(listOf(State.Filmed, State.Open), model.states)
    assertEquals(listOf("saved 1 as -"), ports.said)
    assertEquals(listOf(id(2)), model.waiting.map { it.first.id })
    assertNull("it is told once", model.filmed(id(1)))
    assertTrue(ports.files.isEmpty())
    model.clearAnswered()
    assertEquals(listOf(id(2)), model.items.map { it.id })
  }

  @Test
  fun `a collage has no original to be stacked with`() = runBlocking {
    val model = model(creation(1, photos = 3))
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(id(50), isStacked = false)), model.states)
    assertTrue(ports.stacked.isEmpty())
  }

  @Test
  fun `what is saved stays saved when the rest fails`() = runBlocking {
    val model = model(creation(1)) { stackFails = AppError.Forbidden }
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(id(50), isStacked = false)), model.states)
    CreationsModel(ports).load()
    assertEquals("a no is not asked for twice", listOf("saved 1 as 50"), ports.said)
  }

  @Test
  fun `a file that waits is reported and stacked once it went up`() = runBlocking {
    val model = model(creation(1), creation(2, photos = 3), creation(3)) { outcome = CollageOutcome.Waiting }
    model.save(id(1))!!.join()
    model.save(id(2))!!.join()
    val waiting = State.Saved(null, isStacked = false)
    assertEquals(listOf(waiting, waiting, State.Open), model.states)
    assertTrue(ports.said.isEmpty() && ports.stacked.isEmpty())
    val later = CreationsModel(ports).also { it.load() }
    assertEquals("it is not suggested again meanwhile", listOf(id(3)), later.items.map { it.id })
    ports.files.forEachIndexed { at, (_, jpeg) -> ports.has[ports.sha1(jpeg)] = id(60 + at) }
    CreationsModel(ports).load()
    assertEquals(listOf("saved 1 as 60", "saved 2 as 61"), ports.said)
    assertEquals(listOf("100 over 60"), ports.stacked)
    CreationsModel(ports).load()
    assertEquals("it is told once", 2, ports.said.size)
  }

  @Test
  fun `what could not be told is told later`() = runBlocking {
    val model = model(creation(1)) { stackFails = AppError.Unreachable }
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(id(50), isStacked = false)), model.states)
    // It was reported by then, which the server says when it is again.
    ports.refuses = AppError.Gone
    ports.stackFails = null
    CreationsModel(ports).load()
    assertEquals(listOf("100 over 50"), ports.stacked)
  }

  @Test
  fun `a file that never went up is forgotten after a month`() = runBlocking {
    model(creation(1)) { outcome = CollageOutcome.Waiting }.save(id(1))!!.join()
    suspend fun after(days: Long) = CreationsModel(ports) { Instant.now().plus(Duration.ofDays(days)) }.also { it.load() }.states
    assertTrue(after(29).isEmpty())
    assertEquals(listOf<State>(State.Open), after(31))
  }

  @Test
  fun `a small picture stands in for a large one`() = runBlocking {
    val model = model(creation(1)) { isLargeGone = true }
    model.save(id(1))!!.join()
    assertTrue(ports.pictured.any { it is CreatePictureSize.Saved })
    assertEquals(1, ports.files.size)
  }

  @Test
  fun `a failed save can be tried again, or dismissed`() = runBlocking {
    val model = model(creation(1), creation(2)) { saveFails = AppException(AppError.Quota) }
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Failed, State.Open), model.states)
    ports.saveFails = OutOfMemoryError()
    model.save(id(2))!!.join()
    assertEquals(listOf(State.Failed, State.Failed), model.states)
    ports.saveFails = null
    model.save(id(1))!!.join()
    assertEquals(State.Saved(id(50), isStacked = true), model.states[0])
    model.dismiss(id(2))!!.join()
    assertEquals(listOf(id(1)), model.items.map { it.id })
  }

  @Test
  fun `not for me asks about the rule`() = runBlocking {
    val model = model(creation(1, rule = rule), creation(2))
    model.dismiss(id(1))!!.join()
    model.dismiss(id(2))!!.join()
    assertEquals("one without a rule has nothing to ask", listOf(id(1)), model.items.map { it.id })
    assertEquals(listOf<State>(State.Dismissed), model.states)
    assertTrue(model.turnOff(id(1)))
    assertTrue(model.items.isEmpty())
    assertEquals(listOf("dismiss 1", "dismiss 2", "turn 7 false"), ports.said)
  }

  @Test
  fun `a rule that could not be turned off is asked about again`() = runBlocking {
    val model = model(creation(1, rule = rule))
    model.dismiss(id(1))!!.join()
    ports.refuses = AppError.Offline
    assertFalse(model.turnOff(id(1)))
    assertEquals(listOf<State>(State.Dismissed), model.states)
  }

  @Test
  fun `what was answered elsewhere goes away`() = runBlocking {
    val model = model(creation(1, rule = rule), creation(2, rule = rule)) { refuses = AppError.Gone }
    model.dismiss(id(1))!!.join()
    assertEquals(listOf(id(2)), model.items.map { it.id })
    ports.refuses = AppError.Offline
    model.dismiss(id(2))!!.join()
    assertEquals(listOf<State>(State.Failed), model.states)
  }

  @Test
  fun `new ones are added and answered ones stay`() = runBlocking {
    val model = model(creation(1))
    model.save(id(1))!!.join()
    ports.list = listOf(creation(2))
    model.load()
    assertEquals(listOf(id(1), id(2)), model.items.map { it.id })
    ports.listFails = AppError.Unsupported
    model.load()
    assertEquals(S.actions_reason_unsupported, model.problem)
    assertEquals(2, model.items.size)
  }

  @Test
  fun `what the server no longer suggests goes`() = runBlocking {
    val model = model(creation(1), creation(2), creation(3)) { saveFails = AppException(AppError.Quota) }
    model.drawAll()
    model.save(id(2))!!.join()
    ports.list = listOf(creation(3))
    model.load()
    assertEquals(listOf(id(3)), model.items.map { it.id })
    assertEquals(setOf(id(3)), model.images.keys.toSet())
    ports.list = listOf(creation(3), creation(1))
    model.load()
    assertEquals("it may come back", listOf(id(3), id(1)), model.items.map { it.id })
  }

  @Test
  fun `the row has what is drawn and can be answered`() = runBlocking {
    val model = model(creation(1, rule = rule), creation(2), creation(3)) { saveFails = AppException(AppError.Quota) }
    assertTrue(model.waiting.isEmpty())
    model.draw(model.items[0].creation)
    assertEquals(listOf(id(1)), model.waiting.map { it.first.id })
    model.drawAll()
    model.dismiss(id(1))!!.join()
    model.save(id(2))!!.join()
    assertEquals("a failed one is still there to be saved", listOf(id(2), id(3)), model.waiting.map { it.first.id })
    ports.saveFails = null
    model.save(id(2))!!.join()
    assertEquals(listOf(id(3)), model.waiting.map { it.first.id })
    model.clearAnswered()
    assertEquals(listOf(id(3)), model.items.map { it.id })
  }

  @Test
  fun `draws each once`() = runBlocking {
    val model = model(creation(1))
    model.draw(model.items[0].creation, 400)
    assertEquals(400 to 300, model.images.getValue(id(1)).first.let { it.width to it.height })
    model.draw(model.items[0].creation, 800)
    assertEquals(400, model.images.getValue(id(1)).first.width)
  }
}
