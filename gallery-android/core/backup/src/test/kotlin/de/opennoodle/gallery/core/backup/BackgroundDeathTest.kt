package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.testing.conformance.LONG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger

/**
 * The process ends at every step of a job: its callbacks, what it tells Android, every write to the journal and every request, with
 * three uploads on their way. Then Android does what it does after each way to die, and the next process has to make everything good.
 */
class BackgroundDeathTest {
  @get:Rule val folder = TemporaryFolder()

  private enum class Way { Killed, Rebooted, ForceStopped }

  /**
   * Null: undisturbed. Returns the steps there were until it was done. On the thread that calls it, not on Dispatchers.Default: an
   * App blocks its thread while it opens, and eight worlds at once on a pool of four (a CI runner's cores) wait on each other for good.
   */
  private fun world(at: Int?, way: Way): List<String> = runBlocking {
    val install = Install(synchronized(folder) { folder.newFolder() })
    val system = install.system
    Cloud().start().use { cloud ->
      val me = cloud.user("me")
      val what = "$way at step $at"
      App(install, cloud.address).use { app ->
        install.phone.add("old.jpg")
        app.setUp(me)
        app.backUp()
        app.begin()
        until(what) { system.jobs.keys.containsAll(TRIGGERS) && app.journal.watch().armedAt != null }
        until(what) {
          system.tick()
          RunKind.Upload !in system.jobs.keys && app.background.running.value.isEmpty()
        }
        delay(300)
        install.crash()
      }
      system.killed()
      repeat(5) { install.phone.add("$it.jpg") }
      system.photo()
      val number = AtomicInteger()
      val steps = ArrayList<String>()
      val limits = UploadLimits(parallel = 3, check = 5, page = 5)
      App(install, cloud.address, limits = limits, killAt = { step ->
        synchronized(steps) { steps += step }
        number.getAndIncrement() == at
      }).use { app ->
        try {
          app.begin()
          val end = System.nanoTime() + 8_000_000_000
          while (!app.isDead && System.nanoTime() < end && !(cloud.of(me).size == 6 && app.background.running.value.isEmpty())) {
            system.tick()
            delay(10)
          }
          if (at == null) delay(300)
        } catch (e: Throwable) {
          if (!app.isDead) throw e
        }
        if (at == null) assertEquals(6, cloud.of(me).size)
        if (!app.isDead) install.crash()
      }
      when (way) {
        Way.Killed -> system.killed()
        Way.Rebooted -> system.reboot()
        Way.ForceStopped -> system.forceStop()
      }
      install.clock += 3_600_000
      App(install, cloud.address, limits = limits).use { app ->
        app.begin()
        // Whatever wakes it: after a force stop that is the user.
        if (way != Way.Killed) app.background.wokenUp()
        system.period()
        until("$what: all there") {
          system.tick()
          cloud.of(me).size == 6 && app.status().totals?.let { it.waiting + it.confirming } == 0
        }
        until("$what: at rest") {
          system.tick()
          install.clock += 60_000
          app.background.running.value.isEmpty() && app.journal.runs(app.account, 100).none { it.end == null }
        }
        assertEquals(what, setOf<Any>(), TRIGGERS - system.jobs.keys)
        assertNotNull(what, system.alarmAt)
        assertEquals("$what: each once", 6, cloud.events.count { it is Cloud.Event.Uploaded && it.created })
        val asked = HashMap<String, Boolean>()
        for (event in cloud.events) when (event) {
          is Cloud.Event.Checked -> asked[event.sha1] = event.wanted
          is Cloud.Event.Uploaded -> assertEquals("$what: sent without asking", true, asked.remove(event.sha1))
          else -> throw AssertionError("$what: $event")
        }
        // One whose answer was lost may stay written down; sync says that there is nothing to do for it.
        assertEquals(what, emptyList<Attempt>(), app.journal.attempts(app.account).filter { app.facts.isWork(app.session, (it.source as Source.Device).key) })
        assertTrue("$what: ${app.background.report().interruption}", way == Way.ForceStopped || app.background.report().interruption == null)
      }
      synchronized(steps) { steps.toList() }
    }
  }

  private suspend fun until(what: String, condition: suspend () -> Boolean) {
    val end = System.nanoTime() + LONG * 1_000_000
    while (!condition()) {
      check(System.nanoTime() < end) { "never: $what" }
      delay(10)
    }
  }

  @Test
  fun `a death at any step of a job loses nothing, sends nothing twice and leaves every trigger`() = runBlocking(Dispatchers.Default) {
    val steps = world(null, Way.Killed)
    assertTrue("$steps", steps.any { it == "NewPhotos started" } && steps.any { it == "Upload started" } && steps.any { it.startsWith("Put") } && steps.any { it.startsWith("journal run began") })
    val permits = Semaphore(8)
    // Killed at every one; a reboot and a force stop at a few, which are others each night.
    val all = System.getProperty("gallery.runs") != null
    val deaths = steps.indices.flatMap { step -> Way.entries.filter { all || it == Way.Killed || step % 9 == it.ordinal }.map { step to it } }
    coroutineScope { deaths.map { (step, way) -> async(Dispatchers.IO) { permits.withPermit { world(step, way) } } }.awaitAll() }
    println("${deaths.size} deaths")
    assertTrue("${deaths.size}", deaths.size > 80)
  }

  private companion object {
    val TRIGGERS = setOf(RunKind.NewPhotos, RunKind.Periodic, RunKind.Charging)
  }
}
