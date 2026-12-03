package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.testing.conformance.LONG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import mockwebserver3.MockResponse

/** Uploads that were stopped when the server already had the photo and nobody here had heard of it. */
class InterruptedTest {
  @get:Rule val folder = TemporaryFolder()

  /**
   * The edit of a photo that is there is on its way, the server has stored it, and its answer is held back while the run ends. The
   * next process syncs before it plans, as the app does when it is opened: the sync brings the edit, so the plan never asks about it.
   */
  private fun stoppedEdit(dies: Boolean, editedAgain: Boolean = false) = runBlocking(Dispatchers.Default) {
    val install = Install(folder.newFolder())
    Cloud().start().use { cloud ->
      val me = cloud.user("me")
      val file = install.phone.add("photo.jpg", content = "original")
      App(install, cloud.address).use { app ->
        app.setUp(me)
        app.backUp()
        install.phone.edit(file, "edited")
        app.index()
        val there = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val edited = Cloud.hex("edited".toByteArray())
        cloud.after = { request, answer ->
          if (request.method == "POST" && request.url.encodedPath == "/api/assets" && request.headers["x-immich-checksum"] == edited) {
            there.countDown()
            goOn.await(LONG, TimeUnit.MILLISECONDS)
          }
          answer
        }
        val running = app.scope.async { app.run() }
        assertTrue(there.await(LONG, TimeUnit.MILLISECONDS))
        if (dies) {
          // The process ends with the upload on its way.
          app.die("upload on its way")
        } else {
          // As the system does when the time in the background is over, or the user leaves.
          running.cancel()
          runCatching { running.await() }
          assertEquals(listOf(AttemptPhase.Checking), app.journal.attempts(app.account).map { it.phase })
          install.crash()
        }
        cloud.after = { _, answer -> answer }
        goOn.countDown()
        runCatching { running.await() }
      }
      if (editedAgain) {
        // Edited once more, and those bytes are on the server too (another device): the try is of bytes the file no longer has.
        install.phone.edit(file, "edited again")
        cloud.store(me, "edited again".toByteArray(), "photo.jpg")
        App(install, cloud.address).use { app ->
          app.index()
          app.syncs()
          assertEquals(Stop.Done, app.run().stop)
          assertEquals(listOf(Cloud.hex("edited".toByteArray())), app.journal.attempts(app.account).map { "${it.sha1}" })
          assertEquals(emptyList<PendingFollowup>(), app.journal.followups(app.account))
        }
        assertEquals(emptyList<Cloud.Event>(), cloud.events.filterIsInstance<Cloud.Event.Stacked>())
        return@runBlocking
      }
      App(install, cloud.address).use { app ->
        app.index()
        app.syncs()
        assertEquals(Stop.Done, app.run().stop)
        assertEquals(emptyList<Attempt>(), app.journal.attempts(app.account))
        assertEquals(emptyList<PendingFollowup>(), app.journal.followups(app.account))
      }
      assertEquals(1, cloud.events.count { it is Cloud.Event.Uploaded && it.created && it.sha1 == Cloud.hex("edited".toByteArray()) })
      val stacks = cloud.of(me).associate { String(it.bytes) to it.stack }
      assertEquals(setOf("original", "edited"), stacks.keys)
      assertTrue("not stacked: $stacks", stacks["edited"] != null && stacks["edited"] == stacks["original"])
    }
  }

  @Test
  fun `an edit stopped on its way is stacked on its original all the same`() = stoppedEdit(dies = false)

  @Test
  fun `an edit on its way when the process ended is stacked on its original all the same`() = stoppedEdit(dies = true)

  /** The check of the next photo fails while one is on its way: that one goes on to its end. */
  @Test
  fun `a check that fails does not stop what is on its way`() = runBlocking(Dispatchers.Default) {
    val install = Install(folder.newFolder())
    Cloud().start().use { cloud ->
      val me = cloud.user("me")
      install.phone.add("a.jpg")
      install.phone.add("b.jpg")
      App(install, cloud.address, limits = UploadLimits(parallel = 2, check = 1, settlesMillis = LONG)).use { app ->
        app.setUp(me)
        app.index()
        app.syncs()
        val there = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val checks = AtomicInteger()
        cloud.after = { request, answer ->
          if (request.method == "POST" && request.url.encodedPath == "/api/assets" && there.count > 0) {
            there.countDown()
            goOn.await(LONG, TimeUnit.MILLISECONDS)
          }
          answer
        }
        cloud.before = { request ->
          if (request.url.encodedPath == "/api/assets/bulk-upload-check" && checks.incrementAndGet() == 2) {
            there.await(LONG, TimeUnit.MILLISECONDS)
            MockResponse.Builder().code(500).build()
          } else {
            null
          }
        }
        val running = app.scope.async { app.run() }
        // The engine has heard of the failed check before the upload on its way is answered.
        val end = System.nanoTime() + LONG * 1_000_000
        while (app.logged.none { it.startsWith("the check") }) {
          check(System.nanoTime() < end) { "the check never failed" }
          delay(10)
        }
        goOn.countDown()
        val result = running.await()
        assertEquals(2, checks.get())
        assertEquals("$result", 1, result.uploaded)
        assertEquals(1, cloud.of(me).size)
        assertEquals(emptyList<Attempt>(), app.journal.attempts(app.account))
      }
    }
  }

  @Test
  fun `a try of bytes the photo no longer has is not adopted`() = stoppedEdit(dies = false, editedAgain = true)
}
