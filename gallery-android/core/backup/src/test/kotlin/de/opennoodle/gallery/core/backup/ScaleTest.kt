package de.opennoodle.gallery.core.backup

import de.opennoodle.gallery.core.api.AlbumSelection
import de.opennoodle.gallery.core.api.BackupCursor
import de.opennoodle.gallery.core.api.BackupWork
import de.opennoodle.gallery.core.db.DeviceAssetRow
import de.opennoodle.gallery.core.db.chooseAlbum
import de.opennoodle.gallery.core.db.putDeviceAlbum
import de.opennoodle.gallery.core.db.putDeviceAsset
import de.opennoodle.gallery.core.db.setChecksum
import de.opennoodle.gallery.core.model.DeviceKey
import de.opennoodle.gallery.core.model.RemoteId
import de.opennoodle.gallery.testing.conformance.LONGEST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.SplittableRandom

/** 100,000 photos that all wait. The times are many times what is measured, for a busy machine; `-Pbenchmark` prints them. */
class ScaleTest : BackupTest() {
  private val random = SplittableRandom(1)

  private fun bytes() = ByteArray(20).also { random.nextBytes(it) }

  private suspend fun App.fill(count: Int): List<ByteArray> {
    val checksums = List(count) { bytes() }
    val album = db.write { putDeviceAlbum("external_primary", "camera", "Camera", true, 0) }
    db.write { chooseAlbum(account, "external_primary", "camera", AlbumSelection.Selected) }
    for (part in (0 until count).chunked(5_000)) db.write {
      for (i in part) {
        val at = 1_700_000_000_000 - i * 60_000L
        val row = putDeviceAsset(DeviceAssetRow(DeviceKey("external_primary", "v", i.toLong()), album, "$i.jpg", ".jpg", "image", "image", 1_000, at, 1, at), ZoneId.of("UTC"))!!
        setChecksum(row, 1_000, at, checksums[i])
      }
    }
    return checksums
  }

  private inline fun <T> timed(what: String, limit: Long, block: () -> T): T {
    val began = System.nanoTime()
    val result = block()
    val millis = (System.nanoTime() - began) / 1_000_000
    if (System.getProperty("gallery.benchmark") != null) println("$what: $millis ms")
    // Ten times what it may take, so that only what is slow by itself fails, whatever else the machine does.
    assertTrue("$what took $millis ms", millis < 10 * limit)
    return result
  }

  @Test
  fun `a plan of 100,000`() = app(limit = 10 * LONGEST) {
    setUp(me)
    syncs()
    val checksums = fill(100_000)
    val known = checksums.filterIndexed { i, _ -> i % 20 == 0 }.map { Accepted(Sha1(it), RemoteId(1, 1), Relation.Other, false, 0, 0, null) }
    timed("written down", 120_000) { for (entry in known) journal.accept(account, entry, emptyList(), emptyList()) }
    val runtime = Runtime.getRuntime()
    System.gc()
    val before = runtime.totalMemory() - runtime.freeMemory()
    var peak = 0L
    val planned = timed("the whole plan, with the journal", 20_000) {
      var count = 0
      var cursor: BackupCursor? = null
      do {
        val page = facts.work(session, cursor, 500) as BackupWork.Page
        val overlay = journal.accepted(account, page.items.map { Sha1(it.sha1!!) })
        val attempts = journal.attempts(account, page.items.map { Source.Device(it.device) })
        count += page.items.indices.count { overlay[it] == null && attempts[it] == null }
        peak = maxOf(peak, runtime.totalMemory() - runtime.freeMemory() - before)
        cursor = page.next
      } while (cursor != null)
      count
    }
    assertEquals(95_000, planned)
    val status = timed("the totals", 10_000) { status() }
    assertEquals(listOf(100_000, 5_000, 95_000), status.totals!!.let { listOf(it.total, it.keptAsDuplicate, it.waiting) })
    begin()
    background.wokenUp()
    timed("which jobs there should be", 10_000) { background.wokenUp() }
    timed("the first photos of a run", 10_000) {
      cloud.before = { if (it.isCheck()) Cloud.error(500, "x") else null }
      assertEquals(Stop.Blocked(GlobalReason.ServerUnreachable), run().stop)
    }
    println("peak ${peak / 1_000_000} MB")
  }
}
