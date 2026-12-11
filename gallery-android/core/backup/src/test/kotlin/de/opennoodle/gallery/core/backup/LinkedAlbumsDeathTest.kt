package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.device.Phone
import de.opennoodle.gallery.testing.conformance.LONGEST
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Device albums into server albums (slice 32), with the process ended at every step and around every request: between the upload
 * and its album, between making an album and writing down the link, in the middle of adding. Whatever new processes make of it
 * has to be what an undisturbed one makes: one album per name, everything in it, nothing left to do.
 */
class LinkedAlbumsDeathTest {
  @get:Rule val folder = TemporaryFolder()

  private data class End(val albums: Map<String, List<String>>, val count: Int, val left: List<Any>)

  private sealed interface Death {
    data class Step(val number: Int) : Death

    data class Request(val number: Int, val handled: Boolean) : Death
  }

  private class Trace(val end: End, val steps: List<String>, val requests: List<String>)

  private fun world(death: Death?): Trace = runBlocking {
    val install = Install(folder.newFolder())
    Cloud().start().use { cloud ->
      val me = cloud.user("me")
      val phone = install.phone
      for (name in listOf("a", "b", "c")) phone.add("$name.jpg", TRIPS)
      phone.add("d.jpg")
      // Uploaded by another app before.
      cloud.store(me, "bytes of c.jpg".toByteArray(), "c.jpg")
      App(install, cloud.address).use { app ->
        app.setUp(me, Phone.CAMERA, TRIPS)
        app.engine.choose(app.account, BackupSettings(true, syncAlbums = true))
        install.crash()
      }
      cloud.requests.clear()
      val steps = ArrayList<String>()
      val requests = ArrayList<String>()
      var current: App? = null
      var armed = true
      fun dies(kind: String, number: Int, handled: Boolean) {
        if (armed && death == Death.Request(number, handled)) {
          armed = false
          current!!.die("$kind $number")
        }
      }
      cloud.before = { request ->
        requests += "${request.method} ${request.url.encodedPath}"
        dies("before request", requests.size - 1, false)
        null
      }
      cloud.after = { _, answer ->
        dies("after request", requests.size - 1, true)
        answer
      }
      App(install, cloud.address, killAt = { step ->
        steps += step
        (armed && death == Death.Step(steps.size - 1)).also { if (it) armed = false }
      }).use { app ->
        current = app
        val ended = runCatching {
          app.index()
          withTimeout(LONGEST) { app.run() }
        }
        if (death == null) ended.getOrThrow()
      }
      val first = steps.toList() to requests.toList()
      if (death != null) assertTrue("$death did not happen", !armed)
      armed = false
      var rounds = 0
      lateinit var left: List<Any>
      lateinit var last: RunResult
      do {
        App(install, cloud.address).use { app ->
          app.index()
          last = app.run()
          left = app.journal.attempts(app.account) + app.journal.followups(app.account) +
            app.journal.accepted(app.account).filter { it.relation != Relation.Other }
          install.clock += Backoff.LONGEST
          install.crash()
        }
      } while ((left.isNotEmpty() || last.stop != Stop.Done) && ++rounds < 5)
      assertEquals("the last run was to its end", Stop.Done, last.stop)
      Trace(End(cloud.albumsOf(me), cloud.listed.size, left), first.first, first.second)
    }
  }

  @Test
  fun `a death anywhere leaves one album of each name with everything in it`() {
    val undisturbed = world(null)
    assertEquals(End(mapOf("Trips" to listOf("a.jpg", "b.jpg", "c.jpg"), "Camera" to listOf("d.jpg")), 2, emptyList()), undisturbed.end)
    val deaths = undisturbed.steps.indices.map { Death.Step(it) } + undisturbed.requests.indices.flatMap { listOf(Death.Request(it, false), Death.Request(it, true)) }
    for (death in deaths) {
      val what = when (death) {
        is Death.Step -> undisturbed.steps[death.number]
        is Death.Request -> "${undisturbed.requests[death.number]}, handled: ${death.handled}"
      }
      assertEquals("killed at $death, $what", undisturbed.end, world(death).end)
    }
    println("${deaths.size} deaths")
    assertTrue("${deaths.size}", deaths.size > 50)
    // Each of these is a moment of its own.
    for (step in listOf("create album: after", "add: before", "add: after", "journal link: before", "journal follow-up done: before")) {
      assertTrue("never at $step", step in undisturbed.steps)
    }
    assertTrue(undisturbed.requests.any { it.startsWith("PUT /api/albums/") })
  }

  private companion object {
    const val TRIPS = "Pictures/Trips/"
  }
}
