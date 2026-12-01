package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.device.Phone
import kotlinx.coroutines.delay
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The uploader while the app is in front. */
class ForegroundBackupTest : BackupTest() {
  private fun App.runner() = ForegroundBackup(scope, engine, sessions, facts, conditions.foreground) { install.clock }.also { it.start() }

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
    until("idle") { engine.stopped.value == Stop.Done }
    conditions.foreground.value = false
    delay(100)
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
    delay(1_000)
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
