package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.Backoff
import de.opennoodle.gallery.core.api.DeviceFileType
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONGEST
import de.opennoodle.gallery.testing.conformance.SyncServerModel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The process ends at every write to the journal, before and after it, and before and after every request, on the phone's side and
 * on the server's. What new processes make of what is left has to be what an undisturbed one makes.
 */
class DeathTest {
  @get:Rule val folder = TemporaryFolder()

  /** What all of it comes to: what the server has, and that nothing is left to do here. */
  private data class End(val assets: Map<String, Int>, val stacks: Set<Set<String>>, val album: List<String>, val left: List<Any>)

  /** Where the process ends: at a step of its own, or when the server handled a request, or got it. */
  private sealed interface Death {
    data class Step(val number: Int) : Death

    data class Request(val number: Int, val handled: Boolean) : Death
  }

  private class Trace(val end: End, val steps: List<String>, val requests: List<String>)

  private fun world(death: Death?): Trace = runBlocking {
    val install = Install(folder.newFolder())
    Cloud().start().use { cloud ->
      val me = cloud.user("me")
      val album = SyncServerModel.id("album")
      cloud.albums[album] = mutableListOf()
      val phone = install.phone
      // What was there before: an edit in the making, a duplicate that was resolved, one in the trash.
      val edited = phone.add("edited.jpg", content = "original")
      App(install, cloud.address).use { app ->
        app.setUp(me)
        app.backUp()
        app.run()
        install.crash()
      }
      phone.edit(edited, "edited")
      cloud.resolve(cloud.store(me, "kept".toByteArray(), "kept.jpg"), cloud.store(me, "duplicate".toByteArray()))
      cloud.change(cloud.store(me, "trashed".toByteArray(), "trashed.jpg")) { trashed = true }
      for (name in listOf("new", "duplicate", "trashed", "twin", "other device")) phone.add("$name.jpg", content = name)
      phone.add("twin 2.jpg", content = "twin")
      phone.add("private.jpg", "Pictures/Private/")
      cloud.events.clear()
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
          app.syncs()
          cloud.store(me, "other device".toByteArray(), "other device.jpg")
          app.engine.request(listOf(app.key(phone.files.last())), listOf(Destination.Album(RemoteId.parse(album)!!)))
          val copy = File(install.root, "shared").apply { writeText("shared") }
          app.engine.requestShared(listOf(SharedFile(copy.path, "shared.jpg", DeviceFileType.Image, 0)))
          withTimeout(LONGEST) { app.run() }
        }
        if (death == null) ended.getOrThrow()
      }
      val stepsOfFirst = steps.toList()
      val requestsOfFirst = requests.toList()
      if (death != null) assertTrue("$death did not happen", !armed)
      armed = false
      // What was asked for may not have been written down yet: the user asks again.
      var rounds = 0
      lateinit var left: List<Any>
      lateinit var last: RunResult
      do {
        App(install, cloud.address).use { app ->
          app.index()
          if (cloud.of(me).none { it.name == "private.jpg" } && app.journal.manual(app.account).none { it.name == "private.jpg" }) {
            app.engine.request(listOf(app.key(phone.files.last())), listOf(Destination.Album(RemoteId.parse(album)!!)))
          }
          if (cloud.of(me).none { it.name == "shared.jpg" } && app.journal.manual(app.account).none { it.name == "shared.jpg" }) {
            val copy = File(install.root, "shared").apply { writeText("shared") }
            app.engine.requestShared(listOf(SharedFile(copy.path, "shared.jpg", DeviceFileType.Image, 0)))
          }
          last = app.run()
          left = app.journal.attempts(app.account) + app.journal.followups(app.account) + app.journal.manual(app.account) +
            app.journal.accepted(app.account).filter { it.relation != Relation.Other }
          install.clock += Backoff.LONGEST
          install.crash()
        }
        // What nothing is left of and what was not even tried look alike.
      } while ((left.isNotEmpty() || last.stop != Stop.Done) && ++rounds < 5)
      assertEquals("the last run was to its end", Stop.Done, last.stop)
      checkUploads(cloud)
      val names = cloud.assets.mapValues { String(it.value.bytes) }
      val stacks = cloud.assets.values.filter { it.stack != null }.groupBy { it.stack }.values.map { group -> group.map { String(it.bytes) }.toSet() }.toSet()
      Trace(
        End(names.values.groupingBy { it }.eachCount(), stacks, cloud.albums.getValue(album).map { names.getValue(it) }, left), stepsOfFirst, requestsOfFirst,
      )
    }
  }

  /** Nothing is sent that the server was not asked about since the last time it was sent, and nothing it had said it has. */
  private fun checkUploads(cloud: Cloud) {
    val wanted = HashMap<String, Boolean>()
    for (event in cloud.events) when (event) {
      is Cloud.Event.Checked -> wanted[event.sha1] = event.wanted
      is Cloud.Event.Uploaded -> {
        assertEquals("sent without asking: $event", true, wanted[event.sha1])
        wanted -= event.sha1
      }
      is Cloud.Event.Rejected, is Cloud.Event.Deleted -> throw AssertionError("$event")
      is Cloud.Event.Stacked -> assertEquals(event.ids.size, event.ids.toSet().size)
    }
  }

  @Test
  fun `a death anywhere loses no photo, sends none without asking and leaves nothing behind`() {
    val undisturbed = world(null)
    assertEquals(
      End(
        mapOf(
          "original" to 1, "edited" to 1, "kept" to 1, "trashed" to 1, "new" to 1, "twin" to 1, "other device" to 1, "bytes of private.jpg" to 1, "shared" to 1,
        ),
        setOf(setOf("edited", "original")), listOf("bytes of private.jpg"), emptyList(),
      ),
      undisturbed.end,
    )
    val deaths = undisturbed.steps.indices.map { Death.Step(it) } + undisturbed.requests.indices.flatMap { listOf(Death.Request(it, false), Death.Request(it, true)) }
    for (death in deaths) {
      val what = when (death) {
        is Death.Step -> undisturbed.steps[death.number]
        is Death.Request -> "${undisturbed.requests[death.number]}, handled: ${death.handled}"
      }
      assertEquals("killed at $death, $what", undisturbed.end, world(death).end)
    }
    println("${deaths.size} deaths")
    assertTrue("${deaths.size}", deaths.size > 100)
  }
}
