package de.opennoodle.gallery.app

import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.AppException
import de.opennoodle.gallery.feature.create.CollageOutcome
import de.opennoodle.gallery.feature.incoming.IncomingUploads
import de.opennoodle.gallery.feature.incoming.SharedUpload
import de.opennoodle.gallery.feature.incoming.Target
import de.opennoodle.gallery.feature.incoming.UploadState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Duration.Companion.days

/** A saved collage is on the server, or safe on this phone until it is. */
@OptIn(ExperimentalCoroutinesApi::class)
class CollageUploadsTest {
  @get:Rule val folder = TemporaryFolder()
  private val root by lazy { folder.root.resolve("collages") }
  private val jpeg = byteArrayOf(1, 2, 3)

  private class Uploader : IncomingUploads {
    val asked = ArrayList<SharedUpload>()
    val cancelled = ArrayList<String>()
    var isSignedIn = true
    override val states = MutableStateFlow(emptyMap<String, UploadState>())

    override suspend fun request(files: List<SharedUpload>, target: Target?): List<String> {
      if (!isSignedIn) return emptyList()
      return files.map {
        asked += it
        val task = "${asked.size}"
        states.update { states -> states + (task to UploadState.Waiting) }
        task
      }
    }

    override suspend fun cancel(tasks: List<String>) {
      cancelled += tasks
      states.update { it - tasks.toSet() }
    }

    fun move(task: String, state: UploadState) = states.update { it + (task to state) }
  }

  private val uploader = Uploader()
  private var isOnline = true
  private var at: Long? = null

  private fun TestScope.collages() =
    CollageUploads(root, backgroundScope, uploader, { isOnline }, { at ?: System.currentTimeMillis() }, StandardTestDispatcher(testScheduler))

  private fun files(): List<File> = root.walkTopDown().filter { it.isFile && it.name != "task" }.toList()

  @Test
  fun `one that is uploaded leaves nothing behind`() = runTest {
    val saved = async { collages().save(jpeg, "collage.jpg") }
    runCurrent()
    val file = File(uploader.asked.single().path)
    assertEquals("collage.jpg", file.name)
    assertArrayEquals(jpeg, file.readBytes())
    uploader.move("1", UploadState.Running(.5f))
    uploader.move("1", UploadState.Uploaded)
    assertEquals(CollageOutcome.Uploaded, saved.await())
    assertTrue(files().isEmpty())
  }

  @Test
  fun `without the server it waits here, and is gone once it went up`() = runTest {
    isOnline = false
    val saved = async { collages().save(jpeg, "collage.jpg") }
    assertEquals(CollageOutcome.Waiting, saved.await())
    assertEquals(1, files().size)
    uploader.move("1", UploadState.Uploaded)
    runCurrent()
    assertTrue(files().isEmpty())
  }

  @Test
  fun `a refused one fails, and is not tried behind the user's back`() = runTest {
    val result = async { runCatching { collages().save(jpeg, "collage.jpg") } }
    runCurrent()
    uploader.move("1", UploadState.Failed("full"))
    assertEquals(AppError.Unreachable, (result.await().exceptionOrNull() as AppException).error)
    assertEquals(listOf("1"), uploader.cancelled)
    assertTrue(files().isEmpty())
  }

  @Test
  fun `with nobody signed in nothing is kept`() = runTest {
    uploader.isSignedIn = false
    assertTrue(runCatching { collages().save(jpeg, "collage.jpg") }.isFailure)
    assertTrue(files().isEmpty())
  }

  @Test
  fun `one that failed after it was said to wait is tried again at the next start`() = runTest {
    isOnline = false
    collages().save(jpeg, "collage.jpg")
    uploader.move("1", UploadState.Failed(null))
    runCurrent()
    assertEquals("it is not lost", 1, files().size)
    collages().start()
    runCurrent()
    assertEquals(listOf("1") to 2, uploader.cancelled to uploader.asked.size)
    uploader.move("2", UploadState.Uploaded)
    runCurrent()
    assertTrue(files().isEmpty())
  }

  @Test
  fun `after a restart one still under way is watched, not asked for twice`() = runTest {
    isOnline = false
    collages().save(jpeg, "collage.jpg")
    collages().start()
    advanceTimeBy(1_000)
    assertEquals(1, uploader.asked.size)
    uploader.move("1", UploadState.Uploaded)
    runCurrent()
    assertTrue(files().isEmpty())
  }

  @Test
  fun `one nothing is known of is kept for a month and no longer`() = runTest {
    // Another process kept it, and the uploader does not say yet what it knows.
    val file = root.resolve("x").also { it.mkdirs() }.resolve("collage.jpg").also { it.writeBytes(jpeg) }
    file.resolveSibling("task").writeText("1")
    collages().start()
    runCurrent()
    assertTrue(file.exists())
    at = System.currentTimeMillis() + 31.days.inWholeMilliseconds
    collages().start()
    runCurrent()
    assertFalse(file.exists())
  }

  @Test
  fun `nothing of an account stays when it ends`() = runTest {
    isOnline = false
    val collages = collages()
    collages.save(jpeg, "collage.jpg")
    collages.clear()
    assertTrue(files().isEmpty())
  }
}
