package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupFacts
import de.opennoodle.gallery.core.device.Phone
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The uploader while the app is in front. */
class ForegroundBackupTest : BackupTest() {
  /** Whether it waits for something to do. */
  private val listening = MutableStateFlow(0)

  private fun App.runner() = ForegroundBackup(
    scope, engine, sessions,
    object : BackupFacts by facts {
      override val changes = facts.changes.onStart { listening.update { it + 1 } }.onCompletion { listening.update { it - 1 } }
    },
    conditions.foreground,
  ) { install.clock }.also { it.start() }

  /** Not a moment ago, and not for a while: what is gathered is gathered for half a second. */
  private suspend fun App.quiet() {
    var before = -1
    until("quiet") { (before == cloud.requests.size && engine.stopped.value == Stop.Done).also { before = cloud.requests.size; if (!it) delay(3_000) } }
  }

  private fun checks() = cloud.requests.count { it == "POST /api/assets/bulk-upload-check" }

  @Test
  fun `it uploads what there is, and what comes, by itself`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    runner()
    until("the first") { names() == listOf("a.jpg") }
    phone.add("b.jpg")
    index()
    until("the second") { names().size == 2 }
    phone.add("private.jpg", "Pictures/Private/")
    index()
    engine.request(listOf(key(phone.files.last())))
    until("the one asked for") { names().size == 3 }
  }

  @Test
  fun `what was in the way goes, and it goes on`() = app {
    phone.add("a.jpg")
    signIn(me)
    choose(Phone.CAMERA)
    index()
    conditions.network.value = NetworkKind.Metered
    runner()
    until("blocked") { engine.stopped.value == Stop.Blocked(GlobalReason.Off) }
    turn(true)
    until("blocked") { engine.stopped.value == Stop.Blocked(GlobalReason.NoUnmeteredNetwork) }
    conditions.network.value = NetworkKind.Unmetered
    until("uploaded") { names().size == 1 }
  }

  @Test
  fun `behind other apps it stops, and it is back when they are gone`() = app {
    setUp(me)
    runner()
    until("idle") { engine.stopped.value == Stop.Done && listening.value == 1 }
    conditions.foreground.value = false
    until("stopped") { listening.value == 0 }
    phone.add("a.jpg")
    index()
    delay(1_500)
    assertEquals(emptyList<String>(), names())
    conditions.foreground.value = true
    until("uploaded") { names().size == 1 }
  }

  @Test
  fun `a failure is tried again when its time has come`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    syncs()
    onUploads(times = 2) { MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build() }
    runner()
    until("failed twice") { journal.attempts(account).singleOrNull()?.tries == 2 }
    val began = System.nanoTime()
    until("uploaded") {
      install.clock += 20
      names().size == 1
    }
    assertTrue((System.nanoTime() - began) / 1_000_000 > 500)
  }

  @Test
  fun `what the user wants tried again goes at once`() = app {
    phone.add("large.jpg")
    setUp(me)
    index()
    onUploads(times = 1) { MockResponse.Builder().code(413).build() }
    runner()
    until("refused") { engine.stopped.value == Stop.Done && journal.attempts(account).singleOrNull()?.error == AttemptError.TooLarge }
    delay(300)
    engine.retry(listOf(key(phone.files.single())))
    until("uploaded") { names().size == 1 }
  }

  /** Changing albums goes into a running backup, as the Flutter app restarts it for that. */
  @Test
  fun `an album that is chosen while it runs is part of it, one that is deselected no more`() = app {
    repeat(3) { phone.add("$it.jpg", "Pictures/Other/") }
    repeat(3) { phone.add("camera $it.jpg") }
    setUp(me)
    index()
    runner()
    until("the camera") { names().size == 3 && engine.stopped.value == Stop.Done }
    choose("Pictures/Other/")
    until("chosen") { engine.stopped.value == Stop.Done }
    // All in one, so that the order is that of the dates.
    turn(false)
    hash()
    var sent = 0
    onUploads {
      if (++sent == 2) runBlocking { choose("Pictures/Other/", AlbumSelection.None) }
      null
    }
    turn(true)
    until("deselected, the one under way through") { names().size == 5 }
    delay(1_000)
    assertEquals(5, names().size)
  }

  @Test
  fun `a server in trouble is left alone`() = app {
    repeat(40) { phone.add("$it.jpg") }
    setUp(me)
    index()
    syncs()
    onUploads { Cloud.error(500, "x") }
    runner()
    until("trouble") { engine.stopped.value == Stop.Blocked(GlobalReason.ServerTrouble) }
    val sent = cloud.requests.count { it == "POST /api/assets" }
    delay(2_500)
    assertEquals(sent, cloud.requests.count { it == "POST /api/assets" })
  }

  @Test
  fun `with nothing to do it asks nobody, whatever else is written`() = app {
    phone.add("a.jpg")
    setUp(me)
    index()
    runner()
    until("uploaded") { names().size == 1 && engine.stopped.value == Stop.Done }
    quiet()
    cloud.requests.clear()
    repeat(5) {
      phone.favorite(phone.files.single())
      scan()
      delay(300)
    }
    assertEquals(emptyList<String>(), cloud.requests.toList())
    assertEquals(0, checks())
  }
}
