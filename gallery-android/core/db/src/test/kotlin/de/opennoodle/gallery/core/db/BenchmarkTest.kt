package de.opennoodle.gallery.core.db

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class BenchmarkTest {
  /** `./gradlew :core:db:test --tests '*BenchmarkTest*' -Pbenchmark` prints it. Too slow, and too noisy, for every build. */
  @Test
  fun run() {
    assumeTrue(System.getProperty("gallery.benchmark") == "true")
    val dir = Files.createTempDirectory("bench").toFile()
    try {
      runBlocking { Benchmark(BundledSQLiteDriver(), dir, ::println).run() }
    } finally {
      dir.deleteRecursively()
    }
  }

  /** The seed is what the plans and the numbers rest on: it has to contain what it says. */
  @Test
  fun `the seed has what a large library has`() = runBlocking {
    val dir = Files.createTempDirectory("seed").toFile()
    try {
      val db = CoreDatabase.open(BundledSQLiteDriver(), File(dir, "seed.sqlite").path)
      val seed = Seed(assets = 2_000, device = 500, albums = 40, spaces = 10)
      seed.fill(db)
      db.read {
        assertEquals(2_000L, long("SELECT count(*) FROM remote_asset"))
        assertEquals(500L, long("SELECT count(*) FROM device_asset"))
        for (table in listOf(
          "shared_space_asset", "shared_space_album_asset", "shared_space_album_link", "shared_space_album_hidden",
          "shared_space_library", "remote_album_asset", "stack", "partner",
        )) assertEquals(table, true, long("SELECT count(*) FROM $table") > 0)
        assertEquals(true, long("SELECT count(*) FROM shared_space_member WHERE user_id = ?1 AND show_in_timeline = 0", seed.viewer) > 0)
        assertEquals(true, MainTimeline(seed.account).snapshot(this, 1).size in 1_500..2_500)
      }
      db.close()
    } finally {
      dir.deleteRecursively()
    }
  }
}
