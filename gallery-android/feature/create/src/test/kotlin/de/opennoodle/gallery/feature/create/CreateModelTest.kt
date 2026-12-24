package de.opennoodle.gallery.feature.create

import androidx.test.ext.junit.runners.AndroidJUnit4
import de.opennoodle.gallery.core.api.AssetVisibility
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.core.model.create.CollageMaker
import de.opennoodle.gallery.core.model.create.Described
import de.opennoodle.gallery.core.model.create.DescribedKind
import de.opennoodle.gallery.core.model.create.DescribedPart
import de.opennoodle.gallery.ui.design.strings.S
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class CreateModelTest {
  private lateinit var ports: FakePorts

  private fun TestScope.model(): CreateModel {
    ports = FakePorts(backgroundScope)
    return CreateModel(backgroundScope, ports, { "en" })
  }

  private fun TestScope.find(model: CreateModel, text: String) {
    model.text = text
    model.find()
    runCurrent()
  }

  @Test
  fun `a sentence becomes a collage`() = runTest {
    val model = model()
    find(model, " ")
    assertTrue("nothing was typed", ports.asked.isEmpty())
    ports.answers["Iceland"] = Result.success(Described("Iceland", emptyList(), photos(1..9)))
    find(model, "Iceland")
    assertEquals(listOf("Iceland en"), ports.asked)
    val start = model.collage!!
    assertEquals(Triple("Iceland", 9, CollageMaker.START_COUNT), Triple(start.title, start.photos.size, start.count))
    ports.answers["one"] = Result.success(Described("One", emptyList(), photos(1..1)))
    find(model, "one")
    assertNotNull(model.found)
    assertNull("one photo is no collage", model.collage)
  }

  @Test
  fun `a name of several people is asked about`() = runTest {
    val model = model()
    val unclear = DescribedPart(DescribedKind.Person, "Ben", "Ben", isUsed = false, options = listOf("Ben Meyer", "Ben Roth"))
    ports.answers["Ben at the beach"] = Result.success(Described("", listOf(unclear), emptyList()))
    ports.answers["Ben Roth at the beach"] = Result.success(Described("Ben Roth", emptyList(), photos(1..3)))
    find(model, "Ben at the beach")
    assertEquals(listOf(unclear), model.unclear)
    model.choose("Ben Roth", unclear)
    runCurrent()
    assertEquals("Ben Roth at the beach", model.text)
    assertEquals(3, model.found?.photos?.size)
    assertTrue(model.unclear.isEmpty())
  }

  @Test
  fun `the last sentence counts, whichever answer comes last`() = runTest {
    val model = model()
    ports.held["slow"] = CompletableDeferred()
    ports.answers["slow"] = Result.success(Described("Slow", emptyList(), emptyList()))
    ports.answers["fast"] = Result.success(Described("Fast", emptyList(), emptyList()))
    find(model, "slow")
    assertTrue(model.isFinding)
    find(model, "fast")
    ports.held.getValue("slow").complete(Unit)
    runCurrent()
    assertEquals("Fast", model.found?.title)
    assertFalse(model.isFinding)
  }

  @Test
  fun `why there are no photos is said`() = runTest {
    val model = model()
    val words = mapOf(
      AppError.Unsupported to S.actions_reason_unsupported, AppError.Offline to S.sharing_changes_need_server, AppError.Unreachable to S.sharing_changes_need_server,
      AppError.Forbidden to S.failed_to_load_assets,
    )
    for ((error, said) in words) {
      ports.answers["x"] = Result.failure(AppException(error))
      find(model, "x")
      assertEquals("$error", said, model.problem)
      assertNull(model.found)
      assertFalse(model.isFinding)
    }
  }

  @Test
  fun `today's memories with two photos are moments`() = runTest {
    val model = model()
    backgroundScope.launch { model.follow() }
    ports.lane.value = listOf(
      memory(100, memoryPhoto(11), memoryPhoto(12, isVideo = true), memoryPhoto(13)),
      memory(101, memoryPhoto(14), memoryPhoto(15, isVideo = true)),
      memory(102, memoryPhoto(16), memoryPhoto(17, visibility = AssetVisibility.Locked)),
    )
    runCurrent()
    val moment = model.moments.single()
    assertEquals(id(100) to "3 years ago", moment.id to moment.title)
    assertEquals(listOf(id(11), id(13)), moment.photos.map { it.id })
    ports.lane.value = null
    runCurrent()
    assertTrue("nothing of another account's stays", model.moments.isEmpty())
  }

  @Test
  fun `what was typed and found outlives the process`() = runTest {
    val model = model()
    ports.answers["Iceland"] = Result.success(Described("Iceland", emptyList(), photos(1..3)))
    find(model, "Iceland")
    val saver = CreateModel.saver(backgroundScope, ports) { "en" }
    val kept = with(saver) { Savable.save(model) }!!
    val back = saver.restore(kept)!!
    assertEquals("Iceland" to model.found, back.text to back.found)
  }
}
