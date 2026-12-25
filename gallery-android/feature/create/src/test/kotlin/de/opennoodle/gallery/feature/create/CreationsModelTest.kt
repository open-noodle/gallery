package de.opennoodle.gallery.feature.create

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

/** The same cases as the iPhone app's `CreationsModelTests`. */
@RunWith(AndroidJUnit4::class)
class CreationsModelTest {
  private lateinit var ports: FakeCreations
  private val uploaded = CreationOutcome.Uploaded(id(50))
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
    assertEquals(listOf(State.Saved(uploaded, isStacked = true)), model.states)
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
  fun `a collage has no original to be stacked with`() = runBlocking {
    val model = model(creation(1, photos = 3))
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(uploaded, isStacked = false)), model.states)
    assertTrue(ports.stacked.isEmpty())
  }

  @Test
  fun `what is saved stays saved when the rest fails`() = runBlocking {
    val model = model(creation(1)) {
      stackFails = true
      refuses = AppError.Offline
    }
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(uploaded, isStacked = false)), model.states)
  }

  @Test
  fun `a file that waits is neither reported nor stacked`() = runBlocking {
    val model = model(creation(1)) { outcome = CreationOutcome.Waiting }
    model.save(id(1))!!.join()
    assertEquals(listOf(State.Saved(CreationOutcome.Waiting, isStacked = false)), model.states)
    assertTrue(ports.said.isEmpty() && ports.stacked.isEmpty())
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
    assertEquals(State.Saved(uploaded, isStacked = true), model.states[0])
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
  fun `draws each once`() = runBlocking {
    val model = model(creation(1))
    model.draw(model.items[0].creation, 400)
    assertEquals(400 to 300, model.images.getValue(id(1)).let { it.width to it.height })
    model.draw(model.items[0].creation, 800)
    assertEquals(400, model.images.getValue(id(1)).width)
  }
}
