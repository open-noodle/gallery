package de.opennoodle.gallery.core.device

import de.opennoodle.gallery.core.api.Checkpoint
import de.opennoodle.gallery.core.api.DeviceAccess
import de.opennoodle.gallery.core.api.MediaAccess
import de.opennoodle.gallery.core.api.MediaRow
import de.opennoodle.gallery.core.api.MediaSource
import de.opennoodle.gallery.core.api.PlaybackStyle
import de.opennoodle.gallery.core.api.RowQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** `./gradlew :core:device:test --tests '*BenchmarkTest*' -Pbenchmark`: the database's part of a scan, the store costs nothing. */
class BenchmarkTest {
  /** Ids 1 to [size], newest last. */
  private class Many(var size: Int) : MediaSource {
    var version = "1"
    var generation = size.toLong()
    var largest = 0

    override fun access() = DeviceAccess(MediaAccess.Full, true)
    override suspend fun volumes() = setOf(Phone.PRIMARY)
    override suspend fun head(volume: String) = Checkpoint(version, generation)
    override suspend fun ids(volume: String) = LongArray(size) { it + 1L }

    override suspend fun rows(volume: String, query: RowQuery): List<MediaRow> = when (query) {
      is RowQuery.Before -> down(minOf(query.id - 1, size.toLong()), 0, query.limit)
      is RowQuery.ChangedSince -> down(minOf(query.before - 1, size.toLong()), query.generation, query.limit)
      is RowQuery.Ids -> query.ids.map(::row)
    }.also { largest = maxOf(largest, it.size) }

    private fun down(from: Long, to: Long, limit: Int) = (from downTo maxOf(to + 1, from - limit + 1)).map(::row)

    private fun row(id: Long) = MediaRow(
      id, "/storage/emulated/0/DCIM/Camera/IMG_$id.jpg", "IMG_$id.jpg", "DCIM/Camera/", "bucket ${id % 10}", "Camera", false, PlaybackStyle.Image,
      4_000_000, 1_600_000_000_000 + id * 60_000, 1_600_000_000 + id, 1_600_000_000 + id, id, 4000, 3000, null, 0, false, true,
    )
  }

  @Test
  fun `a scan of 50,000`() = rig {
    assumeTrue(System.getProperty("gallery.benchmark") != null)
    for (round in 1..3) {
      db.write { execute("DELETE FROM device_asset"); execute("DELETE FROM device_volume") }
      val phone = Many(50_000)
      val scanner = DeviceScanner(phone, store)
      suspend fun lap(what: String) {
        val from = System.nanoTime()
        assertTrue(scanner.scan().isComplete)
        println("$round $what: ${(System.nanoTime() - from) / 1_000_000} ms")
      }
      lap("first scan")
      lap("nothing changed")
      phone.generation++
      lap("one deleted or marked elsewhere: every id compared")
      phone.size++
      phone.generation++
      lap("one new photo")
      phone.version = "2"
      lap("the store was rebuilt")
      assertEquals(1_000, phone.largest)
      assertEquals(50_001L, db.read { long("SELECT count(*) FROM device_asset") })
    }
  }
}
