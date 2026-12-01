package de.opennoodle.gallery.core.backup

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Never meant to be, and harmless: the Flutter app beside this one, and two processes with one journal. */
class TwoUploadersTest : BackupTest() {
  @Test
  fun `two apps with the same photos, at the same time, make each once`() = runBlocking {
    val phones = List(2) { Install(folder.newFolder()) }
    repeat(30) { i ->
      for (install in phones) {
        install.phone.now = 1_000L + i
        install.phone.add("$i.jpg")
      }
    }
    val apps = phones.map { App(it, cloud.address, limits = UploadLimits(parallel = 2, check = 7)) }
    try {
      for (app in apps) {
        app.setUp(me)
        app.index()
      }
      withTimeout(60_000) { coroutineScope { apps.forEach { app -> launch { app.run() } } } }
      for (app in apps) app.run()
      assertEquals(30, cloud.of(me).size)
      assertEquals(30, cloud.events.count { it is Cloud.Event.Uploaded && it.created })
      for (app in apps) assertEquals(30 to 0, app.status().totals!!.let { it.backedUp to it.waiting })
      // Each asks before it sends.
      for (token in apps.map { it.token }) {
        val asked = cloud.events.filterIsInstance<Cloud.Event.Checked>().filter { it.client == token && it.wanted }.map { it.sha1 }
        assertTrue(cloud.events.filterIsInstance<Cloud.Event.Uploaded>().filter { it.client == token }.all { it.sha1 in asked })
      }
    } finally {
      apps.forEach { it.close() }
    }
  }

  /** Another process of ours, which thinks the first one has died, over the same files. */
  @Test
  fun `a second process takes over while the first is still sending`() = app(parallel = 2) {
    repeat(20) {
      phone.add("$it.jpg")
      phone.now += 1
    }
    setUp(me)
    index()
    syncs()
    cloud.before = {
      if (it.isUpload()) Thread.sleep(20)
      null
    }
    val first = scope.async { run() }
    until("some") { names().size in 3..10 }
    App(install, cloud.address, limits = UploadLimits(parallel = 2)).use { second ->
      second.run()
      first.await()
      second.run()
      delay(10)
      assertEquals(20, cloud.of(me).size)
      assertEquals(20, cloud.events.count { it is Cloud.Event.Uploaded && it.created })
      assertEquals(emptyList<Attempt>(), second.journal.attempts(second.account))
      assertEquals(20, second.status().totals!!.backedUp)
    }
  }
}
